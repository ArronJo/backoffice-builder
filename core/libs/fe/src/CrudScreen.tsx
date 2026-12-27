'use client';
// 업무 화면 — 빌더가 만든 화면(ScreenSpec)을 그린다. 목록 · 검색 · 상세 · 등록 · 수정 · 삭제 · 다운로드 · 개인정보 보기 (API.md §7 · §8)
// 쓸 수 없는 기능의 버튼은 숨긴다. 판정은 서버가 한다 (docs/14. 빌더 구조.md §6-9)
// 모양: UI Pattern Atlas — filter row · data-table · activity-feed(글 목록) · 패턴 상세 화면(문서) · file-upload · modal-dialog · confirmation-dialog (ui/*)
import {
  Add20Regular,
  ArrowDownload16Regular,
  ArrowDownload20Regular,
  Attach16Regular,
  ChevronRight16Regular,
  Delete16Regular,
  Document20Regular,
  Eye20Regular,
  EyeOff20Regular,
  Image20Regular,
  Info16Regular,
  Search20Regular,
} from '@fluentui/react-icons';
import type { Editor } from '@tiptap/react';
import { useCallback, useEffect, useRef, useState, type FormEvent, type ReactNode } from 'react';
import { ApiError, isRedirected, messageOf, post, postFile, postForm, saveFile, sealFor, toJson, type PageOf, type PageSize, type Progress } from './api';
import { RequestAccessDialog } from './approvals';
import { DocHeader, FieldFrame, FilePickButton } from './docParts';
import { canSee, formatTime, todayKst } from './labels';
import { SecureImage } from './LoginNotices';
import { NoticeEditor, type EditorImageContext } from './NoticeEditor';
import { RichDocView } from './RichDocView';
import { useShell } from './shell';
import {
  Avatar,
  Button,
  CheckboxGroup,
  ConfirmDialog,
  DateTimeInput,
  Divider,
  EmptyState,
  Modal,
  Notice,
  Page,
  PageTitle,
  Pager,
  PasswordField,
  ProgressBar,
  Select,
  Table,
  TableWrap,
  Tag,
  Td,
  Textarea,
  TextField,
  Th,
  type NoticeValue,
} from './ui';

/** 칸 타입 — 숫자도 문자열로 주고받는다 (API.md §8) */
export type FieldType = 'string' | 'date' | 'boolean' | 'decimal' | 'integer' | 'richtext';

/** 업무 기능 (docs/14. 빌더 구조.md §6-3) */
export type ScreenFeature = 'list' | 'detail' | 'create' | 'update' | 'delete' | 'download';

/** 칸 하나 — 정의 파일에서 */
export type ScreenField = {
  name: string;
  label: string;
  type: FieldType;
  required: boolean;
  /** 0 은 제한 없음 */
  maxLength: number;
  /** 개인정보 종류(@Pii) — 없으면 null */
  pii: string | null;
  /** 목록 칸 */
  list: boolean;
  /** 검색 조건 */
  search: boolean;
  /** 서버가 세션 값으로 채우는 범위 칸 — 입력 양식에 넣지 않는다 (docs/14. 빌더 구조.md §6-10) */
  serverSet?: boolean;
  /** 고를 수 있는 값 — 판정은 서버가 다시 한다 */
  options?: { value: string; label: string }[];
  /** options 를 여러 개 고른다. 쉼표로 이어 보낸다 */
  multiple?: boolean;
  /** 등록 화면의 처음 값 */
  defaultValue?: string;
};

/** 첨부 파일 한 줄 (docs/21. 파일 저장.md) */
type AttachmentRow = { id: string; name: string; mime: string; size: string; scan: string; createdAt: string; createdBy: string };

const MAX_UPLOAD_BYTES = 30 * 1024 * 1024;
/** 팝업 안의 에디터 도구 막대가 붙는 위치 — 팝업 제목 줄은 스크롤 영역 밖이라 스크롤 영역 맨 위(0) */
const MODAL_HEADER_PX = 0;
/** 내용 팝업 폭 — 보통 화면의 60%, 넓어도 80%, 좁은 화면에서는 720px(또는 화면 폭)보다 줄지 않는다 (docs/16. 화면.md §1-32) */
const WIDE = 'clamp(min(720px, 95vw), 60vw, 80vw)';
/** 서버에서 형식 목록을 읽기 전 · 읽지 못했을 때의 파일 고르기 칸 값 — 판정은 서버가 한다 (docs/21. 파일 저장.md §4-8) */
const UPLOAD_ACCEPT = '.jpg,.jpeg,.png,.pdf,.xlsx,.docx,.pptx';
/** 이 길이 이상의 글 칸은 여러 줄로 입력한다 */
const LONG_TEXT = 500;

/** 업무 화면의 모양 — 빌더가 정의 파일에서 만든다 (`src/generated/<id>/<Name>Screen.tsx`) */
export type ScreenSpec = {
  /** 메뉴 id — API 는 `/api/<id>/...` */
  id: string;
  name: string;
  features: ScreenFeature[];
  /** 사용자가 결재로 권한을 받아야 쓰는 기능 */
  approval: ScreenFeature[];
  /** 개인정보 칸이 있다 — "개인정보 보기" 버튼이 붙는다 (docs/14. 빌더 구조.md §6-7) */
  hasPii: boolean;
  /** 첨부 파일을 붙이는 메뉴 */
  attachments?: boolean;
  fields: ScreenField[];
};

type Row = Record<string, unknown>;
type Values = Map<string, string>;

/** 응답 한 줄의 칸 값 */
function cell(row: Row, name: string): unknown {
  return new Map(Object.entries(row)).get(name);
}

function display(v: unknown): string {
  if (v === null || v === undefined || v === '') return '-';
  if (typeof v === 'boolean') return v ? '예' : '아니오';
  return String(v);
}

/** 고르는 칸은 값 대신 이름으로 보여 준다 */
function shown(f: ScreenField, v: unknown): string {
  if (!f.options || typeof v !== 'string' || v === '') return display(v);
  return v
    .split(',')
    .map((x) => f.options?.find((o) => o.value === x)?.label ?? x)
    .join(' · ');
}

/** 입력 값(문자열) → 보낼 값. boolean 은 true/false, 나머지는 문자열 (숫자도 문자열, API.md §1-1) */
function toValue(f: ScreenField, v: string): string | boolean {
  return f.type === 'boolean' ? v === 'true' : v;
}

