'use client';
// 공지 목록 · 보기 · 작성 페이지, 차단 관리, 차단 안내 (docs/22. 공지사항.md)
// Atlas 모양: 찾기 줄(Toolbar) · rule 선 표 · 상태 점(StatusDot) · 보기는 상세 페이지처럼 제목 · graphite 메타 · rule 선 · 팝업은 Modal
import type { Editor } from '@tiptap/react';
import NextLink from 'next/link';
import { useRouter, useSearchParams } from 'next/navigation';
import { Suspense, useCallback, useEffect, useId, useRef, useState, type ReactNode } from 'react';
import { isRedirected, messageOf, post, postForm, type PageOf, type PageSize } from './api';
import { AttachmentPanel } from './CrudScreen';
import { formatTime } from './labels';
import { PopupFocusStart } from './LoginNotices';
import { NoticeEditor, type EditorImageContext } from './NoticeEditor';
import { DocHead, FormSection, quietClass, rowLinkClass, sheetClass, StateMark, urgentClass } from './NoticeParts';
import { RichDocView } from './RichDocView';
import { useShell } from './shell';
import {
  Button,
  Card,
  Checkbox,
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
  Select,
  StatusDot,
  Switch,
  Table,
  TableWrap,
  Td,
  TextField,
  Th,
  Toolbar,
  type NoticeValue,
} from './ui';

type Scope = 'bo' | 'service';
type Base = {
  number: string;
  kind: string;
  status: string;
  title: string;
  popup: string;
  channels: string;
  updatedAt: string;
  updatedBy: string;
  listed: string;
  popupStart: string | null;
  popupEnd: string | null;
};
type Row = Base & { popupState: 'OFF' | 'WAITING' | 'ACTIVE' | 'ENDED' };
type Detail = Base & { content: string; createdAt: string; createdBy: string };

const nameOf = (s: Scope) => (s === 'bo' ? 'BO 공지사항' : '서비스 공지사항');
const CHANNELS = [
  { value: 'ALL', label: '전체' },
  { value: 'ANDROID', label: 'Android' },
  { value: 'IOS', label: 'iOS' },
  { value: 'WEB', label: 'Web' },
];
const CHILD_CHANNELS = ['ANDROID', 'IOS', 'WEB'];
const ALL_CHECKED = ['ALL', ...CHILD_CHANNELS];

/** 전체를 클릭하시면 하위를 모두 켜고 끈다. 하위를 하나 끄면 전체도 꺼지고, 모두 켜면 전체도 켜진다 */
function nextChannels(prev: string[], next: string[]): string[] {
  const had = prev.includes('ALL');
  const has = next.includes('ALL');
  if (has && !had) return ALL_CHECKED;
  if (!has && had) return [];
  const kids = next.filter((x) => x !== 'ALL');
  return kids.length === CHILD_CHANNELS.length ? ALL_CHECKED : kids;
}

/** 전체면 서버에는 ALL 하나로 보낸다 */
const channelValue = (v: string[]) => (v.includes('ALL') ? 'ALL' : CHILD_CHANNELS.filter((c) => v.includes(c)).join(','));
const channelChecks = (v: string) => (v.split(',').includes('ALL') ? ALL_CHECKED : v.split(','));

const EMPTY_DOC = '{"type":"doc","content":[{"type":"paragraph"}]}';

const api = (s: Scope) => `/api/${s}-notice`;
const href = (s: Scope) => `/${s}-notice`;
const channelText = (v: string) =>
  v
    .split(',')
    .map((x) => CHANNELS.find((c) => c.value === x)?.label ?? x)
    .join(' · ');

function KindText({ kind }: { kind: string }) {
  return kind === 'URGENT' ? <span className={urgentClass}>긴급</span> : <span className={quietClass}>일반</span>;
}

