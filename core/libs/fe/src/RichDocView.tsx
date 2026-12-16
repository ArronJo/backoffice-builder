'use client';
// 공지 본문 표시 (docs/22. 공지사항.md §4). 문서 JSON 을 React 요소로만 그린다 — HTML 로 해석하지 않고, 모르는 노드는 그리지 않는다
// 글자 모양(Atlas 글자 단계 · rule 선 표 · ink 링크)은 에디터와 함께 richDoc.module.css 한 곳에서 정한다
import type { CSSProperties, ReactNode } from 'react';
import { SecureImage } from './LoginNotices';
import classes from './richDoc.module.css';

type Mark = { type: string; attrs?: { href?: unknown } };
type DocNode = { type: string; text?: string; attrs?: Record<string, unknown>; marks?: Mark[]; content?: DocNode[] };
type ImageSource = { path: string; number: string };
type Align = 'left' | 'center' | 'right' | 'justify';

/**
 * 이미지 테두리 — 저장값은 이름뿐이고 실제 색은 여기서만 정한다 (docs/22. 공지사항.md §3-11).
 * 글쓴이가 고른 본문 색이라 화면 틀 토큰(ink · rule …)이 아니라 고정 값이다 — 다크 모드에서도 같은 색으로 보인다(전: Mantine gray-5 · black · blue-6 · red-6 · green-6 · orange-6)
 */
export const IMAGE_BORDER_COLORS = [
  { key: 'gray', label: '회색', color: '#adb5bd' },
  { key: 'black', label: '검정', color: '#000000' },
  { key: 'blue', label: '파랑', color: '#228be6' },
  { key: 'red', label: '빨강', color: '#fa5252' },
  { key: 'green', label: '초록', color: '#40c057' },
  { key: 'orange', label: '주황', color: '#fd7e14' },
] as const;
export const IMAGE_BORDER_WIDTHS = [1, 2, 4] as const;

export function imageBorderStyle(attrs: Record<string, unknown> | undefined): CSSProperties {
  const color = IMAGE_BORDER_COLORS.find((c) => c.key === attrs?.borderColor)?.color;
  const width = IMAGE_BORDER_WIDTHS.find((w) => w === attrs?.borderWidth);
  return color && width ? { border: `${width}px solid ${color}`, borderRadius: 6 + width } : {};
}

function safeHref(v: unknown): string | null {
  if (typeof v !== 'string') return null;
  try {
    return new URL(v).protocol === 'https:' ? v : null;
  } catch {
    return null;
  }
}

/** 정렬은 정해진 네 값만 스타일로 옮긴다 */
function alignOf(n: DocNode): Align | undefined {
  const v = n.attrs?.textAlign;
  return v === 'left' || v === 'center' || v === 'right' || v === 'justify' ? v : undefined;
}

function span(v: unknown): number | undefined {
  return typeof v === 'number' && Number.isInteger(v) && v > 1 && v <= 50 ? v : undefined;
}

function textNode(n: DocNode): ReactNode {
  let out: ReactNode = n.text ?? '';
  for (const m of n.marks ?? []) {
    if (m.type === 'bold') out = <strong>{out}</strong>;
    else if (m.type === 'italic') out = <em>{out}</em>;
    else if (m.type === 'strike') out = <s>{out}</s>;
    else if (m.type === 'link') {
      const href = safeHref(m.attrs?.href);
      if (href) {
        out = (
          <a href={href} target="_blank" rel="noopener noreferrer">
            {out}
          </a>
        );
      }
    }
  }
  return out;
}

function kids(n: DocNode, img: ImageSource): ReactNode {
  return (n.content ?? []).map((c, i) => <DocPart key={i} n={c} img={img} />);
}

function ImagePart({ n, img }: { n: DocNode; img: ImageSource }) {
  const id = n.attrs?.id;
  if (typeof id !== 'string' || !/^[0-9a-f]{32}$/.test(id)) return null;
  const w = n.attrs?.width;
  const width = typeof w === 'number' && Number.isInteger(w) && w >= 10 && w <= 100 ? w : undefined;
  const box: CSSProperties = { ...imageBorderStyle(n.attrs), ...(width ? { width: `${width}%` } : {}) };
  return (
    <div className={classes.docImage} style={{ textAlign: alignOf(n) }}>
      <span className={classes.imageBox} style={box}>
        <SecureImage path={img.path} number={img.number} id={id} alt="공지 이미지" fill={width !== undefined} />
      </span>
    </div>
  );
}