/** 원문 보기 요청 — 그 API · 그 조회(본문 문자열 그대로)에 묶인다 (docs/07. 개인정보 처리.md §4-8) */
export type RevealRequest = { api: string; query: string; apply: (json: unknown) => void };

/** 오늘(한국 날짜) 쓴 글인가 — 글 목록의 '새 글' 표시 */
function isToday(iso: string | undefined): boolean {
  return !!iso && formatTime(iso).startsWith(todayKst());
}

/** 글 목록의 날짜 — 오늘이면 '오늘 08:32', 올해면 '11-25 08:32', 그 전이면 '2025-11-25' */
function whenText(iso: string | undefined): string {
  if (!iso) return '-';
  const t = formatTime(iso); // 2026-11-25 08:32:34
  if (t.startsWith(todayKst())) return `오늘 ${t.slice(11, 16)}`;
  if (t.slice(0, 4) === todayKst().slice(0, 4)) return `${t.slice(5, 10)} ${t.slice(11, 16)}`;
  return t.slice(0, 10);
}

export function CrudScreen({ spec }: { spec: ScreenSpec }) {
  const { dashboard, reload } = useShell();
  const role = dashboard.me.role;
  const menu = dashboard.menus.find((m) => m.id === spec.id);
  const can = (f: ScreenFeature) => spec.features.includes(f) && (menu?.features.includes(f) ?? false);
  const needsApproval = (f: ScreenFeature) => role === 'USER' && (menu?.approval.includes(f) ?? spec.approval.includes(f));
  const base = `/api/${spec.id}`;
  const searchFields = spec.fields.filter((f) => f.search);
  const listFields = spec.fields.filter((f) => f.list);
  // 문서형 메뉴(본문이 있는 게시판 등)의 제목 칸 — 목록에서 굵게 (docs/16. 화면.md §1-34)
  const titleField = spec.fields.some((f) => f.type === 'richtext') ? spec.fields.find((f) => f.type === 'string') : undefined;
  const titleName = titleField?.name;

  const [search, setSearch] = useState<Values>(new Map());
  const [applied, setApplied] = useState<Values>(new Map());
  const [page, setPage] = useState(1);
  const [size, setSize] = useState<PageSize>('10');
  const [data, setData] = useState<PageOf<Row> | null>(null);
  const [query, setQuery] = useState('');
  const [revealed, setRevealed] = useState(false);
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [detail, setDetail] = useState<{ row: Row; revealed: boolean } | null>(null);
  const [form, setForm] = useState<{ mode: 'create' | 'update'; row?: Row } | null>(null);
  const [deleting, setDeleting] = useState<string | null>(null);
  const [downloading, setDownloading] = useState(false);
  const [reveal, setReveal] = useState<RevealRequest | null>(null);
  const [access, setAccess] = useState<{ kind: 'PII_VIEW' | 'FEATURE'; target: string; reason: string } | null>(null);
  const [busy, setBusy] = useState(false);

  /** 결재가 필요하면 권한 요청으로 이어 준다 (API.md §8 APPROVAL_REQUIRED) */
  const fail = useCallback(
    (e: unknown) => {
      if (isRedirected(e)) return;
      if (e instanceof ApiError && e.code === 'APPROVAL_REQUIRED') {
        setAccess({ kind: 'FEATURE', target: e.text('target') ?? spec.id, reason: e.message });
        return;
      }
      setNotice({ intent: 'error', text: messageOf(e) });
    },
    [spec.id],
  );
  // 다시 그릴 때마다 새로 만들면 수정 팝업의 첨부 패널이 목록을 계속 다시 부르고, 그 요청이 세션을 끝없이 늘린다
  const formFail = useCallback(
    (e: unknown) => {
      if (e instanceof ApiError && e.code === 'APPROVAL_REQUIRED') setForm(null);
      fail(e);
    },
    [fail],
  );

  const searchBody = useCallback(
    (v: Values) => {
      const body = new Map<string, string | boolean>();
      for (const f of spec.fields.filter((x) => x.search)) {
        const x = v.get(f.name) ?? '';
        if (x !== '') body.set(f.name, toValue(f, x));
      }
      return body;
    },
    [spec.fields],
  );

  const load = useCallback(
    async (p: number, sz: PageSize, v: Values) => {
      const q = toJson({ ...Object.fromEntries(searchBody(v)), page: String(p), size: sz });
      try {
        setData(await post<PageOf<Row>>(`${base}/list`, undefined, { raw: q }));
        setQuery(q);
        setRevealed(false);
      } catch (e) {
        fail(e);
      }
    },
    [base, fail, searchBody],
  );

  /** 다시 가리기 — 가린 목록을 받지 못해도 원문은 화면에서 지운다 */
  const mask = () => {
    setData(null);
    setRevealed(false);
    void load(page, size, applied);
  };

  const listAllowed = can('list');
  useEffect(() => {
    if (listAllowed) void load(1, '10', new Map());
  }, [listAllowed, load]);

  if (!menu || !listAllowed) {
    return (
      <Page>
        <PageTitle>{spec.name}</PageTitle>
        <Notice value={{ intent: 'error', text: '이 화면을 쓸 권한이 없습니다.' }} />
      </Page>
    );
  }

  const submitSearch = (e: FormEvent) => {
    e.preventDefault();
    setPage(1);
    setApplied(search);
    void load(1, size, search);
  };

  /**
   * "개인정보 보기" — 사용자는 화면마다 결재로 받은 권한이 있어야 한다. 없으면 요청으로, 있으면 비밀번호 팝업으로 (docs/07. 개인정보 처리.md §4-12).
   * 권한 여부는 대시보드의 내 요청으로 먼저 보고, 서버가 거절하면(PII_ACCESS_REQUIRED · EXPIRED) 그때도 요청으로 잇는다.
   */
  const startReveal = async (req: RevealRequest) => {
    setNotice(null);
    if (role === 'USER') {
      const fresh = (await reload()) ?? dashboard;
      const mine = fresh.myRequests.filter((r) => r.kind === 'PII_VIEW' && r.target === spec.id);
      const valid = mine.some((r) => r.status === 'APPROVED' && (!r.expiresAt || new Date(r.expiresAt).getTime() > Date.now()));
      if (!valid) {
        if (mine.some((r) => r.status === 'PENDING')) {
          setNotice({ intent: 'info', text: '결재 중인 요청이 있습니다.' });
          return;
        }
        const expired = mine.some((r) => r.status === 'EXPIRED' || (r.status === 'APPROVED' && r.expiresAt && new Date(r.expiresAt).getTime() <= Date.now()));
        setAccess({
          kind: 'PII_VIEW',
          target: spec.id,
          reason: expired ? '권한이 만료되었습니다. 다시 요청하세요.' : '이 화면의 개인정보 보기 권한이 없습니다. 권한을 요청하세요.',
        });
        return;
      }
    }
    setReveal(req);
  };

  const revealList = () =>
    void startReveal({
      api: `${base}/list`,
      query,
      apply: (json) => {
        setData(json as PageOf<Row>);
        setRevealed(true);
      },
    });

  const openDetail = async (number: string) => {
    try {
      setDetail({ row: await post<Row>(`${base}/detail`, { number }), revealed: false });
    } catch (e) {
      fail(e);
    }
  };

  // 대시보드의 최근 목록에서 줄을 클릭하면 `?open=번호` 로 들어온다 — 상세 팝업을 한 번 열고 주소에서 뺀다 (docs/14. 빌더 구조.md §6-14)
  const opened = useRef(false);
  useEffect(() => {
    if (opened.current) return;
    opened.current = true;
    const url = new URL(window.location.href);
    const number = url.searchParams.get('open');
    if (!number) return;
    url.searchParams.delete('open');
    window.history.replaceState(null, '', url.pathname + url.search + url.hash);
    if (can('detail')) void openDetail(number);
    // 처음 그릴 때 한 번만
  }, []);

  const doDelete = async (number: string) => {
    setBusy(true);
    try {
      await post(`${base}/delete`, { number });
      setDeleting(null);
      setDetail(null);
      setNotice({ intent: 'success', text: `${number} 을(를) 삭제했습니다.` });
      void load(page, size, applied);
    } catch (e) {
      setDeleting(null);
      fail(e);
    } finally {
      setBusy(false);
    }
  };

  const showReveal = spec.hasPii && canSee.reveal(role);
  const numericField = (f: ScreenField) => f.type === 'decimal' || f.type === 'integer';
  const pager = data && (
    <Pager
      label={`${spec.name} 목록`}
      page={Number(data.page)}
      size={size}
      total={Number(data.total)}
      onChange={(p, sz) => {
        setPage(p);
        setSize(sz);
        void load(p, sz, applied);
      }}
    />
  );

  return (
    <Page>
      <PageTitle>{spec.name}</PageTitle>
      <Notice value={notice} />
      {revealed && <Notice value={{ intent: 'warning', text: '개인정보 원문을 보여 주는 중입니다. 다시 찾거나 화면을 벗어나면 가려집니다.' }} />}

      {/* 찾기 줄 — 조건 · 찾기 · 개인정보 보기 | 오른쪽 끝에 등록 · 다운로드 (Atlas filter row) */}
      <form className="flex flex-wrap items-end gap-4 rounded-surface border border-rule bg-paper px-6 py-4" onSubmit={submitSearch} aria-label={`${spec.name} 찾기`}>
        {searchFields.map((f) => (
          <FieldInput key={f.name} field={f} value={search.get(f.name) ?? ''} onChange={(v) => setSearch((m) => new Map(m).set(f.name, v))} forSearch />
        ))}
        <div className="flex flex-wrap items-center gap-2">
          <Button type="submit" variant="primary" leftIcon={<Search20Regular aria-hidden="true" />}>
            찾기
          </Button>
          {showReveal && (
            <Button leftIcon={<Eye20Regular aria-hidden="true" />} onClick={revealList} disabled={!data || data.items.length === 0 || revealed}>
              개인정보 보기
            </Button>
          )}
          {revealed && (
            <Button leftIcon={<EyeOff20Regular aria-hidden="true" />} onClick={mask}>
              다시 가리기
            </Button>
          )}
        </div>
        <span className="grow" />
        <div className="flex flex-wrap items-center gap-2">
          {can('create') && (
            <Button leftIcon={<Add20Regular aria-hidden="true" />} onClick={() => setForm({ mode: 'create' })}>
              {needsApproval('create') ? `${titleName ? '글쓰기' : '등록'} (결재 필요)` : titleName ? '글쓰기' : '등록'}
            </Button>
          )}
          {can('download') && (
            <Button leftIcon={<ArrowDownload20Regular aria-hidden="true" />} onClick={() => setDownloading(true)}>
              {needsApproval('download') ? '다운로드 (결재 필요)' : '다운로드'}
            </Button>
          )}
        </div>
      </form>

      {data && titleName && (
        <>
          {/* 문서형 메뉴(게시판 등) — 글 목록. 줄을 클릭하시면 상세 (docs/16. 화면.md §1-35) */}
          <ul className="divide-y divide-rule overflow-hidden rounded-surface border border-rule bg-paper" aria-label={`${spec.name} 목록`}>
            {data.items.map((r) => {
              const number = String(cell(r, 'number') ?? '');
              const at = cell(r, 'createdAt') as string | undefined;
              const excerpt = cell(r, 'excerpt');
              const files = Number(cell(r, 'files') ?? 0);
              const title = titleField ? shown(titleField, cell(r, titleField.name)) : number;
              return (
                <li key={number}>
                  <button
                    type="button"
                    className="group flex w-full flex-col gap-1 px-6 py-4 text-left focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-ink enabled:cursor-pointer enabled:hover:bg-field/60"
                    onClick={() => void openDetail(number)}
                    disabled={!can('detail')}
                    aria-label={`${title} 상세`}
                  >
                    <span className="flex flex-wrap items-baseline gap-x-2 gap-y-1">
                      {/* 문서 번호는 업무 번호 그대로 — 상세 · 첨부 · 감사 기록의 번호와 같게 (docs/16. 화면.md §1-35, 사용자 요청 2026-12-16) */}
                      <span className="font-mono text-micro text-subtle tabular-nums">{number}</span>
                      <span className="text-body font-semibold break-keep text-ink underline-offset-4 group-enabled:group-hover:underline">{title}</span>
                      {isToday(at) && <Tag tone="marker">새 글</Tag>}
                    </span>
                    {typeof excerpt === 'string' && excerpt && <span className="line-clamp-2 text-caption text-graphite">{excerpt}</span>}
                    <span className="inline-flex flex-wrap items-center gap-x-1 text-micro text-graphite tabular-nums">
                      {display(cell(r, 'createdBy'))} · {whenText(at)}
                      {files > 0 && (
                        <span className="inline-flex items-center gap-0.5">
                          {' · '}
                          <Attach16Regular aria-hidden="true" className="size-3.5" />
                          <span className="sr-only">첨부</span>
                          {files}
                        </span>
                      )}
                    </span>
                  </button>
                </li>
              );
            })}
            {data.items.length === 0 && (
              <li>
                <EmptyState inline title="글이 없습니다." />
              </li>
            )}
          </ul>
          {pager}
        </>
      )}

      {data && !titleName && (
        <>
          <TableWrap>
            <Table aria-label={`${spec.name} 목록`}>
              <thead>
                <tr>
                  <Th>번호</Th>
                  {listFields.map((f) => (
                    <Th key={f.name} numeric={numericField(f)}>
                      {f.label}
                    </Th>
                  ))}
                  {can('detail') && (
                    <Th className="w-0">
                      <span className="sr-only">상세</span>
                    </Th>
                  )}
                </tr>
              </thead>
              <tbody>
                {data.items.length === 0 && (
                  <tr>
                    <td colSpan={listFields.length + (can('detail') ? 2 : 1)}>
                      <EmptyState inline title="찾은 것이 없습니다" description="조건을 바꿔 다시 찾아보세요." />
                    </td>
                  </tr>
                )}
                {data.items.map((r) => {
                  const number = String(cell(r, 'number') ?? '');
                  return (
                    <tr key={number}>
                      <Td className="font-mono text-micro text-graphite">{number}</Td>
                      {listFields.map((f) => (
                        <Td key={f.name} numeric={numericField(f)}>
                          {shown(f, cell(r, f.name))}
                        </Td>
                      ))}
                      {can('detail') && (
                        <Td className="text-right">
                          <Button
                            size="sm"
                            variant="quiet"
                            rightIcon={<ChevronRight16Regular aria-hidden="true" />}
                            onClick={() => void openDetail(number)}
                            aria-label={`${number} 상세`}
                          >
                            상세
                          </Button>
                        </Td>
                      )}
                    </tr>
                  );
                })}
              </tbody>
            </Table>
          </TableWrap>
          {pager}
        </>
      )}

      {detail && (
        <Modal
          open
          size={WIDE}
          title={`${spec.name} 상세`}
          onClose={() => setDetail(null)}
          actions={
            <>
              {showReveal && !detail.revealed && (
                <Button
                  leftIcon={<Eye20Regular aria-hidden="true" />}
                  onClick={() => {
                    const number = String(cell(detail.row, 'number') ?? '');
                    void startReveal({ api: `${base}/detail`, query: toJson({ number }), apply: (json) => setDetail({ row: json as Row, revealed: true }) });
                  }}
                >
                  개인정보 보기
                </Button>
              )}
              {can('update') && <Button onClick={() => setForm({ mode: 'update', row: detail.row })}>{needsApproval('update') ? '수정 (결재 필요)' : '수정'}</Button>}
              {can('delete') && (
                <Button variant="dangerOutline" onClick={() => setDeleting(String(cell(detail.row, 'number') ?? ''))}>
                  {needsApproval('delete') ? '삭제 (결재 필요)' : '삭제'}
                </Button>
              )}
              <Button variant="primary" onClick={() => setDetail(null)}>
                닫기
              </Button>
            </>
          }
        >
          <div className="flex flex-col gap-6">
            {detail.revealed && <Notice value={{ intent: 'warning', text: '개인정보 원문을 보여 주는 중입니다. 닫으면 가려집니다.' }} />}
            <DetailList spec={spec} row={detail.row} />
            {spec.attachments && (
              <>
                <Divider />
                <AttachmentPanel base={base} number={String(cell(detail.row, 'number') ?? '')} canEdit={false} onError={fail} />
              </>
            )}
          </div>
        </Modal>
      )}

      {form && (
        <FormDialog
          // 등록 → 수정으로 바뀌면 새 양식으로 다시 그린다
          key={`${form.mode}-${String(cell(form.row ?? {}, 'number') ?? '')}`}
          spec={spec}
          mode={form.mode}
          row={form.row}
          onClose={() => setForm(null)}
          onSaved={(row, text) => {
            // 첨부는 번호가 생긴 뒤에 수정 팝업에서 올린다 — 첨부 메뉴는 등록한 뒤 수정 팝업을 바로 연다 (docs/16. 화면.md §1-33)
            if (form.mode === 'create' && spec.attachments) {
              setForm({ mode: 'update', row });
            } else {
              setForm(null);
              setDetail(form.mode === 'update' ? { row, revealed: false } : null);
            }
            setNotice({ intent: 'success', text });
            void load(page, size, applied);
          }}
          onError={formFail}
        />
      )}

      {deleting && (
        <ConfirmDialog open danger title="삭제" confirmText="삭제" busy={busy} onConfirm={() => void doDelete(deleting)} onCancel={() => setDeleting(null)}>
          {deleting} 을(를) 삭제합니까? 되돌릴 수 없습니다.
        </ConfirmDialog>
      )}

      {downloading && (
        <DownloadDialog
          onClose={() => setDownloading(false)}
          onDownload={async (reason, onProgress) => {
            const { blob, filename } = await postFile(`${base}/download`, { reason, ...Object.fromEntries(searchBody(applied)) }, onProgress);
            saveFile(blob, filename);
          }}
          onError={(e) => {
            if (e instanceof ApiError && e.code === 'APPROVAL_REQUIRED') setDownloading(false);
            fail(e);
          }}
        />
      )}

      {reveal && (
        <RevealDialog
          request={reveal}
          onClose={() => setReveal(null)}
          onNeedAccess={(kind, reason) => {
            setReveal(null);
            setAccess({ kind, target: spec.id, reason });
          }}
        />
      )}

      <RequestAccessDialog
        open={access !== null}
        kind={access?.kind ?? 'PII_VIEW'}
        target={access?.target ?? spec.id}
        title={access?.kind === 'FEATURE' ? '기능 사용 권한 요청' : '개인정보 보기 권한 요청'}
        reason={access?.reason ?? ''}
        onClose={() => {
          setAccess(null);
          void reload();
        }}
      />
    </Page>
  );
}