/** 공지 하나의 상태는 하나로 — 임시저장 · 숨김 · 게시 */
function NoticeMark({ status, listed }: { status: string; listed: string }) {
  if (status === 'DRAFT') return <StateMark tone="alert">임시저장</StateMark>;
  if (listed === 'HIDE') return <StateMark tone="danger">숨김</StateMark>;
  return <StateMark tone="live">게시</StateMark>;
}

const POPUP_TEXT = new Map<Row['popupState'], string>([
  ['ACTIVE', '노출 중'],
  ['WAITING', '노출 예정'],
  ['ENDED', '기간 종료'],
  ['OFF', '미노출'],
]);

/** 저장값은 한국 시간 YYYY-MM-DDTHH:mm 이다 */
const periodText = (start: string | null, end: string | null) => `${start?.replace('T', ' ') ?? '제한 없음'} ~ ${end?.replace('T', ' ') ?? '제한 없음'}`;

/** 일시 입력 — 설명은 입력 칸 아래에 두어, 옆 칸과 입력 칸 높이가 맞는다 */
export function PeriodInput({ label, hint, disabled, value, onChange }: { label: string; hint: string; disabled?: boolean; value: string; onChange: (v: string) => void }) {
  return <DateTimeInput label={label} description={hint} descriptionPosition="below" disabled={disabled} value={value} onChange={(e) => onChange(e.currentTarget.value)} />;
}

/** 에디터 칸의 이름표 — 본문(contenteditable)은 label 과 짝지을 수 없어 묶음(role=group)의 이름으로 준다 */
export function EditorField({ label, required, children }: { label: string; required?: boolean; children: ReactNode }) {
  const id = useId();
  return (
    <div role="group" aria-labelledby={id} className="min-w-0">
      <p id={id} className="mb-1.5 flex items-baseline gap-1 text-caption font-medium text-ink">
        {label}
        {required && (
          <span aria-hidden="true" className="text-negative">
            *
          </span>
        )}
      </p>
      {children}
    </div>
  );
}

/** 아래 오른쪽 버튼 줄 */
export function Actions({ children }: { children: ReactNode }) {
  return <div className="flex flex-wrap items-center justify-end gap-2">{children}</div>;
}

function useWriter() {
  const role = useShell().dashboard.me.role;
  return role === 'OWNER' || role === 'PRIMARY_OWNER';
}

