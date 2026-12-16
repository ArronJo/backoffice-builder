'use client';
// 공지 에디터 — Tiptap. 저장 형식은 문서 JSON 이고, 서버가 허용 목록으로 다시 검사한다 (docs/22. 공지사항.md §3 · §4)
// 도구 막대는 Atlas 모양으로 직접 그린다(예전 Mantine 에디터 틀을 쓰지 않는다): 조용한 아이콘 버튼(aria-label + 툴팁) · 묶음 사이 rule 선 ·
// 켜진 도구는 field 바탕 · ink 글자 · 머리글 아래에 붙는다(sticky). 명령 · 확장 설정은 예전과 같아 저장되는 JSON 도 같다
import {
  ArrowRedo20Regular,
  ArrowUndo20Regular,
  BorderAll20Regular,
  Image20Regular,
  LineHorizontal120Regular,
  Link20Regular,
  LinkDismiss20Regular,
  Open20Regular,
  Table20Regular,
  TableAdd20Regular,
  TableCellsMerge20Regular,
  TableCellsSplit20Regular,
  TableDeleteColumn20Regular,
  TableDeleteRow20Regular,
  TableDismiss20Regular,
  TableFreezeRow20Regular,
  TableMoveAbove20Regular,
  TableMoveBelow20Regular,
  TableMoveLeft20Regular,
  TableMoveRight20Regular,
  TextAlignCenter20Regular,
  TextAlignJustify20Regular,
  TextAlignLeft20Regular,
  TextAlignRight20Regular,
  TextBold20Regular,
  TextBulletListLtr20Regular,
  TextHeader120Regular,
  TextHeader220Regular,
  TextHeader320Regular,
  TextItalic20Regular,
  TextNumberListLtr20Regular,
  TextQuote20Regular,
  TextStrikethrough20Regular,
} from '@fluentui/react-icons';
import { TableKit } from '@tiptap/extension-table';
import TextAlign from '@tiptap/extension-text-align';
import { EditorContent, Node, NodeViewWrapper, ReactNodeViewRenderer, useEditor, useEditorState, type Editor, type NodeViewProps } from '@tiptap/react';
import StarterKit from '@tiptap/starter-kit';
import {
  useEffect,
  useRef,
  useState,
  type ButtonHTMLAttributes,
  type KeyboardEvent,
  type MouseEvent as ReactMouseEvent,
  type PointerEvent as ReactPointerEvent,
  type ReactNode,
  type Ref,
  type RefObject,
} from 'react';
import { SecureImage } from './LoginNotices';
import { IMAGE_BORDER_COLORS, IMAGE_BORDER_WIDTHS, imageBorderStyle } from './RichDocView';
import classes from './richDoc.module.css';
import { CELL_MIN_WIDTH, TableResizeBars } from './tableResize';
import { Button, cx, DropdownMenu, Popover, TextField, Tooltip, type MenuItem } from './ui';

export type EditorImageContext = { path: string; number: string };

const MIN_WIDTH = 10;
const MAX_WIDTH = 100;
const KEY_STEP = 5;
const clampWidth = (v: number) => Math.min(MAX_WIDTH, Math.max(MIN_WIDTH, Math.round(v)));

