// 표 크기 조절 바 (docs/22. 공지사항.md §3-8). 표 확장의 기본 조절은 "마지막 열이 받기" 를 지원하지 않아 바만 따로 얹는다.
// 저장되는 값은 표 확장의 colwidth 그대로이고, 표 구조 계산은 prosemirror-tables 의 TableMap 을 쓴다.
import { Plugin, PluginKey } from '@tiptap/pm/state';
import { TableMap } from '@tiptap/pm/tables';
import type { Node as PmNode } from '@tiptap/pm/model';
import type { EditorView } from '@tiptap/pm/view';
import { Extension } from '@tiptap/react';
import classes from './richDoc.module.css';

export const CELL_MIN_WIDTH = 48;
const COL_MAX_WIDTH = 2000;
/** 표 전체 바가 표 오른쪽 끝에서 떨어진 거리(px) */
const TABLE_BAR_GAP = 9;

type BarKind = 'inner' | 'last' | 'table';

const clamp = (v: number, min: number, max: number) => Math.min(max, Math.max(min, v));

/** 드래그 거리(dx)만큼 바꾼 열 너비. col 은 경계 왼쪽 열의 번호(1부터) */
export function resized(kind: BarKind, col: number, widths: number[], dx: number): number[] {
  const n = widths.length;
  const lastIndex = n - 1;
  const last = widths.at(-1) ?? CELL_MIN_WIDTH;
  if (kind === 'last') return widths.map((w, i) => (i === lastIndex ? clamp(last + dx, CELL_MIN_WIDTH, COL_MAX_WIDTH) : w));
  if (kind === 'inner') {
    const target = widths.at(col - 1) ?? CELL_MIN_WIDTH;
    const low = Math.max(CELL_MIN_WIDTH - target, last - COL_MAX_WIDTH);
    const high = Math.min(COL_MAX_WIDTH - target, last - CELL_MIN_WIDTH);
    const d = clamp(dx, low, high);
    return widths.map((w, i) => (i === col - 1 ? w + d : i === lastIndex ? w - d : w));
  }
  const total = widths.reduce((a, w) => a + w, 0);
  const scale = Math.max(total + dx, CELL_MIN_WIDTH * n) / total;
  return widths.map((w) => clamp(Math.round(w * scale), CELL_MIN_WIDTH, COL_MAX_WIDTH));
}

/** 열 경계의 화면 x 좌표 (열 수 + 1 개). 병합으로 보이지 않는 경계는 양옆 값으로 채운다 */
function columnEdges(view: EditorView, table: PmNode, pos: number, box: DOMRect): number[] {
  const map = TableMap.get(table);
  const known = new Map<number, number>([
    [0, box.left],
    [map.width, box.right],
  ]);
  for (const cellPos of new Set(map.map)) {
    const el = view.nodeDOM(pos + 1 + cellPos);
    if (!(el instanceof HTMLElement)) continue;
    const rect = map.findCell(cellPos);
    const r = el.getBoundingClientRect();
    if (!known.has(rect.left)) known.set(rect.left, r.left);
    if (!known.has(rect.right)) known.set(rect.right, r.right);
  }
  const out = [box.left];
  let from = 0;
  for (let i = 1; i <= map.width; i++) {
    const b = known.get(i);
    if (b === undefined) continue;
    const a = known.get(from) ?? box.left;
    for (let j = from + 1; j <= i; j++) out.push(a + ((b - a) * (j - from)) / (i - from));
    from = i;
  }
  return out;
}

/**
 * 드래그 시작 너비. 저장값이 모두 있으면 그대로 쓴다 — 화면 값을 다시 재면 칸 테두리만큼 드래그마다 표가 넓어진다.
 * 처음 조절하는 표는 화면 값을 재되 본문 폭을 넘지 않게 마지막 열에서 뺀다
 */