export function NoticeListPage({ scope }: { scope: Scope }) {
  const writer = useWriter();
  const primary = useShell().dashboard.me.role === 'PRIMARY_OWNER';
  const [data, setData] = useState<PageOf<Row> | null>(null);
  const [q, setQ] = useState('');
  const [kind, setKind] = useState('');
  const [size, setSize] = useState<PageSize>('10');
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [preview, setPreview] = useState<Detail | null>(null);
  const [opening, setOpening] = useState<string | null>(null);

  /** 목록에는 본문이 없어 클릭하실 때 읽는다 */
  const openPreview = async (number: string) => {
    setOpening(number);
    setNotice(null);
    try {
      setPreview(await post<Detail>(`${api(scope)}/detail`, { number }));
    } catch (e) {
      if (!isRedirected(e)) setNotice({ intent: 'error', text: messageOf(e) });
    } finally {
      setOpening(null);
    }
  };

  const load = useCallback(
    async (page: number, sz: PageSize, text: string, k: string) => {
      try {
        setData(await post<PageOf<Row>>(`${api(scope)}/list`, { page, size: sz, q: text || undefined, kind: k || undefined }));
      } catch (e) {
        if (!isRedirected(e)) setNotice({ intent: 'error', text: messageOf(e) });
      }
    },
    [scope],
  );

  useEffect(() => {
    void load(1, '10', '', '');
  }, [load]);

  return (
    <Page>
      <PageTitle description={scope === 'bo' ? '직원에게 알리는 공지입니다. 로그인할 때 팝업으로 보입니다.' : '서비스 이용자에게 알리는 공지를 관리합니다.'}>
        {nameOf(scope)}
      </PageTitle>
      <Notice value={notice} />
      <form
        role="search"
        aria-label={`${nameOf(scope)} 찾기`}
        onSubmit={(e) => {
          e.preventDefault();
          void load(1, size, q, kind);
        }}
      >
        <Toolbar>
          <Select
            label="종류"
            className="w-36"
            value={kind}
            onChange={(e) => setKind(e.currentTarget.value)}
            data={[
              { value: '', label: '전체' },
              { value: 'URGENT', label: '긴급' },
              { value: 'NORMAL', label: '일반' },
            ]}
          />
          <TextField label="제목" className="w-64" value={q} maxLength={100} onChange={(e) => setQ(e.currentTarget.value)} />
          <Button type="submit">찾기</Button>
          <div className="ml-auto flex flex-wrap items-center gap-2">
            {scope === 'bo' && primary && <Button href="/bo-block">BO 차단 관리</Button>}
            {writer && (
              <Button variant="primary" href={`${href(scope)}/write`}>
                공지 작성
              </Button>
            )}
          </div>
        </Toolbar>
      </form>
      {data && (
        <>
          <TableWrap>
            <Table>
              <thead>
                <tr>
                  <Th>종류</Th>
                  <Th>제목</Th>
                  {writer && <Th>상태</Th>}
                  {writer && <Th>팝업</Th>}
                  <Th>채널</Th>
                  <Th>수정 시각</Th>
                  <Th>
                    <span className="sr-only">미리보기</span>
                  </Th>
                </tr>
              </thead>
              <tbody>
                {data.items.map((r) => (
                  <tr key={r.number}>
                    <Td>
                      <KindText kind={r.kind} />
                    </Td>
                    <Td wrap className="min-w-48 [overflow-wrap:anywhere]">
                      <NextLink className={rowLinkClass} href={`${href(scope)}/view?number=${encodeURIComponent(r.number)}`}>
                        {r.title}
                      </NextLink>
                    </Td>
                    {writer && (
                      <Td>
                        <NoticeMark status={r.status} listed={r.listed} />
                      </Td>
                    )}
                    {writer && (
                      <Td title={r.popup === 'SHOW' ? periodText(r.popupStart, r.popupEnd) : undefined}>
                        <span className={quietClass}>{POPUP_TEXT.get(r.popupState)}</span>
                      </Td>
                    )}
                    <Td className={quietClass}>{channelText(r.channels)}</Td>
                    <Td className={quietClass}>{formatTime(r.updatedAt)}</Td>
                    <Td className="text-right">
                      <Button size="sm" variant="quiet" aria-label={`${r.title} 미리보기`} disabled={opening !== null} onClick={() => void openPreview(r.number)}>
                        미리보기
                      </Button>
                    </Td>
                  </tr>
                ))}
              </tbody>
            </Table>
            {data.items.length === 0 && <EmptyState inline title="공지가 없습니다" description="조건을 바꿔 찾거나 새 공지를 작성하세요." />}
          </TableWrap>
          <Pager
            label={`${nameOf(scope)} 목록`}
            page={Number(data.page)}
            size={size}
            total={Number(data.total)}
            onChange={(p, sz) => {
              setSize(sz);
              void load(p, sz, q, kind);
            }}
          />
        </>
      )}
      {preview && (
        <NoticePreview
          kind={preview.kind}
          title={preview.title}
          content={preview.content}
          imagePath={`${api(scope)}/attachment/image`}
          number={preview.number}
          onClose={() => setPreview(null)}
        />
      )}
    </Page>
  );
}

/** 미리보기 안내 — 저장 · 기록하지 않는다는 것을 먼저 알린다 */
const PREVIEW_NOTICE: NoticeValue = { intent: 'info', text: '미리보기입니다. 저장되지 않습니다.' };

/** 팝업 본문 — 길면 이 안에서만 밀린다. 키보드로도 밀 수 있게 초점을 받는다 */
function PopupBody({ children }: { children: ReactNode }) {
  return (
    // eslint-disable-next-line jsx-a11y/no-noninteractive-tabindex -- 넘치는 본문을 키보드로 밀려면 초점을 받아야 한다 (WCAG 2.1.1)
    <div role="region" tabIndex={0} aria-label="공지 내용" className="max-h-[55vh] overflow-y-auto overscroll-contain">
      {children}
    </div>
  );
}