/** 이미지 — 양옆 조절 바로 가로 크기(본문 폭의 %)만 바꾼다. 세로는 비율대로 따라간다 */
function ImageView({ node, extension, updateAttributes, selected }: NodeViewProps) {
  const ctx = (extension.options as { context: RefObject<EditorImageContext> }).context.current;
  const wrap = useRef<HTMLDivElement>(null);
  const box = useRef<HTMLSpanElement>(null);
  const [dragging, setDragging] = useState<number | null>(null);
  const stored = typeof node.attrs.width === 'number' ? node.attrs.width : null;
  const width = dragging ?? stored;
  const align = typeof node.attrs.textAlign === 'string' ? node.attrs.textAlign : undefined;

  const current = () => {
    const whole = wrap.current?.clientWidth ?? 0;
    const now = box.current?.getBoundingClientRect().width ?? 0;
    return whole > 0 ? clampWidth((now / whole) * 100) : MAX_WIDTH;
  };

  const startDrag = (side: 'left' | 'right') => (e: ReactPointerEvent<HTMLButtonElement>) => {
    e.preventDefault();
    e.stopPropagation();
    const whole = wrap.current?.clientWidth ?? 0;
    if (whole <= 0) return;
    const startX = e.clientX;
    const startPx = box.current?.getBoundingClientRect().width ?? 0;
    // 가운데 정렬은 양쪽으로 함께 늘어나므로 움직인 거리의 두 배가 폭이 된다
    const factor = align === 'center' ? 2 : 1;
    const sign = side === 'left' ? -1 : 1;
    let last = clampWidth((startPx / whole) * 100);
    const move = (ev: PointerEvent) => {
      last = clampWidth(((startPx + (ev.clientX - startX) * sign * factor) / whole) * 100);
      setDragging(last);
    };
    const up = () => {
      window.removeEventListener('pointermove', move);
      window.removeEventListener('pointerup', up);
      window.removeEventListener('pointercancel', up);
      updateAttributes({ width: last });
      setDragging(null);
    };
    window.addEventListener('pointermove', move);
    window.addEventListener('pointerup', up);
    window.addEventListener('pointercancel', up);
  };

  const onKey = (side: 'left' | 'right') => (e: KeyboardEvent<HTMLButtonElement>) => {
    if (e.key !== 'ArrowLeft' && e.key !== 'ArrowRight') return;
    e.preventDefault();
    e.stopPropagation();
    const outward = (side === 'right') === (e.key === 'ArrowRight');
    updateAttributes({ width: clampWidth((stored ?? current()) + (outward ? KEY_STEP : -KEY_STEP)) });
  };

  const handle = (side: 'left' | 'right') => (
    <button
      type="button"
      data-image-handle={side}
      role="slider"
      aria-label={side === 'left' ? '이미지 왼쪽 크기 조절' : '이미지 오른쪽 크기 조절'}
      aria-orientation="horizontal"
      aria-valuemin={MIN_WIDTH}
      aria-valuemax={MAX_WIDTH}
      aria-valuenow={width ?? MAX_WIDTH}
      title="드래그하시면 가로 크기가 바뀝니다"
      className={`${classes.handle} ${side === 'left' ? classes.handleLeft : classes.handleRight}`}
      onPointerDown={startDrag(side)}
      onKeyDown={onKey(side)}
    />
  );

  return (
    <NodeViewWrapper ref={wrap} className={classes.docImage} style={{ textAlign: align }}>
      <span
        ref={box}
        className={`${classes.imageBox} ${selected ? classes.imageSelected : ''}`}
        style={{ ...imageBorderStyle(node.attrs), ...(width ? { width: `${width}%` } : {}) }}
        contentEditable={false}
      >
        <SecureImage path={ctx.path} number={ctx.number} id={String(node.attrs.id)} alt="공지 이미지" fill={width !== null} />
        {handle('left')}
        {handle('right')}
      </span>
    </NodeViewWrapper>
  );
}

/** 이미지는 첨부 ID 와 가로 폭만 가진다. HTML 에서 읽는 규칙이 없어 붙여넣은 외부 이미지 · 태그는 들어오지 않는다 */
const NoticeImage = Node.create<{ context: RefObject<EditorImageContext> | null }>({
  name: 'image',
  group: 'block',
  atom: true,
  draggable: true,
  selectable: true,
  addOptions: () => ({ context: null }),
  addAttributes: () => ({ id: { default: null }, width: { default: null }, borderColor: { default: null }, borderWidth: { default: null } }),
  parseHTML: () => [],
  renderHTML: ({ node }) => ['div', { 'data-notice-image': String(node.attrs.id) }],
  addNodeView() {
    return ReactNodeViewRenderer(ImageView, {
      stopEvent: ({ event }) => event.target instanceof HTMLElement && event.target.dataset.imageHandle !== undefined,
    });
  },
});