/** 본문 칸 — 비어 있으면 안내 */
function BodyView({ spec, field, row, number }: { spec: ScreenSpec; field: ScreenField; row: Row; number: string }) {
  const v = cell(row, field.name);
  return (
    <section aria-label={field.label} className="py-2">
      {typeof v === 'string' && v ? (
        <RichDocView json={v} imagePath={`/api/${spec.id}/attachment/image`} number={number} />
      ) : (
        <p className="text-body-sm text-graphite">내용이 없습니다.</p>
      )}
    </section>
  );
}

/**
 * 상세 — 공지 상세와 같은 문서 모양 (docs/16. 화면.md §1-32).
 * 첫 글자 칸이 제목, 나머지 칸과 작성일 · 수정일은 머리 아래 표, 본문(richtext)은 문서 영역. 본문이 없으면 표만.
 */
function DetailList({ spec, row }: { spec: ScreenSpec; row: Row }) {
  const number = String(cell(row, 'number') ?? '');
  const titleField = spec.fields.find((f) => f.type === 'string');
  const bodies = spec.fields.filter((f) => f.type === 'richtext');
  const rest = spec.fields.filter((f) => f !== titleField && f.type !== 'richtext');
  const who = (by: unknown, at: unknown) => `${display(by)} · ${formatTime(at as string | undefined)}`;
  const facts = [
    ...rest.map((f) => ({ label: f.label, value: shown(f, cell(row, f.name)) as ReactNode })),
    // 작성일 · 수정일이 한 줄에 나란히 오도록, 앞 칸 수가 홀수면 빈 칸을 하나 둔다
    ...(rest.length % 2 === 1 ? [{ label: ' ', value: '' as ReactNode }] : []),
    { label: '작성일', value: who(cell(row, 'createdBy'), cell(row, 'createdAt')) },
    { label: '수정일', value: who(cell(row, 'updatedBy'), cell(row, 'updatedAt')) },
  ];
  const title = titleField ? shown(titleField, cell(row, titleField.name)) : number;
  // 문서형(본문이 있는 게시판 등) — 글 머리: 제목, 작성자 한 줄, 본문 (docs/16. 화면.md §1-36)
  if (bodies.length > 0) {
    const author = display(cell(row, 'createdBy'));
    const created = cell(row, 'createdAt') as string | undefined;
    const updated = cell(row, 'updatedAt') as string | undefined;
    const edited = updated && updated !== created;
    return (
      <article className="flex flex-col gap-4 break-keep">
        <header className="flex flex-col gap-3 border-b border-rule pb-5">
          <span className="flex flex-wrap items-center gap-x-3 gap-y-1">
            <Tag tone="outline">{spec.name}</Tag>
            <span className="font-mono text-micro text-graphite">{number}</span>
          </span>
          <h2 className="text-title font-semibold text-ink">{title}</h2>
          <div className="flex flex-wrap items-center gap-x-3 gap-y-1 text-caption text-graphite tabular-nums">
            <Avatar name={author} size="sm" />
            <span className="font-medium text-ink">{author}</span>
            <span>작성일 {formatTime(created)}</span>
            {edited && (
              <span>
                수정일 {formatTime(updated)} · {display(cell(row, 'updatedBy'))}
              </span>
            )}
          </div>
          {rest.length > 0 && (
            <dl className="flex flex-wrap gap-2">
              {rest.map((f) => (
                <div key={f.name} className="inline-flex items-center gap-1.5 rounded-tag bg-field px-2 py-0.5 text-micro">
                  <dt className="text-graphite">{f.label}</dt>
                  <dd className="font-medium text-ink">{shown(f, cell(row, f.name))}</dd>
                </div>
              ))}
            </dl>
          )}
        </header>
        {bodies.map((f) => (
          <BodyView key={f.name} spec={spec} field={f} row={row} number={number} />
        ))}
      </article>
    );
  }
  return <DocHeader mark={<Tag tone="outline">{spec.name}</Tag>} number={number} title={title} facts={facts} />;
}