/**
 * 미리보기 — 사용자에게 보일 팝업과 같은 모양(일반: '오늘 하루 보지 않기' + 닫기, 긴급: 닫기만).
 * 저장 · 기록하지 않으므로 실제 긴급 팝업과 달리 X · Esc 로도 언제든 닫을 수 있다. '오늘 하루 보지 않기' 는 모양만 보인다
 */
function NoticePreview({
  kind,
  title,
  content,
  imagePath,
  number,
  onClose,
}: {
  kind: string;
  title: string;
  content: string;
  imagePath: string;
  number: string;
  onClose: () => void;
}) {
  const urgent = kind === 'URGENT';
  const [hideToday, setHideToday] = useState(false);
  return (
    <Modal
      open
      size="lg"
      title={`${urgent ? '[긴급] ' : '[공지] '}${title || '(제목 없음)'}`}
      onClose={onClose}
      actions={
        <>
          {!urgent && <Checkbox className="mr-auto self-center" label="오늘 하루 보지 않기" checked={hideToday} onCheckedChange={setHideToday} />}
          <Button variant="primary" onClick={onClose}>
            닫기
          </Button>
        </>
      }
    >
      <PopupFocusStart />
      <div className="flex flex-col gap-3">
        <Notice value={PREVIEW_NOTICE} />
        <PopupBody>
          <RichDocView json={content} imagePath={imagePath} number={number} />
        </PopupBody>
      </div>
    </Modal>
  );
}

function ViewInner({ scope }: { scope: Scope }) {
  const writer = useWriter();
  const router = useRouter();
  const number = useSearchParams().get('number') ?? '';
  const [row, setRow] = useState<Detail | null>(null);
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [removing, setRemoving] = useState(false);
  const [previewing, setPreviewing] = useState(false);
  const [busy, setBusy] = useState(false);
  const fail = useCallback((e: unknown) => {
    if (!isRedirected(e)) setNotice({ intent: 'error', text: messageOf(e) });
  }, []);

  useEffect(() => {
    void post<Detail>(`${api(scope)}/detail`, { number }).then(setRow, fail);
  }, [scope, number, fail]);

  const remove = async () => {
    setBusy(true);
    try {
      await post(`${api(scope)}/delete`, { number });
      router.push(href(scope));
    } catch (e) {
      fail(e);
      setBusy(false);
      setRemoving(false);
    }
  };

  return (
    <Page>
      <PageTitle>{nameOf(scope)}</PageTitle>
      <Notice value={notice} />
      {row && (
        <article aria-label={row.title} className={sheetClass}>
          <DocHead
            mark={<NoticeMark status={row.status} listed={row.listed} />}
            number={row.number}
            title={row.title}
            facts={[
              { label: '종류', value: <KindText kind={row.kind} /> },
              { label: '채널', value: channelText(row.channels) },
              ...(writer
                ? [
                    { label: '팝업', value: row.popup === 'SHOW' ? '노출' : '미노출' },
                    { label: '팝업 기간', value: row.popup === 'SHOW' ? periodText(row.popupStart, row.popupEnd) : '—' },
                  ]
                : []),
              ...(row.createdBy ? [{ label: '작성자', value: row.createdBy }] : []),
              { label: '수정 시각', value: row.updatedBy ? `${formatTime(row.updatedAt)} · ${row.updatedBy}` : formatTime(row.updatedAt) },
            ]}
          />
          <RichDocView json={row.content} imagePath={`${api(scope)}/attachment/image`} number={row.number} />
          <Divider />
          <AttachmentPanel base={api(scope)} number={row.number} canEdit={false} onError={fail} />
        </article>
      )}
      <Actions>
        <Button href={href(scope)}>목록</Button>
        {row && <Button onClick={() => setPreviewing(true)}>미리보기</Button>}
        {writer && row && (
          <>
            <Button href={`${href(scope)}/write?number=${encodeURIComponent(row.number)}`}>수정</Button>
            <Button variant="dangerOutline" onClick={() => setRemoving(true)}>
              삭제
            </Button>
          </>
        )}
      </Actions>
      {previewing && row && (
        <NoticePreview
          kind={row.kind}
          title={row.title}
          content={row.content}
          imagePath={`${api(scope)}/attachment/image`}
          number={row.number}
          onClose={() => setPreviewing(false)}
        />
      )}
      {removing && (
        <ConfirmDialog open danger title="공지 삭제" confirmText="삭제" busy={busy} onConfirm={() => void remove()} onCancel={() => setRemoving(false)}>
          이 공지와 첨부 파일을 삭제합니까? 되돌릴 수 없습니다.
        </ConfirmDialog>
      )}
    </Page>
  );
}