function startWidths(table: PmNode, edges: number[], limit: number): number[] {
  const map = TableMap.get(table);
  const stored = new Map<number, number>();
  for (const cellPos of new Set(map.map)) {
    const rect = map.findCell(cellPos);
    const given: unknown = table.nodeAt(cellPos)?.attrs.colwidth;
    if (!Array.isArray(given)) continue;
    for (let i = rect.left; i < rect.right; i++) {
      const w: unknown = given.at(i - rect.left);
      if (typeof w === 'number' && w > 0 && !stored.has(i)) stored.set(i, Math.round(w));
    }
  }
  if (stored.size === map.width) return Array.from({ length: map.width }, (_, i) => stored.get(i) ?? CELL_MIN_WIDTH);
  const measured = edges.slice(1).map((x, i) => Math.max(CELL_MIN_WIDTH, Math.round(x - (edges.at(i) ?? x))));
  const over = measured.reduce((a, w) => a + w, 0) - Math.floor(limit);
  if (over <= 0) return measured;
  return measured.map((w, i) => (i === measured.length - 1 ? Math.max(CELL_MIN_WIDTH, w - over) : w));
}

function setWidths(view: EditorView, pos: number, pick: (cellPos: number, left: number, right: number) => unknown, history: boolean) {
  const table = view.state.doc.nodeAt(pos);
  if (!table) return;
  const map = TableMap.get(table);
  const tr = view.state.tr;
  for (const cellPos of new Set(map.map)) {
    const cell = table.nodeAt(cellPos);
    if (!cell) continue;
    const rect = map.findCell(cellPos);
    tr.setNodeMarkup(pos + 1 + cellPos, null, { ...cell.attrs, colwidth: pick(cellPos, rect.left, rect.right) });
  }
  tr.setMeta('addToHistory', history);
  view.dispatch(tr);
}

const BAR_TEXT: Record<BarKind, { label: string; title: string; className: string }> = {
  inner: { label: '열 너비 조절', title: '드래그하시면 이 열과 마지막 열의 너비가 바뀝니다', className: classes.barInner },
  last: { label: '마지막 열 너비 조절', title: '드래그하시면 마지막 열의 너비가 바뀝니다', className: classes.barLast },
  table: { label: '표 전체 너비 조절', title: '드래그하시면 모든 열이 비율대로 바뀝니다', className: classes.barTable },
};

class ResizeBars {
  private readonly layer = document.createElement('div');
  private readonly bars: HTMLDivElement[] = [];
  private readonly observer: ResizeObserver;
  private frame = 0;
  private dragging = false;

  constructor(private readonly view: EditorView) {
    this.layer.className = classes.resizeLayer;
    const parent = view.dom.parentElement;
    if (parent) {
      parent.style.position = 'relative';
      parent.appendChild(this.layer);
    }
    this.observer = new ResizeObserver(this.schedule);
    this.observer.observe(view.dom);
    view.dom.addEventListener('scroll', this.schedule, true);
    window.addEventListener('resize', this.schedule);
    this.schedule();
  }

  update() {
    this.schedule();
  }

  destroy() {
    cancelAnimationFrame(this.frame);
    this.observer.disconnect();
    this.view.dom.removeEventListener('scroll', this.schedule, true);
    window.removeEventListener('resize', this.schedule);
    this.layer.remove();
  }

  private readonly schedule = () => {
    cancelAnimationFrame(this.frame);
    this.frame = requestAnimationFrame(this.draw);
  };