/** 파일 크기 — 1MB 아래는 KB, 넘으면 MB */
function sizeText(size: string): string {
  const n = Number(size);
  return n < 1024 * 1024 ? `${Math.max(1, Math.round(n / 1024))}KB` : `${(n / 1024 / 1024).toFixed(2)}MB`;
}

/** 첨부 파일 — 목록 · 올리기 · 내려받기 · 삭제. 형식 · 크기 판정은 서버가 한다 */
export function AttachmentPanel({ base, number, canEdit, onError }: { base: string; number: string; canEdit: boolean; onError: (e: unknown) => void }) {
  const [rows, setRows] = useState<AttachmentRow[]>([]);
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [busy, setBusy] = useState(false);
  const [removing, setRemoving] = useState<AttachmentRow | null>(null);
  const [fetching, setFetching] = useState<AttachmentRow | null>(null);

  const load = useCallback(async () => {
    try {
      setRows(await post<AttachmentRow[]>(`${base}/attachment/list`, { number }));
    } catch (e) {
      onError(e);
    }
  }, [base, number, onError]);

  useEffect(() => {
    void load();
  }, [load]);

  // 지금 올릴 수 있는 형식 — 시스템 설정에서 켠 것 (docs/21. 파일 저장.md §4-8)
  const [types, setTypes] = useState<{ accept: string; exts: string[] } | null>(null);
  useEffect(() => {
    if (!canEdit) return;
    post<{ accept: string; exts: string[] }>('/api/attachment-types', {}).then(setTypes, () => setTypes(null));
  }, [canEdit]);

  const upload = async (files: File[]) => {
    setBusy(true);
    setNotice(null);
    const failed: string[] = [];
    for (const file of files) {
      if (file.size > MAX_UPLOAD_BYTES) {
        failed.push(`${file.name}: 파일은 30MB 까지 올릴 수 있습니다.`);
        continue;
      }
      const form = new FormData();
      form.append('number', number);
      form.append('file', file);
      try {
        await postForm<AttachmentRow>(`${base}/attachment/upload`, form);
      } catch (e) {
        if (isRedirected(e)) return;
        failed.push(`${file.name}: ${messageOf(e)}`);
      }
    }
    setBusy(false);
    setNotice(failed.length > 0 ? { intent: 'error', text: failed.join(' / ') } : { intent: 'success', text: '파일을 올렸습니다.' });
    await load();
  };

  const remove = async (row: AttachmentRow) => {
    setBusy(true);
    try {
      await post(`${base}/attachment/delete`, { number, id: row.id });
      setNotice({ intent: 'success', text: '파일을 삭제했습니다.' });
      await load();
    } catch (e) {
      onError(e);
    } finally {
      setBusy(false);
      setRemoving(null);
    }
  };

  return (
    <section aria-label="첨부 파일" className="flex flex-col gap-3">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <span className="inline-flex items-center gap-1.5 text-caption font-semibold text-ink">
          <Attach16Regular aria-hidden="true" />
          첨부 파일
          <span className="rounded-full bg-field px-2 text-micro font-medium text-graphite tabular-nums">{rows.length}</span>
        </span>
        {canEdit && (
          <FilePickButton size="sm" multiple accept={types?.accept ?? UPLOAD_ACCEPT} onFiles={(files) => void upload(files)} loading={busy}>
            {busy ? '처리 중' : '파일 올리기'}
          </FilePickButton>
        )}
      </div>
      <Notice value={notice} />
      {rows.length === 0 ? (
        <p className="text-caption text-graphite">첨부 파일이 없습니다.</p>
      ) : (
        <ul className="divide-y divide-rule rounded-surface border border-rule">
          {rows.map((r) => (
            <li key={r.id} className="flex items-start gap-3 px-4 py-3">
              <span aria-hidden="true" className="grid size-9 shrink-0 place-items-center rounded-control bg-field text-graphite">
                {r.mime.startsWith('image/') ? <Image20Regular /> : <Document20Regular />}
              </span>
              <span className="flex min-w-0 flex-1 flex-col gap-0.5">
                <span className="truncate text-caption font-medium text-ink">{r.name}</span>
                <span className="text-micro text-graphite tabular-nums">{sizeText(r.size)}</span>
                {(r.mime === 'image/jpeg' || r.mime === 'image/png') && (
                  <span className="mt-2 block max-w-xs overflow-hidden rounded-control border border-rule">
                    <SecureImage path={`${base}/attachment/image`} number={number} id={r.id} alt={r.name} />
                  </span>
                )}
              </span>
              <span className="flex shrink-0 items-center gap-1">
                <Button size="sm" variant="quiet" leftIcon={<ArrowDownload16Regular aria-hidden="true" />} onClick={() => setFetching(r)} aria-label={`${r.name} 내려받기`}>
                  내려받기
                </Button>
                {canEdit && (
                  <Button
                    size="sm"
                    variant="quiet"
                    className="text-negative hover:text-negative"
                    leftIcon={<Delete16Regular aria-hidden="true" />}
                    disabled={busy}
                    onClick={() => setRemoving(r)}
                    aria-label={`${r.name} 삭제`}
                  >
                    삭제
                  </Button>
                )}
              </span>
            </li>
          ))}
        </ul>
      )}
      {/* 도움말 — 목록 아래, 도움말 모양으로 */}
      {canEdit && (
        <p className="flex items-center gap-1 text-micro text-graphite">
          <Info16Regular aria-hidden="true" className="size-3.5 shrink-0" />
          {types ? (types.exts.length > 0 ? types.exts.join(' · ') : '지금은 올릴 수 있는 형식이 없습니다') : 'JPEG · PNG · PDF · xlsx · docx · pptx'}, 파일당 30MB · 글 하나에 20개
          · 모두 합쳐 200MB 까지 올릴 수 있습니다.
        </p>
      )}
      {canEdit && (
        <p className="flex items-center gap-1 text-micro text-graphite">
          <Info16Regular aria-hidden="true" className="size-3.5 shrink-0" />
          그림과 PDF 는 안전 검사를 위해 서버가 다시 만들어 저장합니다. 내용은 같지만 PDF 안의 전자서명은 검증되지 않습니다.
        </p>
      )}
      {removing && (
        <ConfirmDialog open danger title="첨부 파일 삭제" confirmText="삭제" busy={busy} onConfirm={() => void remove(removing)} onCancel={() => setRemoving(null)}>
          {removing.name} 을(를) 삭제합니까? 되돌릴 수 없습니다.
        </ConfirmDialog>
      )}
      {fetching && (
        <DownloadDialog
          text="이 파일을 내려받습니다. 사유가 감사 로그에 남습니다."
          onClose={() => setFetching(null)}
          onDownload={async (reason, onProgress) => {
            const { blob } = await postFile(`${base}/attachment/download`, { number, id: fetching.id, reason }, onProgress);
            saveFile(blob, fetching.name);
          }}
          onError={(e) => {
            setFetching(null);
            onError(e);
          }}
        />
      )}
    </section>
  );
}