export function NoticeViewPage({ scope }: { scope: Scope }) {
  return (
    <Suspense>
      <ViewInner scope={scope} />
    </Suspense>
  );
}

function WriteInner({ scope }: { scope: Scope }) {
  const router = useRouter();
  const param = useSearchParams().get('number') ?? '';
  const [number, setNumber] = useState(param);
  const [kind, setKind] = useState('NORMAL');
  const [title, setTitle] = useState('');
  const [popup, setPopup] = useState('SHOW');
  const [listed, setListed] = useState('SHOW');
  const [popupStart, setPopupStart] = useState('');
  const [popupEnd, setPopupEnd] = useState('');
  const [channels, setChannels] = useState<string[]>(ALL_CHECKED);
  const [initial, setInitial] = useState<string | null>(param ? null : EMPTY_DOC);
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [busy, setBusy] = useState(false);
  const [preview, setPreview] = useState<string | null>(null);
  const editor = useRef<Editor | null>(null);
  const image = useRef<EditorImageContext>({ path: `${api(scope)}/attachment/image`, number: param });
  // 이 화면에서 새로 만든 공지 번호 — 주소에 붙인 뒤 다시 받지 않는다. 다시 받으면 그사이 고친 제목 · 기간이 되돌아간다
  const created = useRef('');
  const onReady = useCallback((e: Editor) => {
    editor.current = e;
  }, []);
  const fail = useCallback((e: unknown) => {
    if (!isRedirected(e)) setNotice({ intent: 'error', text: messageOf(e) });
  }, []);

  useEffect(() => {
    if (!param || param === created.current) return;
    void post<Detail>(`${api(scope)}/detail`, { number: param }).then((d) => {
      setKind(d.kind);
      setTitle(d.title);
      setPopup(d.popup);
      setListed(d.listed);
      setPopupStart(d.popupStart ?? '');
      setPopupEnd(d.popupEnd ?? '');
      setChannels(channelChecks(d.channels));
      setInitial(d.content);
    }, fail);
  }, [scope, param, fail]);

  const save = async (status: 'DRAFT' | 'PUBLISHED'): Promise<Detail | null> => {
    // 고칠 공지를 받기 전에 저장하면 빈 내용이 덮어쓴다
    if (!editor.current) {
      setNotice({ intent: 'error', text: '공지 내용을 받지 못했습니다. 화면을 새로 여세요.' });
      return null;
    }
    if (!title.trim()) {
      setNotice({ intent: 'error', text: '제목을 입력하세요.' });
      return null;
    }
    if (channels.length === 0) {
      setNotice({ intent: 'error', text: '채널을 하나 이상 고르세요.' });
      return null;
    }
    const saved = await post<Detail>(`${api(scope)}/save`, {
      number: number || undefined,
      kind,
      status,
      title,
      popup,
      listed,
      popupStart: popupStart || undefined,
      popupEnd: popupEnd || undefined,
      channels: channelValue(channels),
      content: JSON.stringify(editor.current.getJSON()),
    });
    image.current.number = saved.number;
    if (!number) {
      setNumber(saved.number);
      created.current = saved.number;
      window.history.replaceState(null, '', `${href(scope)}/write?number=${encodeURIComponent(saved.number)}`);
    }
    return saved;
  };

  const submit = async (status: 'DRAFT' | 'PUBLISHED') => {
    setBusy(true);
    setNotice(null);
    try {
      const saved = await save(status);
      if (saved && status === 'PUBLISHED') router.push(`${href(scope)}/view?number=${encodeURIComponent(saved.number)}`);
      else if (saved) setNotice({ intent: 'success', text: '임시저장했습니다.' });
    } catch (e) {
      fail(e);
    } finally {
      setBusy(false);
    }
  };

  /** 이미지는 공지 번호에 붙는다 — 새 글이면 먼저 임시저장한다 */
  const insertImages = async (files: File[]) => {
    if (files.length === 0) return;
    setBusy(true);
    setNotice(null);
    try {
      const target = number || (await save('DRAFT'))?.number;
      if (!target) return;
      const failed: string[] = [];
      for (const file of files) {
        const form = new FormData();
        form.append('number', target);
        form.append('file', file);
        try {
          const r = await postForm<{ id: string; mime: string }>(`${api(scope)}/attachment/upload`, form);
          if (r.mime === 'image/jpeg' || r.mime === 'image/png') {
            editor.current
              ?.chain()
              .focus()
              .insertContent({ type: 'image', attrs: { id: r.id } })
              .run();
          }
        } catch (e) {
          if (isRedirected(e)) return;
          failed.push(`${file.name}: ${messageOf(e)}`);
        }
      }
      if (failed.length > 0) setNotice({ intent: 'error', text: failed.join(' / ') });
    } catch (e) {
      fail(e);
    } finally {
      setBusy(false);
    }
  };

  const popupOff = listed === 'HIDE' || popup === 'HIDE';

  return (
    <Page>
      <PageTitle>{`${nameOf(scope)} ${param ? '수정' : '작성'}`}</PageTitle>
      <Notice value={notice} />
      <FormSection title="노출 설정">
        <div className="grid items-start gap-4 sm:grid-cols-2">
          <Select
            label="종류"
            required
            value={kind}
            onChange={(e) => setKind(e.currentTarget.value)}
            data={[
              { value: 'NORMAL', label: '일반공지 — 오늘 하루 보지 않기 가능' },
              { value: 'URGENT', label: '긴급공지 — 닫기만 가능' },
            ]}
          />
          <Select
            label="목록 노출"
            required
            value={listed}
            onChange={(e) => setListed(e.currentTarget.value)}
            data={[
              { value: 'SHOW', label: '노출' },
              { value: 'HIDE', label: '미노출 — 목록 · 상세 · 팝업을 모두 숨깁니다' },
            ]}
          />
        </div>
        <div className="grid items-start gap-4 sm:grid-cols-3">
          <Select
            label="팝업 노출"
            required
            disabled={listed === 'HIDE'}
            value={popup}
            onChange={(e) => setPopup(e.currentTarget.value)}
            data={[
              { value: 'SHOW', label: '노출' },
              { value: 'HIDE', label: '미노출' },
            ]}
          />
          <PeriodInput label="팝업 시작 일시" hint="비우면 게시 즉시 노출합니다. 한국 시간입니다." disabled={popupOff} value={popupStart} onChange={setPopupStart} />
          <PeriodInput label="팝업 종료 일시" hint="비우면 종료 없이 노출합니다. 한국 시간입니다." disabled={popupOff} value={popupEnd} onChange={setPopupEnd} />
        </div>
        <CheckboxGroup label="노출 채널" required orientation="horizontal" options={CHANNELS} value={channels} onChange={(v) => setChannels((p) => nextChannels(p, v))} />
      </FormSection>
      <FormSection title="내용">
        <TextField label="제목" required maxLength={100} value={title} onChange={(e) => setTitle(e.currentTarget.value)} />
        {initial && <NoticeEditor initial={initial} context={image} onReady={onReady} onPickImages={(f) => void insertImages(f)} busy={busy} />}
        {number && <AttachmentPanel base={api(scope)} number={number} canEdit onError={fail} />}
      </FormSection>
      <Actions>
        <Button href={href(scope)}>취소</Button>
        <Button disabled={!initial} onClick={() => setPreview(JSON.stringify(editor.current?.getJSON() ?? JSON.parse(EMPTY_DOC)))}>
          미리보기
        </Button>
        <Button disabled={busy || !initial} onClick={() => void submit('DRAFT')}>
          임시저장
        </Button>
        <Button variant="primary" disabled={busy || !initial} onClick={() => void submit('PUBLISHED')}>
          게시
        </Button>
      </Actions>
      {preview && <NoticePreview kind={kind} title={title} content={preview} imagePath={`${api(scope)}/attachment/image`} number={number} onClose={() => setPreview(null)} />}
    </Page>
  );
}