  private readonly draw = () => {
    const origin = this.layer.getBoundingClientRect();
    let used = 0;
    const place = (kind: BarKind, tablePos: number, col: number, x: number, box: DOMRect) => {
      const bar = this.bars.at(used) ?? this.createBar();
      used += 1;
      bar.className = `${classes.resizeBar} ${BAR_TEXT[kind].className}`; // eslint-disable-line security/detect-object-injection -- kind 는 코드의 고정 값
      bar.title = BAR_TEXT[kind].title; // eslint-disable-line security/detect-object-injection -- 위와 같다
      bar.setAttribute('aria-label', BAR_TEXT[kind].label); // eslint-disable-line security/detect-object-injection -- 위와 같다
      bar.dataset.tableBar = kind;
      bar.dataset.pos = String(tablePos);
      bar.dataset.col = String(col);
      bar.style.display = 'block';
      bar.style.left = `${x - origin.left}px`;
      bar.style.top = `${box.top - origin.top}px`;
      bar.style.height = `${box.height}px`;
    };
    this.view.state.doc.descendants((node, pos) => {
      if (node.type.spec.tableRole !== 'table') return true;
      const dom = this.view.nodeDOM(pos);
      if (!(dom instanceof HTMLElement)) return true;
      const el = dom.matches('table') ? dom : dom.querySelector('table');
      if (!el) return true;
      const box = el.getBoundingClientRect();
      const clip = dom.getBoundingClientRect();
      const edges = columnEdges(this.view, node, pos, box);
      const visible = (x: number) => x >= clip.left - 1 && x <= clip.right + 1;
      edges.slice(1, -1).forEach((x, i) => {
        if (visible(x)) place('inner', pos, i + 1, x, box);
      });
      // 표가 본문보다 넓어도 오른쪽 바 2개는 보이는 끝에 둔다
      const right = Math.min(box.right, clip.right);
      place('last', pos, edges.length - 1, right, box);
      place('table', pos, edges.length - 1, right + TABLE_BAR_GAP, box);
      return true;
    });
    this.bars.slice(used).forEach((b) => {
      b.style.display = 'none';
    });
  };

  private createBar() {
    const bar = document.createElement('div');
    bar.setAttribute('role', 'separator');
    bar.setAttribute('aria-orientation', 'vertical');
    bar.addEventListener('pointerdown', (e) => this.startDrag(e, bar));
    this.layer.appendChild(bar);
    this.bars.push(bar);
    return bar;
  }

  private startDrag(e: PointerEvent, bar: HTMLDivElement) {
    if (this.dragging || !this.view.editable) return;
    const pos = Number(bar.dataset.pos);
    const col = Number(bar.dataset.col);
    const kind = bar.dataset.tableBar as BarKind;
    const table = this.view.state.doc.nodeAt(pos);
    const dom = this.view.nodeDOM(pos);
    if (!table || !(dom instanceof HTMLElement)) return;
    const el = dom.matches('table') ? dom : dom.querySelector('table');
    if (!el) return;
    e.preventDefault();
    const edges = columnEdges(this.view, table, pos, el.getBoundingClientRect());
    const start = startWidths(table, edges, dom.getBoundingClientRect().width);
    const original = new Map<number, unknown>();
    const map = TableMap.get(table);
    for (const cellPos of new Set(map.map)) original.set(cellPos, table.nodeAt(cellPos)?.attrs.colwidth ?? null);
    const startX = e.clientX;
    let current = start;
    let moved = false;
    const write = (widths: number[], history: boolean) => setWidths(this.view, pos, (_c, left, right) => widths.slice(left, right), history);
    const move = (ev: PointerEvent) => {
      moved = true;
      current = resized(kind, col, start, Math.round(ev.clientX - startX));
      write(current, false);
    };
    const end = () => {
      window.removeEventListener('pointermove', move);
      window.removeEventListener('pointerup', end);
      window.removeEventListener('pointercancel', end);
      document.documentElement.style.cursor = '';
      this.dragging = false;
      if (!moved) return;
      // 드래그 중의 변경은 되돌리기에 넣지 않고, 끝날 때 한 번의 변경으로 기록한다
      setWidths(this.view, pos, (cellPos) => original.get(cellPos) ?? null, false);
      write(current, true);
    };
    this.dragging = true;
    document.documentElement.style.cursor = 'col-resize';
    window.addEventListener('pointermove', move);
    window.addEventListener('pointerup', end);
    window.addEventListener('pointercancel', end);
  }
}

export const TableResizeBars = Extension.create({
  name: 'tableResizeBars',
  addProseMirrorPlugins() {
    return [new Plugin({ key: new PluginKey('tableResizeBars'), view: (view) => new ResizeBars(view) })];
  },
});