/** 에디터 칸 — 이미지는 번호가 있는 첨부 메뉴의 글에만 넣는다 */
function RichField({
  spec,
  field,
  value,
  number,
  required,
  onChange,
  onError,
}: {
  spec: ScreenSpec;
  field: ScreenField;
  value: string;
  number: string;
  required?: boolean;
  onChange: (v: string) => void;
  onError: (text: string) => void;
}) {
  const base = `/api/${spec.id}`;
  const [start] = useState(value);
  const [busy, setBusy] = useState(false);
  const editor = useRef<Editor | null>(null);
  const image = useRef<EditorImageContext>({ path: `${base}/attachment/image`, number });
  const onReady = useCallback((e: Editor) => {
    editor.current = e;
  }, []);
  const insert = async (files: File[]) => {
    setBusy(true);
    for (const file of files) {
      const form = new FormData();
      form.append('number', number);
      form.append('file', file);
      try {
        const r = await postForm<AttachmentRow>(`${base}/attachment/upload`, form);
        editor.current
          ?.chain()
          .focus()
          .insertContent({ type: 'image', attrs: { id: r.id } })
          .run();
      } catch (e) {
        onError(`${file.name}: ${messageOf(e)}`);
      }
    }
    setBusy(false);
  };
  return (
    <FieldFrame label={field.label} required={required}>
      <NoticeEditor
        stickyOffset={MODAL_HEADER_PX}
        initial={start}
        context={image}
        onReady={onReady}
        onChange={onChange}
        onPickImages={spec.attachments && number ? (f) => void insert(f) : undefined}
        busy={busy}
      />
    </FieldFrame>
  );
}