function parseDoc(text: string): object {
  try {
    const d = JSON.parse(text) as { type?: string };
    if (d?.type === 'doc') return d;
  } catch {
    // 비어 있거나 문서가 아니면 빈 문서로 연다
  }
  return { type: 'doc', content: [{ type: 'paragraph' }] };
}

type Chain = ReturnType<Editor['chain']>;

/** 도구 단추 모양 — 조용한 아이콘(graphite), 올리면 field 바탕, 켜진 것(aria-pressed) · 열린 것(aria-expanded)은 field 바탕 · ink 글자 */
const TOOL_CLASS = cx(
  'grid size-8 shrink-0 place-items-center rounded-control text-graphite transition-colors motion-reduce:transition-none',
  'hover:bg-field hover:text-ink aria-pressed:bg-field aria-pressed:text-ink aria-expanded:bg-field aria-expanded:text-ink',
  'disabled:pointer-events-none disabled:opacity-40',
);

/** 단추를 눌러도 본문 초점 · 고른 범위를 잃지 않게 한다 */
const keepSelection = (e: ReactMouseEvent) => e.preventDefault();

/**
 * 도구 단추 하나 — [label] 은 화면 낭독기 이름(aria-label), [tip] 은 올리거나 초점이 가면 뜨는 설명(툴팁).
 * [active] 를 주면 켜고 끄는 단추(aria-pressed)다
 */
function Tool({
  label,
  tip,
  active,
  children,
  buttonRef,
  ...rest
}: Omit<ButtonHTMLAttributes<HTMLButtonElement>, 'aria-label' | 'aria-pressed'> & {
  label: string;
  tip: string;
  active?: boolean;
  children: ReactNode;
  buttonRef?: Ref<HTMLButtonElement>;
}) {
  return (
    <Tooltip label={tip} side="bottom">
      <button ref={buttonRef} type="button" aria-label={label} aria-pressed={active} className={TOOL_CLASS} onMouseDown={keepSelection} {...rest}>
        {children}
      </button>
    </Tooltip>
  );
}

/** 도구 묶음 — 묶음 사이는 세로 rule 선으로 나눈다 */
function ToolGroup({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div role="group" aria-label={label} className="flex items-center gap-0.5 border-l border-rule pl-1.5 first:border-l-0 first:pl-0">
      {children}
    </div>
  );
}

/** 링크 — https 주소만 저장된다(isAllowedUri). 빈 주소로 저장하면 링크를 푼다. [새 창] 단추는 target=_blank 를 켜고 끈다 */
function LinkControl({ editor }: { editor: Editor | null }) {
  const [open, setOpen] = useState(false);
  const [url, setUrl] = useState('');
  const [external, setExternal] = useState(false);
  const input = useRef<HTMLInputElement>(null);
  const active = useEditorState({ editor, selector: ({ editor: e }) => (e && !e.isDestroyed ? e.isActive('link') : false) }) ?? false;

  useEffect(() => {
    if (open) input.current?.focus();
  }, [open]);

  const change = (v: boolean) => {
    if (v) {
      const attrs = editor?.getAttributes('link') as { href?: string; target?: string | null } | undefined;
      setUrl(attrs?.href ?? '');
      setExternal(attrs?.href ? attrs.target === '_blank' : false);
    } else {
      setUrl('');
      setExternal(false);
    }
    setOpen(v);
  };

  const save = () => {
    change(false);
    if (!editor) return;
    const c = editor.chain().focus().extendMarkRange('link');
    if (url === '') c.unsetLink().run();
    else c.setLink({ href: url, target: external ? '_blank' : null }).run();
  };

  const externalLabel = external ? '새 창으로 열기' : '같은 창으로 열기';
  return (
    <Popover
      label="링크 주소"
      open={open}
      onOpenChange={change}
      width="w-80"
      trigger={(p) => (
        <Tool
          label="링크"
          tip="링크 넣기 — https 주소만 쓸 수 있습니다"
          active={active}
          disabled={!editor}
          buttonRef={p.ref}
          onClick={p.onClick}
          aria-expanded={p['aria-expanded']}
          aria-controls={p['aria-controls']}
          aria-haspopup={p['aria-haspopup']}
        >
          <Link20Regular aria-hidden="true" />
        </Tool>
      )}
    >
      <div className="flex items-end gap-2">
        <TextField
          ref={input}
          label="링크 주소"
          size="sm"
          type="url"
          placeholder="https://"
          value={url}
          className="min-w-0 flex-1"
          onChange={(e) => setUrl(e.currentTarget.value)}
          onKeyDown={(e) => {
            if (e.key === 'Enter') {
              e.preventDefault();
              save();
            }
          }}
        />
        <Tooltip label={externalLabel} side="bottom">
          <button type="button" aria-label={externalLabel} aria-pressed={external} className={TOOL_CLASS} onClick={() => setExternal((v) => !v)}>
            <Open20Regular aria-hidden="true" />
          </button>
        </Tooltip>
        <Button size="sm" variant="primary" onClick={save}>
          저장
        </Button>
      </div>
    </Popover>
  );
}