const CELL_MIN_WIDTH = 48;
const MAX_COL_WIDTH = 2000;

/** 표의 열별 너비(px) — 병합 칸을 따져 어느 열의 값인지 찾는다. 정하지 않은 열은 null */
function columnWidths(table: DocNode): (number | null)[] {
  const widths = new Map<number, number>();
  let covered = new Map<number, number>(); // 윗행 병합이 아직 차지한 열 → 남은 행 수
  let count = 0;
  for (const row of table.content ?? []) {
    const next = new Map<number, number>();
    for (const [c, left] of covered) if (left > 1) next.set(c, left - 1);
    let col = 0;
    for (const cell of row.content ?? []) {
      while (covered.has(col)) col++;
      const cols = span(cell.attrs?.colspan) ?? 1;
      const rows = span(cell.attrs?.rowspan) ?? 1;
      const given = Array.isArray(cell.attrs?.colwidth) ? (cell.attrs.colwidth as unknown[]) : [];
      for (let i = 0; i < cols; i++) {
        const w = given.at(i);
        if (typeof w === 'number' && Number.isInteger(w) && w > 0 && w <= MAX_COL_WIDTH && !widths.has(col + i)) widths.set(col + i, w);
        if (rows > 1) next.set(col + i, rows - 1);
      }
      col += cols;
      count = Math.max(count, col);
    }
    covered = next;
  }
  return Array.from({ length: count }, (_, i) => widths.get(i) ?? null);
}

function TablePart({ n, img }: { n: DocNode; img: ImageSource }) {
  const cols = columnWidths(n);
  const sized = cols.some((w) => w !== null);
  const total = cols.reduce<number>((a, w) => a + (w ?? CELL_MIN_WIDTH), 0);
  // 에디터와 같게 — 모든 열이 정해지면 그 합이 표 너비, 일부만 정해지면 합을 최소 너비로 둔다
  const style: CSSProperties = !sized ? {} : cols.every((w) => w !== null) ? { width: total } : { minWidth: total };
  return (
    <div className={classes.tableScroll}>
      <table style={style}>
        {sized && (
          <colgroup>
            {cols.map((w, i) => (
              <col key={i} style={w === null ? undefined : { width: w }} />
            ))}
          </colgroup>
        )}
        <tbody>{kids(n, img)}</tbody>
      </table>
    </div>
  );
}

function DocPart({ n, img }: { n: DocNode; img: ImageSource }): ReactNode {
  const textAlign = alignOf(n);
  switch (n.type) {
    case 'text':
      return textNode(n);
    case 'hardBreak':
      return <br />;
    case 'paragraph':
      return <p style={{ textAlign }}>{kids(n, img)}</p>;
    case 'heading': {
      // 크기 · 여백은 에디터와 함께 richDoc.module.css 한 곳에서 정한다
      const Tag = n.attrs?.level === 1 ? 'h1' : n.attrs?.level === 2 ? 'h2' : 'h3';
      return <Tag style={{ textAlign }}>{kids(n, img)}</Tag>;
    }
    case 'bulletList':
      return <ul>{kids(n, img)}</ul>;
    case 'orderedList':
      return <ol>{kids(n, img)}</ol>;
    case 'listItem':
      return <li>{kids(n, img)}</li>;
    case 'blockquote':
      return <blockquote>{kids(n, img)}</blockquote>;
    case 'horizontalRule':
      return <hr />;
    case 'image':
      return <ImagePart n={n} img={img} />;
    case 'table':
      return <TablePart n={n} img={img} />;
    case 'tableRow':
      return <tr>{kids(n, img)}</tr>;
    case 'tableCell':
      return (
        <td colSpan={span(n.attrs?.colspan)} rowSpan={span(n.attrs?.rowspan)}>
          {kids(n, img)}
        </td>
      );
    case 'tableHeader':
      return (
        <th colSpan={span(n.attrs?.colspan)} rowSpan={span(n.attrs?.rowspan)}>
          {kids(n, img)}
        </th>
      );
    default:
      return null;
  }
}

export function RichDocView({ json, imagePath, number }: { json: string; imagePath: string; number: string }) {
  let doc: DocNode | null = null;
  try {
    doc = JSON.parse(json) as DocNode;
  } catch {
    doc = null;
  }
  if (!doc || doc.type !== 'doc') return <p className="text-body text-graphite">내용을 표시할 수 없습니다.</p>;
  return <div className={classes.doc}>{kids(doc, { path: imagePath, number })}</div>;
}