/** 칸 하나의 입력 — 타입에 맞는 입력창. 찾기 줄에서는 폭을 줄인다 */
function FieldInput({
  field,
  value,
  onChange,
  forSearch,
  hint,
  required,
}: {
  field: ScreenField;
  value: string;
  onChange: (v: string) => void;
  forSearch?: boolean;
  hint?: string;
  required?: boolean;
}) {
  const width = forSearch ? 'w-48' : undefined;
  if (field.options && field.multiple && !forSearch) {
    const options = field.options;
    return (
      <CheckboxGroup
        label={field.label}
        required={required}
        description={hint}
        orientation="horizontal"
        options={options}
        value={value ? value.split(',') : []}
        onChange={(v) =>
          onChange(
            options
              .filter((o) => v.includes(o.value))
              .map((o) => o.value)
              .join(','),
          )
        }
      />
    );
  }
  if (field.options) {
    return (
      <Select className={width} label={field.label} required={required} description={hint} value={value} onChange={(e) => onChange(e.currentTarget.value)}>
        {(forSearch || !required) && <option value="">{forSearch ? '전체' : '선택 안 함'}</option>}
        {field.options.map((o) => (
          <option key={o.value} value={o.value}>
            {o.label}
          </option>
        ))}
      </Select>
    );
  }
  if (field.type === 'boolean') {
    return (
      <Select className={width} label={field.label} required={required} description={hint} value={value} onChange={(e) => onChange(e.currentTarget.value)}>
        <option value="">{forSearch ? '전체' : '선택 안 함'}</option>
        <option value="true">예</option>
        <option value="false">아니오</option>
      </Select>
    );
  }
  if (!forSearch && field.type === 'string' && field.maxLength >= LONG_TEXT) {
    return (
      <Textarea
        label={field.label}
        required={required}
        description={hint ?? `${field.maxLength}자까지`}
        value={value}
        maxLength={field.maxLength}
        rows={5}
        className="[&_textarea]:max-h-80"
        onChange={(e) => onChange(e.currentTarget.value)}
      />
    );
  }
  if (field.type === 'date') {
    return (
      <DateTimeInput kind="date" className={width} label={field.label} required={required} description={hint} value={value} onChange={(e) => onChange(e.currentTarget.value)} />
    );
  }
  const numeric = field.type === 'decimal' || field.type === 'integer';
  return (
    <TextField
      className={width}
      label={field.label}
      required={required}
      description={hint ?? (field.maxLength > 0 && !forSearch ? `${field.maxLength}자까지` : undefined)}
      type="text"
      inputMode={field.type === 'integer' ? 'numeric' : field.type === 'decimal' ? 'decimal' : undefined}
      inputClassName={numeric ? 'tabular-nums' : undefined}
      value={value}
      maxLength={field.maxLength > 0 && !numeric ? field.maxLength : undefined}
      onChange={(e) => onChange(e.currentTarget.value)}
    />
  );
}