const DEFAULT_BORDER_WIDTH = 2;

/** 이미지 테두리 — 이미지를 고른 동안만 켜진다. 정해진 색 · 두께만 고를 수 있다 */
function ImageBorderControl({ editor }: { editor: Editor | null }) {
  const [opened, setOpened] = useState(false);
  const state = useEditorState({
    editor,
    selector: ({ editor: e }) => {
      const attrs = e?.getAttributes('image');
      return { active: e?.isActive('image') ?? false, color: attrs?.borderColor as string | null | undefined, width: attrs?.borderWidth as number | null | undefined };
    },
  });
  const active = state?.active ?? false;
  const apply = (borderColor: string | null, borderWidth: number | null) => {
    editor?.chain().focus().updateAttributes('image', { borderColor, borderWidth }).run();
  };
  return (
    <Popover
      label="이미지 테두리"
      open={opened && active}
      onOpenChange={setOpened}
      width="w-64"
      trigger={(p) => (
        <Tool
          label="이미지 테두리"
          tip="이미지 테두리 — 이미지를 고른 뒤 색과 두께를 정합니다"
          active={!!state?.color}
          disabled={!active}
          buttonRef={p.ref}
          onClick={p.onClick}
          aria-expanded={p['aria-expanded']}
          aria-controls={p['aria-controls']}
          aria-haspopup={p['aria-haspopup']}
        >
          <BorderAll20Regular aria-hidden="true" />
        </Tool>
      )}
    >
      <div className="flex flex-col gap-3">
        <p className="text-caption font-medium text-ink">테두리 색</p>
        <div className="flex flex-wrap gap-2">
          {IMAGE_BORDER_COLORS.map((c) => (
            <button
              key={c.key}
              type="button"
              aria-label={`테두리 ${c.label}`}
              aria-pressed={state?.color === c.key}
              title={c.label}
              onMouseDown={keepSelection}
              onClick={() => apply(c.key, state?.width ?? DEFAULT_BORDER_WIDTH)}
              className="size-6 cursor-pointer rounded-full border border-rule ring-offset-2 ring-offset-paper aria-pressed:ring-2 aria-pressed:ring-ink"
              style={{ backgroundColor: c.color }}
            />
          ))}
        </div>
        <p className="text-caption font-medium text-ink">테두리 두께</p>
        <div className="flex flex-wrap gap-1">
          {IMAGE_BORDER_WIDTHS.map((w) => (
            <Button
              key={w}
              size="sm"
              variant={state?.width === w ? 'primary' : 'outline'}
              disabled={!state?.color}
              aria-pressed={state?.width === w}
              onMouseDown={keepSelection}
              onClick={() => apply(state?.color ?? null, w)}
            >
              {w}px
            </Button>
          ))}
          <Button size="sm" variant="quiet" disabled={!state?.color} onMouseDown={keepSelection} onClick={() => apply(null, null)}>
            없음
          </Button>
        </div>
      </div>
    </Popover>
  );
}