export function NoticeWritePage({ scope }: { scope: Scope }) {
  return (
    <Suspense>
      <WriteInner scope={scope} />
    </Suspense>
  );
}

type BlockState = { scope: string; active: boolean; title: string; message: string; content: string; updatedAt: string | null; updatedBy: string | null };

/** BO 차단 관리 — primary-owner 만. 켜기 전에 확인을 한 번 더 받는다. 서비스 차단은 ServiceBlockPages 가 건별로 다룬다 */
export function BlockPage() {
  const [state, setState] = useState<BlockState | null>(null);
  const [active, setActive] = useState(false);
  const [title, setTitle] = useState('');
  const [content, setContent] = useState<string | null>(null);
  const [previewing, setPreviewing] = useState(false);
  const blockEditor = useRef<Editor | null>(null);
  const noImage = useRef<EditorImageContext>({ path: '', number: '' });
  const onBlockReady = useCallback((e: Editor) => {
    blockEditor.current = e;
  }, []);
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [confirm, setConfirm] = useState(false);
  const [busy, setBusy] = useState(false);

  const load = useCallback(async () => {
    try {
      const s = (await post<BlockState[]>('/api/block/list')).find((x) => x.scope === 'BO') ?? null;
      setState(s);
      setActive(s?.active ?? false);
      setTitle(s?.title ?? '');
      setContent((c) => c ?? (s?.content || EMPTY_DOC));
    } catch (e) {
      if (!isRedirected(e)) setNotice({ intent: 'error', text: messageOf(e) });
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  const save = async () => {
    setBusy(true);
    setConfirm(false);
    try {
      await post('/api/block/save', { scope: 'BO', active, title, content: JSON.stringify(blockEditor.current?.getJSON() ?? JSON.parse(EMPTY_DOC)) });
      setNotice({ intent: 'success', text: active ? '차단을 켰습니다. 다른 서버에는 10초 안에 반영됩니다.' : '저장했습니다. 다른 서버에는 10초 안에 반영됩니다.' });
      await load();
    } catch (e) {
      if (!isRedirected(e)) setNotice({ intent: 'error', text: messageOf(e) });
    } finally {
      setBusy(false);
    }
  };

  return (
    <Page>
      <PageTitle description="켜면 owner 이상을 뺀 모든 계정의 BO 접속이 막힙니다.">BO 차단</PageTitle>
      <Notice value={notice} />
      {state && (
        <Card className="flex flex-col gap-4">
          <div className="flex flex-wrap items-center gap-x-3 gap-y-1">
            <span className="text-caption font-medium text-ink">지금 상태</span>
            {state.active ? <StateMark tone="danger">차단 중</StateMark> : <StateMark tone="live">열림</StateMark>}
            {state.updatedAt && (
              <span className="text-caption text-graphite">
                {state.updatedBy} · {formatTime(state.updatedAt)}
              </span>
            )}
          </div>
          <Divider />
          <Switch inline label="차단 켜기" checked={active} onCheckedChange={setActive} />
          <TextField label="제목" required={active} maxLength={100} value={title} onChange={(e) => setTitle(e.currentTarget.value)} />
          <EditorField label="안내문구" required={active}>
            {content && <NoticeEditor initial={content} context={noImage} onReady={onBlockReady} />}
          </EditorField>
          <Actions>
            <Button onClick={() => setPreviewing(true)}>미리보기</Button>
            <Button variant={active && !state.active ? 'danger' : 'primary'} disabled={busy} onClick={() => (active && !state.active ? setConfirm(true) : void save())}>
              저장
            </Button>
          </Actions>
        </Card>
      )}
      {previewing && (
        <Modal
          open
          size="lg"
          title={title || '(제목 없음)'}
          onClose={() => setPreviewing(false)}
          actions={
            <Button variant="primary" onClick={() => setPreviewing(false)}>
              닫기
            </Button>
          }
        >
          <div className="flex flex-col gap-3">
            <Notice value={PREVIEW_NOTICE} />
            <RichDocView json={JSON.stringify(blockEditor.current?.getJSON() ?? JSON.parse(EMPTY_DOC))} imagePath="" number="" />
          </div>
        </Modal>
      )}
      {confirm && (
        <ConfirmDialog open danger title="차단 켜기" confirmText="차단" busy={busy} onConfirm={() => void save()} onCancel={() => setConfirm(false)}>
          owner 이상을 뺀 모든 계정의 BO 접속을 막습니까?
        </ConfirmDialog>
      )}
    </Page>
  );
}

/** BO 차단 안내 — 차단이 풀리면 다시 들어갈 수 있다 */
export function MaintenancePage() {
  const [info, setInfo] = useState<{ title: string; message: string; content?: string } | null>(null);
  const [checked, setChecked] = useState(false);
  const [logoutError, setLogoutError] = useState<string | null>(null);

  const check = useCallback(async () => {
    try {
      const r = await post<{ access?: string; title?: string; message?: string; content?: string }>('/api/health');
      if (r.access !== 'BO_BLOCKED') {
        window.location.assign('/');
        return;
      }
      setInfo({ title: r.title ?? '접속 제한', message: r.message ?? '', content: r.content });
    } catch {
      setInfo({ title: '접속 제한', message: '서버 상태를 확인하지 못했습니다. 잠시 뒤 다시 시도하세요.' });
    }
    setChecked(true);
  }, []);

  useEffect(() => {
    void check();
  }, [check]);

  const logout = async () => {
    try {
      await post('/api/auth/logout');
    } catch (e) {
      // 이미 끊긴 세션이면 로그인 화면으로 간다. 그 밖의 실패는 세션이 살아 있을 수 있어 알린다
      if (!isRedirected(e)) {
        setLogoutError(`로그아웃하지 못했습니다. ${messageOf(e)}`);
        return;
      }
    }
    window.location.assign('/login');
  };

  return (
    <main className="grid min-h-dvh place-items-center bg-paper p-6">
      <Card padded={false} className="flex w-full max-w-[35rem] flex-col gap-4 p-8">
        <StatusDot tone="warning">접속 제한</StatusDot>
        <h1 className="text-title font-medium [overflow-wrap:anywhere] text-ink">{info?.title ?? '확인 중입니다'}</h1>
        <div className="border-t border-rule pt-4">
          {info?.content ? (
            <RichDocView json={info.content} imagePath="" number="" />
          ) : (
            <p className="text-body [overflow-wrap:anywhere] whitespace-pre-wrap text-ink">{info?.message}</p>
          )}
        </div>
        <Notice value={logoutError ? { intent: 'error', text: logoutError } : null} />
        <Actions>
          <Button disabled={!checked} onClick={() => void logout()}>
            로그아웃
          </Button>
          <Button variant="primary" disabled={!checked} onClick={() => void check()}>
            다시 확인
          </Button>
        </Actions>
      </Card>
    </main>
  );
}