/**
 * 등록 · 수정 — 수정은 바뀐 칸만 보낸다. 개인정보 칸은 가린 값으로 받았으므로 비워 두고, 새로 넣을 때만 보낸다
 * (가린 값을 그대로 돌려보내면 원문을 덮어쓴다).
 */
function FormDialog({
  spec,
  mode,
  row,
  onClose,
  onSaved,
  onError,
}: {
  spec: ScreenSpec;
  mode: 'create' | 'update';
  row?: Row;
  onClose: () => void;
  onSaved: (row: Row, text: string) => void;
  onError: (e: unknown) => void;
}) {
  const inputs = spec.fields.filter((f) => !f.serverSet);
  const initial = new Map<string, string>(
    inputs.map((f) => {
      const v = row && !f.pii ? cell(row, f.name) : undefined;
      if (!row && f.defaultValue) return [f.name, f.defaultValue];
      return [f.name, v === null || v === undefined ? '' : String(v)];
    }),
  );
  const [values, setValues] = useState<Values>(initial);
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [busy, setBusy] = useState(false);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setNotice(null);
    const body = new Map<string, string | boolean>();
    for (const f of inputs) {
      const v = values.get(f.name) ?? '';
      if (mode === 'create') {
        if (f.required && v.trim() === '') {
          setNotice({ intent: 'error', text: `${f.label} 을(를) 입력하세요.` });
          return;
        }
        if (v !== '') body.set(f.name, toValue(f, v));
      } else if (f.pii ? v !== '' : v !== (initial.get(f.name) ?? '')) {
        body.set(f.name, toValue(f, v));
      }
    }
    if (mode === 'update' && body.size === 0) {
      setNotice({ intent: 'info', text: '바뀐 칸이 없습니다.' });
      return;
    }
    setBusy(true);
    try {
      const number = row ? String(cell(row, 'number') ?? '') : '';
      const payload = mode === 'create' ? Object.fromEntries(body) : { number, ...Object.fromEntries(body) };
      const saved = await post<Row>(`/api/${spec.id}/${mode}`, payload);
      onSaved(saved, mode === 'create' ? `${String(cell(saved, 'number') ?? '')} 을(를) 등록했습니다.` : `${number} 을(를) 수정했습니다.`);
    } catch (err) {
      if (err instanceof ApiError && err.code !== 'APPROVAL_REQUIRED' && !isRedirected(err)) setNotice({ intent: 'error', text: err.message });
      else onError(err);
    } finally {
      setBusy(false);
    }
  };

  return (
    <Modal open size={WIDE} title={`${spec.name} ${mode === 'create' ? '등록' : '수정'}`} onClose={onClose}>
      {/* 저장 버튼이 양식 안에 있어야 Enter 로도 제출된다 — 그래서 버튼 줄을 Modal 의 actions 가 아니라 양식 안에 둔다 */}
      <form className="flex flex-col gap-5" onSubmit={(e) => void submit(e)} noValidate>
        <Notice value={notice} />
        {inputs.map((f) =>
          f.type === 'richtext' ? (
            <RichField
              key={f.name}
              spec={spec}
              field={f}
              value={values.get(f.name) ?? ''}
              number={row ? String(cell(row, 'number') ?? '') : ''}
              required={mode === 'create' && f.required}
              onChange={(v) => setValues((m) => new Map(m).set(f.name, v))}
              onError={(text) => setNotice({ intent: 'error', text })}
            />
          ) : (
            <FieldInput
              key={f.name}
              field={f}
              value={values.get(f.name) ?? ''}
              onChange={(v) => setValues((m) => new Map(m).set(f.name, v))}
              required={mode === 'create' && f.required}
              hint={mode === 'update' && f.pii ? '개인정보 — 바꿀 때만 새 값을 넣으세요 (지금 값은 가려져 있어 비워 둡니다)' : undefined}
            />
          ),
        )}
        {/* 첨부 — 수정할 때만 올리고 지운다. 등록할 때는 번호가 없어 저장한 뒤에 (docs/16. 화면.md §1-33) */}
        {spec.attachments &&
          (mode === 'update' && row ? (
            <>
              <Divider />
              <AttachmentPanel base={`/api/${spec.id}`} number={String(cell(row, 'number') ?? '')} canEdit onError={onError} />
            </>
          ) : (
            <p className="flex items-center gap-1 text-micro text-graphite">
              <Info16Regular aria-hidden="true" className="size-3.5 shrink-0" />
              첨부 파일은 저장한 뒤 이어서 열리는 수정 화면에서 올릴 수 있습니다.
            </p>
          ))}
        <div className="mt-2 flex flex-wrap justify-end gap-2">
          <Button type="submit" variant="primary" disabled={busy} loading={busy}>
            저장
          </Button>
          <Button onClick={onClose}>취소</Button>
        </div>
      </form>
    </Modal>
  );
}