/** 표 도구 — 도구 막대에는 버튼 하나, 기능은 메뉴로 묶는다 (넣기 · 머리글 / 행 · 열 추가 / 셀 / 삭제) */
function TableControls({ editor }: { editor: Editor | null }) {
  const state = useEditorState({
    editor,
    selector: ({ editor: e }) => ({
      inTable: e?.isActive('table') ?? false,
      merge: e?.can().mergeCells() ?? false,
      split: e?.can().splitCell() ?? false,
    }),
  });
  const inTable = state?.inTable ?? false;
  const run = (fn: (c: Chain) => Chain) => () => {
    if (editor) fn(editor.chain().focus()).run();
  };
  const item = (label: string, icon: ReactNode, disabled: boolean, go: (c: Chain) => Chain, group?: string, danger?: boolean): MenuItem => ({
    label,
    icon,
    disabled,
    danger,
    description: group,
    onSelect: run(go),
  });
  const items: MenuItem[] = [
    item('표 넣기', <TableAdd20Regular />, inTable, (c) => c.insertTable({ rows: 3, cols: 3, withHeaderRow: true })),
    item('머리글 행 켜기 · 끄기', <TableFreezeRow20Regular />, !inTable, (c) => c.toggleHeaderRow()),
    item('위에 행 추가', <TableMoveAbove20Regular />, !inTable, (c) => c.addRowBefore()),
    item('아래에 행 추가', <TableMoveBelow20Regular />, !inTable, (c) => c.addRowAfter()),
    item('왼쪽에 열 추가', <TableMoveLeft20Regular />, !inTable, (c) => c.addColumnBefore()),
    item('오른쪽에 열 추가', <TableMoveRight20Regular />, !inTable, (c) => c.addColumnAfter()),
    item('셀 병합', <TableCellsMerge20Regular />, !state?.merge, (c) => c.mergeCells(), '고른 칸을 하나로 합칩니다'),
    item('셀 분리', <TableCellsSplit20Regular />, !state?.split, (c) => c.splitCell(), '합친 칸을 다시 나눕니다'),
    item('행 삭제', <TableDeleteRow20Regular />, !inTable, (c) => c.deleteRow(), undefined, true),
    item('열 삭제', <TableDeleteColumn20Regular />, !inTable, (c) => c.deleteColumn(), undefined, true),
    item('표 삭제', <TableDismiss20Regular />, !inTable, (c) => c.deleteTable(), undefined, true),
  ];
  return (
    <ToolGroup label="표">
      <DropdownMenu
        label="표 도구"
        width="w-60"
        items={items}
        trigger={(p) => (
          <Tool
            label="표"
            tip="표 — 넣기 · 행과 열 추가 · 병합 · 삭제"
            active={inTable}
            disabled={!editor}
            buttonRef={p.ref}
            onClick={p.onClick}
            aria-expanded={p['aria-expanded']}
            aria-controls={p['aria-controls']}
            aria-haspopup={p['aria-haspopup']}
          >
            <Table20Regular aria-hidden="true" />
          </Tool>
        )}
      />
    </ToolGroup>
  );
}

/** 이미지 넣기 — JPEG · PNG 파일 고르기. 같은 파일을 다시 골라도 알리도록 고른 뒤 값을 비운다 */
function ImagePickControl({ onPick, busy }: { onPick: (files: File[]) => void; busy?: boolean }) {
  const file = useRef<HTMLInputElement>(null);
  return (
    <>
      <Tool label="이미지 넣기" tip="이미지 넣기 — JPEG · PNG 파일을 본문에 넣습니다" disabled={busy} onClick={() => file.current?.click()}>
        <Image20Regular aria-hidden="true" />
      </Tool>
      <input
        ref={file}
        type="file"
        multiple
        accept=".jpg,.jpeg,.png"
        hidden
        tabIndex={-1}
        aria-hidden="true"
        onChange={(e) => {
          const files = Array.from(e.currentTarget.files ?? []);
          e.currentTarget.value = '';
          onPick(files);
        }}
      />
    </>
  );
}