/** 다운로드 — 사유를 반드시 받는다. 사유 · 항목별 건수가 기록에 남는다 (docs/07. 개인정보 처리.md §3 · §7) */
export function DownloadDialog({
  onClose,
  onDownload,
  onError,
  text,
}: {
  onClose: () => void;
  /** 받은 양은 [onProgress] 로 알린다 — 팝업이 진행 막대로 보인다 */
  onDownload: (reason: string, onProgress: (p: Progress) => void) => Promise<void>;
  onError: (e: unknown) => void;
  /** 팝업 안내 — 없으면 목록 다운로드 문구 */
  text?: string;
}) {
  const [reason, setReason] = useState('');
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [busy, setBusy] = useState(false);
  const [progress, setProgress] = useState<Progress | null>(null);
  // 다 받아도 팝업을 닫지 않는다 — 끝났다는 것을 보고 직접 닫는다 (사용자 결정, 2026-11-30)
  const [done, setDone] = useState(false);

  const submit = async () => {
    if (!reason.trim()) {
      setNotice({ intent: 'error', text: '다운로드 사유를 입력하세요.' });
      return;
    }
    setBusy(true);
    setNotice(null);
    setProgress(null);
    try {
      await onDownload(reason.trim(), setProgress);
      setDone(true);
      setNotice({ intent: 'success', text: '내려받기가 끝났습니다. 브라우저의 다운로드 목록에서 파일을 확인하세요.' });
    } catch (err) {
      if (err instanceof ApiError && err.code !== 'APPROVAL_REQUIRED' && !isRedirected(err)) setNotice({ intent: 'error', text: err.message });
      else onError(err);
    } finally {
      setBusy(false);
    }
  };

  return (
    <Modal open title="다운로드" onClose={onClose}>
      {/* form 을 쓰지 않는다 — 수정 팝업의 양식 안에서도 열리고, 양식이 겹치면 브라우저가 화면을 새로 연다 */}
      <div className="flex flex-col gap-4">
        <p className="text-body-sm text-ink">{text ?? '지금 찾은 조건으로 내려받습니다. 개인정보는 가린 값으로 들어갑니다. 사유와 항목별 건수가 기록에 남습니다.'}</p>
        <Notice value={notice} />
        <Textarea label="다운로드 사유" required rows={3} value={reason} onChange={(e) => setReason(e.currentTarget.value)} disabled={busy || done} data-autofocus="" />
        {progress && <DownloadProgress p={progress} done={done} />}
        <div className="mt-2 flex flex-wrap justify-end gap-2">
          {!done && (
            <Button variant="primary" onClick={() => void submit()} disabled={busy} loading={busy}>
              {busy ? '받는 중' : '내려받기'}
            </Button>
          )}
          <Button variant={done ? 'primary' : 'outline'} onClick={onClose} disabled={busy}>
            {done ? '닫기' : '취소'}
          </Button>
        </div>
      </div>
    </Modal>
  );
}

/** 받는 중 막대 — 크기를 모르면 받은 양만(끝을 모르는 막대) */
function DownloadProgress({ p, done }: { p: Progress; done: boolean }) {
  const mb = (n: number) => `${(n / 1024 / 1024).toFixed(1)}MB`;
  const pct = p.total ? Math.min(100, Math.round((p.received / p.total) * 100)) : null;
  return (
    <div className="flex flex-col gap-1.5">
      <ProgressBar value={done ? 100 : (pct ?? undefined)} label="받은 양" />
      <p className="text-micro text-graphite tabular-nums" aria-live="polite">
        {p.total ? `${mb(p.received)} / ${mb(p.total)} · ${done ? 100 : pct}%` : `${mb(p.received)} 받음`}
      </p>
    </div>
  );
}

/**
 * 원문 보기 비밀번호 팝업 — 비밀번호를 봉투로 보내 1회 권한(1분)을 받고, 같은 API 를 같은 본문으로 한 번 부른다 (docs/07. 개인정보 처리.md §4-2 ~ §4-8).
 * 원문은 화면 상태에만 둔다 — 브라우저 저장소에 두지 않는다 (§4-6).
 */
export function RevealDialog({ request, onClose, onNeedAccess }: { request: RevealRequest; onClose: () => void; onNeedAccess: (kind: 'PII_VIEW', reason: string) => void }) {
  const [password, setPassword] = useState('');
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [busy, setBusy] = useState(false);
  // 기다리는 동안 팝업을 닫으면 늦게 온 원문을 버린다 — 닫은 상세가 원문으로 다시 열리지 않게
  const open = useRef(true);
  useEffect(() => {
    open.current = true;
    return () => {
      open.current = false;
    };
  }, []);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!password) {
      setNotice({ intent: 'error', text: '비밀번호를 입력하세요.' });
      return;
    }
    setBusy(true);
    setNotice(null);
    try {
      const sealed = await sealFor('/api/pii/auth', { password });
      setPassword('');
      const { token } = await post<{ token: string }>('/api/pii/auth', { api: request.api, query: request.query, sealed });
      if (!open.current) return;
      const json = await post<unknown>(request.api, undefined, { raw: request.query, headers: { 'Pii-Reveal': token } });
      if (!open.current) return;
      request.apply(json);
      onClose();
    } catch (err) {
      if (!open.current) return;
      setPassword('');
      if (err instanceof ApiError && (err.code === 'PII_ACCESS_REQUIRED' || err.code === 'PII_ACCESS_EXPIRED')) onNeedAccess('PII_VIEW', err.message);
      else if (!isRedirected(err)) setNotice({ intent: 'error', text: messageOf(err) });
    } finally {
      setBusy(false);
    }
  };

  return (
    <Modal open title="개인정보 보기" onClose={onClose}>
      <form className="flex flex-col gap-4" onSubmit={(e) => void submit(e)} noValidate>
        <p className="text-body-sm text-ink">원문을 보려면 비밀번호를 다시 입력하세요. 한 번만 보이고, 다시 보려면 비밀번호를 다시 입력해야 합니다.</p>
        <Notice value={notice} />
        <PasswordField label="비밀번호" required value={password} onChange={(e) => setPassword(e.currentTarget.value)} autoComplete="current-password" data-autofocus="" />
        <div className="mt-2 flex flex-wrap justify-end gap-2">
          <Button type="submit" variant="primary" disabled={busy} loading={busy}>
            확인
          </Button>
          <Button onClick={onClose}>취소</Button>
        </div>
      </form>
    </Modal>
  );
}