export function NoticeEditor({
  initial,
  context,
  onReady,
  onPickImages,
  onChange,
  busy,
  stickyOffset = 56,
}: {
  initial: string;
  context: RefObject<EditorImageContext>;
  onReady?: (e: Editor) => void;
  /** 없으면 이미지 버튼을 보이지 않는다 */
  onPickImages?: (files: File[]) => void;
  /** 내용이 바뀔 때 문서 JSON — 비어 있으면 빈 문자열 */
  onChange?: (json: string) => void;
  busy?: boolean;
  /** 도구 막대가 붙는 위치 — 기본은 화면 머리글(56px) 바로 아래 */
  stickyOffset?: number;
}) {
  const editor = useEditor({
    immediatelyRender: false,
    extensions: [
      StarterKit.configure({
        code: false,
        codeBlock: false,
        underline: false,
        heading: { levels: [1, 2, 3] },
        link: {
          openOnClick: false,
          autolink: false,
          linkOnPaste: false,
          protocols: [],
          isAllowedUri: (url) => {
            try {
              return !!url && new URL(url).protocol === 'https:';
            } catch {
              return false;
            }
          },
        },
      }),
      TextAlign.configure({ types: ['heading', 'paragraph', 'image'], alignments: ['left', 'center', 'right', 'justify'] }),
      TableKit.configure({ table: { resizable: false, cellMinWidth: CELL_MIN_WIDTH } }),
      TableResizeBars,
      NoticeImage.configure({ context }),
    ],
    content: parseDoc(initial),
    // 화면에만 붙는 속성(이름 · 역할)이다 — 문서 JSON 에는 들어가지 않는다
    editorProps: { attributes: { 'aria-label': '본문', 'aria-multiline': 'true', role: 'textbox' } },
    onUpdate: ({ editor: e }) => onChange?.(e.isEmpty ? '' : JSON.stringify(e.getJSON())),
  });

  useEffect(() => {
    if (editor) onReady?.(editor);
  }, [editor, onReady]);

  const s = useEditorState({
    editor,
    selector: ({ editor: e }) =>
      e && !e.isDestroyed
        ? {
            bold: e.isActive('bold'),
            italic: e.isActive('italic'),
            strike: e.isActive('strike'),
            h1: e.isActive('heading', { level: 1 }),
            h2: e.isActive('heading', { level: 2 }),
            h3: e.isActive('heading', { level: 3 }),
            left: e.isActive({ textAlign: 'left' }),
            center: e.isActive({ textAlign: 'center' }),
            right: e.isActive({ textAlign: 'right' }),
            justify: e.isActive({ textAlign: 'justify' }),
            bullet: e.isActive('bulletList'),
            ordered: e.isActive('orderedList'),
            quote: e.isActive('blockquote'),
            undo: e.can().undo(),
            redo: e.can().redo(),
          }
        : null,
  });
  const off = !editor;
  const run = (fn: (c: Chain) => Chain) => () => {
    if (editor) fn(editor.chain().focus()).run();
  };

  return (
    <div className={cx(classes.doc, 'rounded-surface border border-rule-strong bg-paper focus-within:border-ink')}>
      <div
        role="toolbar"
        aria-label="본문 서식 도구"
        className="sticky z-[5] flex flex-wrap items-center gap-x-1.5 gap-y-1 rounded-t-surface border-b border-rule bg-paper px-2 py-1.5"
        style={{ top: stickyOffset }}
      >
        <ToolGroup label="글자 모양">
          <Tool label="굵게" tip="굵게 — 고른 글자를 굵게 합니다" active={s?.bold ?? false} disabled={off} onClick={run((c) => c.toggleBold())}>
            <TextBold20Regular aria-hidden="true" />
          </Tool>
          <Tool label="기울임" tip="기울임 — 고른 글자를 기울입니다" active={s?.italic ?? false} disabled={off} onClick={run((c) => c.toggleItalic())}>
            <TextItalic20Regular aria-hidden="true" />
          </Tool>
          <Tool label="취소선" tip="취소선 — 고른 글자에 줄을 긋습니다" active={s?.strike ?? false} disabled={off} onClick={run((c) => c.toggleStrike())}>
            <TextStrikethrough20Regular aria-hidden="true" />
          </Tool>
        </ToolGroup>
        <ToolGroup label="제목">
          <Tool label="제목 1" tip="제목 1 — 가장 큰 제목입니다" active={s?.h1 ?? false} disabled={off} onClick={run((c) => c.toggleHeading({ level: 1 }))}>
            <TextHeader120Regular aria-hidden="true" />
          </Tool>
          <Tool label="제목 2" tip="제목 2 — 중간 크기 제목입니다" active={s?.h2 ?? false} disabled={off} onClick={run((c) => c.toggleHeading({ level: 2 }))}>
            <TextHeader220Regular aria-hidden="true" />
          </Tool>
          <Tool label="제목 3" tip="제목 3 — 작은 제목입니다" active={s?.h3 ?? false} disabled={off} onClick={run((c) => c.toggleHeading({ level: 3 }))}>
            <TextHeader320Regular aria-hidden="true" />
          </Tool>
        </ToolGroup>
        <ToolGroup label="정렬">
          <Tool label="왼쪽 정렬" tip="왼쪽 정렬" active={s?.left ?? false} disabled={off} onClick={run((c) => c.setTextAlign('left'))}>
            <TextAlignLeft20Regular aria-hidden="true" />
          </Tool>
          <Tool label="가운데 정렬" tip="가운데 정렬" active={s?.center ?? false} disabled={off} onClick={run((c) => c.setTextAlign('center'))}>
            <TextAlignCenter20Regular aria-hidden="true" />
          </Tool>
          <Tool label="오른쪽 정렬" tip="오른쪽 정렬" active={s?.right ?? false} disabled={off} onClick={run((c) => c.setTextAlign('right'))}>
            <TextAlignRight20Regular aria-hidden="true" />
          </Tool>
          <Tool label="양쪽 정렬" tip="양쪽 정렬 — 줄의 양 끝을 맞춥니다" active={s?.justify ?? false} disabled={off} onClick={run((c) => c.setTextAlign('justify'))}>
            <TextAlignJustify20Regular aria-hidden="true" />
          </Tool>
        </ToolGroup>
        <ToolGroup label="문단">
          <Tool label="글머리 목록" tip="글머리 목록" active={s?.bullet ?? false} disabled={off} onClick={run((c) => c.toggleBulletList())}>
            <TextBulletListLtr20Regular aria-hidden="true" />
          </Tool>
          <Tool label="번호 목록" tip="번호 목록" active={s?.ordered ?? false} disabled={off} onClick={run((c) => c.toggleOrderedList())}>
            <TextNumberListLtr20Regular aria-hidden="true" />
          </Tool>
          <Tool label="인용" tip="인용 — 다른 글을 옮긴 문단으로 표시합니다" active={s?.quote ?? false} disabled={off} onClick={run((c) => c.toggleBlockquote())}>
            <TextQuote20Regular aria-hidden="true" />
          </Tool>
          <Tool label="구분선" tip="구분선 — 가로줄을 넣습니다" disabled={off} onClick={run((c) => c.setHorizontalRule())}>
            <LineHorizontal120Regular aria-hidden="true" />
          </Tool>
        </ToolGroup>
        <ToolGroup label="링크 · 이미지">
          <LinkControl editor={editor} />
          <Tool label="링크 해제" tip="링크 해제" disabled={off} onClick={run((c) => c.unsetLink())}>
            <LinkDismiss20Regular aria-hidden="true" />
          </Tool>
          {onPickImages && <ImagePickControl onPick={onPickImages} busy={busy} />}
          {onPickImages && <ImageBorderControl editor={editor} />}
        </ToolGroup>
        <TableControls editor={editor} />
        <ToolGroup label="실행 기록">
          <Tool label="되돌리기" tip="되돌리기" disabled={!s?.undo} onClick={run((c) => c.undo())}>
            <ArrowUndo20Regular aria-hidden="true" />
          </Tool>
          <Tool label="다시 실행" tip="다시 실행" disabled={!s?.redo} onClick={run((c) => c.redo())}>
            <ArrowRedo20Regular aria-hidden="true" />
          </Tool>
        </ToolGroup>
      </div>
      <EditorContent editor={editor} />
    </div>
  );
}
