'use client';
// 개인정보 유출 공지 — 목록 · 작성 · 보기(공지 | 대상자 명단) · 대상자 상세.
// 법정 항목은 개인정보 보호법 제34조① 1 ~ 6호, 게시 30일은 시행령 제39조③, 통지 72시간은 시행령 제39조① (2026-12-07 law.go.kr 원문 확인).
// 대상자 개인정보는 가려서 보이고, 원문은 비밀번호를 다시 확인해 한 번만 보인다 (docs/07. 개인정보 처리.md §4).
// 모양: UI Pattern Atlas — filter row · data-table · selectable-table + bulk-actions · status-dot · tag · tag-input · tabs · description-list ·
// file-upload · modal-dialog · confirmation-dialog, 공지문은 패턴 상세 화면처럼 종이 · rule · 번호 붙은 절 (ui/*)
import { ArrowUpload20Regular, ChevronRight16Regular, Info16Regular } from '@fluentui/react-icons';
import type { Editor } from '@tiptap/react';
import NextLink from 'next/link';
import { useRouter, useSearchParams } from 'next/navigation';
import { Suspense, useCallback, useEffect, useRef, useState, type ReactNode } from 'react';
import { ApiError, isRedirected, messageOf, post, toJson, type PageOf, type PageSize } from './api';
import { RevealDialog, type RevealRequest } from './CrudScreen';
import { BulkBar, DocHeader, FieldFrame, FilePickButton, onInkButton } from './docParts';
import { formatTime } from './labels';
import { NoticeEditor, type EditorImageContext } from './NoticeEditor';
import { RichDocView } from './RichDocView';
import {
  Button,
  Card,
  Checkbox,
  CheckboxGroup,
  ConfirmDialog,
  cx,
  DateTimeInput,
  DescriptionList,
  EmptyState,
  Modal,
  Notice,
  Page,
  PageTitle,
  Pager,
  Section,
  SectionTitle,
  Select,
  Spinner,
  StatusDot,
  Switch,
  Table,
  TableWrap,
  Tabs,
  Tag,
  TagInput,
  Td,
  Textarea,
  TextField,
  Th,
  type NoticeValue,
  type TagTone,
} from './ui';

type Kind = 'LEAK' | 'POSSIBLE' | 'CLEARED';
type State = 'DRAFT' | 'WAITING' | 'POSTING' | 'ENDED' | 'TAKEN_DOWN';
type Row = {
  number: string;
  kind: Kind;
  status: string;
  state: State;
  title: string;
  knownAt: string | null;
  deadline: string | null;
  postStart: string | null;
  postEnd: string | null;
  postDays?: number | string;
  subjects: number | string;
  notified: number | string;
  updatedAt: string;
  updatedBy: string;
};
type DocKey = 'occurred' | 'selfHelp' | 'response' | 'contact' | 'rights' | 'extra';
type Detail = Row &
  Record<DocKey, string> & {
    items: string[];
    takeDownFrom: string | null;
    publishedAt: string | null;
    publishedBy: string | null;
    takenDownAt: string | null;
    takenDownBy: string | null;
    createdAt: string;
    createdBy: string;
    failed: number | string;
    lookupOn?: boolean;
    lookupLabel?: string | null;
    lookupUrl?: string | null;
  };
/** 게시한 뒤 고치기 전의 내용 한 벌 */
type History = PreviewValue & { id: string; knownAt: string | null; updatedAt: string; updatedBy: string; replacedAt: string; replacedBy: string };
type Subject = {
  id: string;
  memberNo: string;
  name: string | null;
  phone: string | null;
  email: string | null;
  items: string[];
  notifyMethod: string | null;
  notifyResult: string | null;
  notifiedAt: string | null;
};
type SubjectDetail = Subject & {
  breachNumber: string;
  breachTitle: string;
  breachKind: Kind;
  breachState: State;
  breachItems: string[];
  deadline: string | null;
  notifyMemo: string | null;
  notifiedBy: string | null;
  createdAt: string;
  createdBy: string;
  updatedAt: string;
  updatedBy: string;
};
type ImportResult = { added: number | string; duplicated: number | string };

const API = '/api/pii-breach';
const HREF = '/pii-breach';
const EMPTY_DOC = '{"type":"doc","content":[{"type":"paragraph"}]}';
const CHUNK = 500;

const KIND_LABEL: Record<Kind, string> = { LEAK: '유출', POSSIBLE: '유출 가능성', CLEARED: '유출 아님 확인' };
const METHOD_LABEL: Record<string, string> = { SMS: '문자', EMAIL: '이메일', POST: '우편', PHONE: '전화', POSTING: '홈페이지 게시로 갈음' };
const RESULT_LABEL: Record<string, string> = { DONE: '통지 완료', FAILED: '통지 실패' };

/** 법정 항목 칸 — 법 제34조① 각 호. [need] 는 게시할 때 반드시 채울 종류 */
const SECTIONS: { key: DocKey; label: string; law: string; hint: string; need: Kind[] }[] = [
  {
    key: 'occurred',
    label: '유출된 시점과 그 경위',
    law: '법 제34조① 2호',
    hint: '언제 · 어떻게 유출되었는지 확인된 만큼 적습니다. 더 확인되면 고쳐서 바로 알립니다.',
    need: ['LEAK', 'POSSIBLE'],
  },
  {
    key: 'selfHelp',
    label: '피해를 최소화하기 위해 할 수 있는 방법',
    law: '법 제34조① 3호',
    hint: '비밀번호 변경, 의심 문자 주의 등 정보주체가 할 수 있는 일입니다.',
    need: ['LEAK', 'POSSIBLE'],
  },
  { key: 'response', label: '대응조치 및 피해 구제절차', law: '법 제34조① 4호', hint: '회사가 한 조치와 피해를 구제받는 절차입니다.', need: ['LEAK', 'POSSIBLE'] },
  { key: 'contact', label: '피해 신고 · 상담 담당부서 및 연락처', law: '법 제34조① 5호', hint: '부서 이름, 전화번호, 이메일, 운영 시간을 적습니다.', need: ['LEAK', 'POSSIBLE'] },
  { key: 'rights', label: '손해배상 · 분쟁조정 등 법적 권리와 행사 방법', law: '법 제34조① 6호', hint: '손해배상 청구, 법정손해배상, 분쟁조정 신청 방법입니다.', need: ['LEAK'] },
  { key: 'extra', label: '그 밖의 안내', law: '', hint: '유출 아님 확인 공지는 이 칸이 본문입니다.', need: ['CLEARED'] },
];

const minute = (v: string | null | undefined) => v?.replace('T', ' ') ?? '';
const periodText = (r: { postStart: string | null; postEnd: string | null }) => `${minute(r.postStart) || '게시할 때'} ~ ${minute(r.postEnd) || '내릴 때까지'}`;
/** 게시 종료 미리보기 — 서버가 같은 셈(시작 + 일수)으로 정한다 */
const endPreview = (start: string, days: string) => {
  const n = Number(days);
  if (!Number.isInteger(n) || n < 30) return '일수를 30 이상으로 입력하세요';
  if (!start) return `게시한 날부터 ${n}일 뒤`;
  const d = new Date(`${start}:00Z`);
  d.setUTCDate(d.getUTCDate() + n);
  return d.toISOString().slice(0, 16).replace('T', ' ');
};
const nowMinute = () => {
  const d = new Date(Date.now() + 9 * 3600_000);
  return d.toISOString().slice(0, 16);
};

/** 표 안 글자 링크 — ink, 올리면 밑줄 */
const rowLink = 'font-medium text-ink underline-offset-4 hover:underline focus-visible:underline';

function StateBadge({ state }: { state: State }) {
  if (state === 'POSTING') return <StatusDot tone="positive">게시 중</StatusDot>;
  if (state === 'WAITING') return <StatusDot tone="warning">게시 예정</StatusDot>;
  if (state === 'DRAFT') return <StatusDot tone="neutral">임시저장</StatusDot>;
  if (state === 'ENDED') return <StatusDot tone="neutral">게시 기간 종료</StatusDot>;
  return <StatusDot tone="neutral">내림</StatusDot>;
}

function NotifyMark({ s }: { s: { notifyResult: string | null; notifyMethod: string | null } }) {
  if (s.notifyResult === 'DONE') return <StatusDot tone="positive">{`통지 완료 · ${METHOD_LABEL[s.notifyMethod ?? ''] ?? ''}`}</StatusDot>;
  if (s.notifyResult === 'FAILED') return <StatusDot tone="negative">{`통지 실패 · ${METHOD_LABEL[s.notifyMethod ?? ''] ?? ''}`}</StatusDot>;
  return <StatusDot tone="warning">통지 기록 없음</StatusDot>;
}

/** 통지 기한 — 지났는데 통지가 남았으면 붉게 */
function DeadlineText({ r }: { r: { deadline: string | null; subjects: number | string; notified: number | string; kind: Kind } }) {
  if (!r.deadline || r.kind === 'CLEARED') return <span className="text-subtle">—</span>;
  const left = Number(r.subjects) - Number(r.notified);
  const over = r.deadline <= nowMinute() && left > 0;
  return over ? <StatusDot tone="negative">{`${minute(r.deadline)} 지남 · 남은 ${left}명`}</StatusDot> : <span className="tabular-nums">{minute(r.deadline)}</span>;
}

type PreviewValue = {
  kind: Kind;
  title: string;
  items: string[];
  postStart?: string | null;
  postEnd?: string | null;
  postDays?: number | string;
  lookupOn?: boolean;
  lookupLabel?: string | null;
  lookupUrl?: string | null;
} & Record<DocKey, string>;

/** 본인 조회 버튼 문구 — 비우면 서버도 이 문구를 쓴다 (PiiBreachStore.DEFAULT_LOOKUP_LABEL) */
const DEFAULT_LOOKUP_LABEL = '내 개인정보 유출 여부 조회하기';

/** 에디터 문서에 글자가 있는가 — 서비스 응답도 빈 칸은 빼고 보낸다 */
const hasText = (json: string) => {
  try {
    const walk = (n: unknown): boolean => {
      if (!n || typeof n !== 'object') return false;
      const o = n as { type?: string; text?: string; content?: unknown[] };
      if (o.type === 'text' && (o.text ?? '').trim() !== '') return true;
      return Array.isArray(o.content) && o.content.some(walk);
    };
    return walk(JSON.parse(json));
  } catch {
    return false;
  }
};

/** 종류마다 첫 문장 — 무엇을 알리는 공지인지 */
const LEAD: Record<Kind, string> = {
  LEAK: '개인정보 보호법 제34조에 따라 고객님의 개인정보가 유출된 사실과 대응 방법을 알려 드립니다.',
  POSSIBLE: '개인정보 보호법 제34조에 따라 고객님의 개인정보가 유출되었을 가능성과 대응 방법을 알려 드립니다.',
  CLEARED: '앞서 알려 드린 개인정보 유출 가능성을 조사한 결과를 알려 드립니다.',
};
/** 종류 꼬리표 · 머리 띠 색 — 색은 종류 이름(글자)과 함께만 쓴다 */
const KIND_TONE = new Map<Kind, TagTone>([
  ['LEAK', 'negative'],
  ['POSSIBLE', 'warning'],
  ['CLEARED', 'positive'],
]);
const KIND_BAND = new Map<Kind, string>([
  ['LEAK', 'bg-negative'],
  ['POSSIBLE', 'bg-warning'],
  ['CLEARED', 'bg-positive'],
]);

/** 공지문 틀 — 종이 · rule 테두리 · 위 가는 종류 띠 · 머리 · 번호 붙은 절 · 꼬리 */
function NoticeSheet({
  kind,
  tag,
  title,
  lead,
  meta,
  extra,
  foot,
  children,
}: {
  kind: Kind;
  tag: string;
  title: string;
  lead: string;
  meta: string;
  extra?: ReactNode;
  foot: string;
  children: ReactNode;
}) {
  return (
    <article className="mx-auto w-full max-w-[47.5rem] overflow-hidden rounded-surface border border-rule bg-paper break-keep text-ink">
      <div className={cx('h-1', KIND_BAND.get(kind))} aria-hidden="true" />
      <header className="flex flex-col gap-3 border-b border-rule px-6 pt-7 pb-6 sm:px-10">
        <span>
          <Tag tone={KIND_TONE.get(kind)}>{tag}</Tag>
        </span>
        <h2 className="text-title font-semibold">{title}</h2>
        <p className="text-body-sm text-graphite">{lead}</p>
        <p className="text-micro text-subtle tabular-nums">{meta}</p>
        {extra}
      </header>
      <ol className="flex flex-col px-6 sm:px-10">{children}</ol>
      <footer className="border-t border-rule bg-field/50 px-6 py-4 text-micro text-graphite sm:px-10">{foot}</footer>
    </article>
  );
}

/** 공지문의 절 하나 — 왼쪽 두 자리 번호, 오른쪽 제목 · 내용. 절 사이는 rule */
function NoticePart({ no, title, boxed, children }: { no: number; title: string; boxed?: boolean; children: ReactNode }) {
  return (
    <li className="grid grid-cols-[2.25rem_1fr] gap-x-3 border-t border-rule py-6 first:border-t-0">
      <span aria-hidden="true" className="pt-0.5 font-mono text-caption text-subtle tabular-nums">
        {String(no).padStart(2, '0')}
      </span>
      <div className="min-w-0">
        <h3 className="text-headword font-semibold">{title}</h3>
        <div className={cx('mt-3 text-body-sm', boxed && 'rounded-control border border-rule bg-field/60 px-4 py-3')}>{children}</div>
      </div>
    </li>
  );
}

function ItemTags({ items }: { items: string[] }) {
  return (
    <ul className="flex flex-wrap gap-1.5" aria-label="항목">
      {items.map((i) => (
        <li key={i}>
          <Tag tone="neutral">{i}</Tag>
        </li>
      ))}
    </ul>
  );
}

/**
 * 게시 근거 — 종류마다 조문이 다르다 (2026-12-16 law.go.kr 원문 확인: 법 시행 2026. 9. 11. · 시행령 시행 2026. 11. 10.).
 * 유출은 법 제34조① · 시행령 제39조③, 유출 가능성은 법 제34조② · 시행령 제39조의3④, 유출 아님 확인은 시행령 제39조의3③ · ④
 */
const FOOT: Record<Kind, string> = {
  LEAK: '이 안내는 개인정보 보호법 제34조제1항과 같은 법 시행령 제39조에 따라 게시합니다.',
  POSSIBLE: '이 안내는 개인정보 보호법 제34조제2항과 같은 법 시행령 제39조의3에 따라 게시합니다.',
  CLEARED: '이 안내는 개인정보 보호법 시행령 제39조의3에 따라 게시합니다.',
};

/** 공지문 — 정보주체가 읽는 모양. 미리보기 팝업과 보기 화면이 같이 쓴다. 빈 칸은 서비스 응답처럼 뺀다 */
function BreachNotice({ value, onLookup }: { value: PreviewValue; onLookup?: () => void }) {
  const shown = SECTIONS.filter((s) => (value.kind !== 'CLEARED' || s.key === 'extra') && hasText(value[s.key]));
  const items = value.kind !== 'CLEARED' ? value.items : [];
  const period = value.postStart ? `게시 ${minute(value.postStart)} ~ ${minute(value.postEnd) || '내릴 때까지'}` : `게시한 날부터 ${value.postDays ?? 30}일 동안 게시합니다`;
  let no = 0;
  return (
    <NoticeSheet
      kind={value.kind}
      tag={KIND_LABEL[value.kind]}
      title={value.title || '(제목 없음)'}
      lead={LEAD[value.kind]}
      meta={period}
      foot={FOOT[value.kind]}
      extra={
        value.lookupOn && (
          <div className="mt-2 flex flex-col items-start gap-1.5">
            <Button variant="primary" rightIcon={<ChevronRight16Regular aria-hidden="true" />} onClick={onLookup}>
              {value.lookupLabel || DEFAULT_LOOKUP_LABEL}
            </Button>
            <span className="text-micro text-graphite">{`서비스에서는 ${value.lookupUrl || '(주소 없음)'} 로 이동합니다`}</span>
          </div>
        )
      }
    >
      {items.length > 0 && (
        <NoticePart no={++no} title="유출된 개인정보 항목">
          <ItemTags items={items} />
        </NoticePart>
      )}
      {shown.map((s) => (
        <NoticePart key={s.key} no={++no} title={s.key === 'selfHelp' ? `지금 하실 일 — ${s.label}` : s.label} boxed={s.key === 'selfHelp' || s.key === 'contact'}>
          <RichDocView json={value[s.key]} imagePath="" number="" />
        </NoticePart>
      ))}
      {no === 0 && <li className="py-8 text-center text-caption text-graphite">입력한 내용이 없습니다.</li>}
      {value.kind === 'POSSIBLE' && <li className="border-t border-rule py-5 text-body-sm font-medium">유출 여부가 확정되면 다시 알려 드립니다.</li>}
    </NoticeSheet>
  );
}

/**
 * 미리보기 — 서비스에 게시되었을 때와 같은 순서 · 같은 칸으로 보여 줍니다. 저장하지 않고 X · Esc 로 닫습니다 (docs/22. 공지사항.md §3-4 와 같게).
 * [past] 를 주면 변경 이력의 바꾸기 전 내용이다 — 제목 · 안내가 지난 내용임을 밝힌다
 */
function BreachPreview({ value, onClose, past }: { value: PreviewValue; onClose: () => void; past?: { at: string; by: string } }) {
  const [lookup, setLookup] = useState(false);
  const name = past ? '바꾸기 전 내용' : '미리보기';
  return (
    <Modal
      open
      size="xl"
      title={lookup ? `${name} — 본인 조회 화면` : name}
      onClose={onClose}
      actions={
        <>
          {lookup && <Button onClick={() => setLookup(false)}>공지로 돌아가기</Button>}
          <Button variant="primary" onClick={onClose}>
            닫기
          </Button>
        </>
      }
    >
      <div className="flex flex-col gap-4">
        <Notice
          value={{
            intent: 'info',
            text: past
              ? `${formatTime(past.at)} 에 ${past.by} 이(가) 바꾸기 전의 공지입니다. 지금 서비스에는 이 내용이 보이지 않습니다.`
              : '저장되지 않습니다. 서비스에 게시되면 이 모양 · 이 순서로 보입니다.',
          }}
        />
        {lookup ? <LookupPreview value={value} /> : <BreachNotice value={value} onLookup={() => setLookup(true)} />}
      </div>
    </Modal>
  );
}

/**
 * 본인 조회 화면 모양 — 서비스 앱이 서비스 API(/api/service/pii-breach/lookup) 응답으로 그릴 화면을 가상의 결과로 보여 준다.
 * 실제 결과는 로그인한 이용자의 회원번호로 서비스 서버가 조회한다 (ServicePiiBreachController)
 */
function LookupPreview({ value }: { value: PreviewValue }) {
  const items = value.kind !== 'CLEARED' ? value.items : [];
  return (
    <NoticeSheet
      kind={value.kind}
      tag="본인 조회"
      title="내 개인정보 유출 여부"
      lead="로그인한 회원님의 회원번호로 조회한 결과입니다."
      meta="아래 결과는 미리보기용 가상의 결과입니다."
      foot="조회 기록은 감사 로그에 남고, 회원번호는 가려서 남깁니다."
    >
      <NoticePart no={1} title={`${value.title || '(제목 없음)'} — 회원님의 정보가 포함되었습니다`}>
        {items.length > 0 ? <ItemTags items={items} /> : <span className="text-caption text-graphite">항목 없음</span>}
      </NoticePart>
      <NoticePart no={2} title="통지">
        <p className="text-caption text-graphite">통지한 방법과 일시가 여기에 보입니다. 통지 기록이 없으면 &quot;통지 준비 중&quot; 으로 보입니다.</p>
      </NoticePart>
    </NoticeSheet>
  );
}

const previewOf = (d: Detail): PreviewValue => ({
  kind: d.kind,
  title: d.title,
  items: d.items,
  occurred: d.occurred,
  selfHelp: d.selfHelp,
  response: d.response,
  contact: d.contact,
  rights: d.rights,
  extra: d.extra,
  postStart: d.status === 'DRAFT' ? null : d.postStart,
  postEnd: d.postEnd,
  postDays: d.postDays,
  lookupOn: d.lookupOn,
  lookupLabel: d.lookupLabel,
  lookupUrl: d.lookupUrl,
});

/** 찾기 줄 틀 — Atlas filter row (판 · 입력 아래 맞춤) */
const filterRow = 'flex flex-wrap items-end gap-4 rounded-surface border border-rule bg-paper px-6 py-4';

export function PiiBreachListPage() {
  const [data, setData] = useState<PageOf<Row> | null>(null);
  const [q, setQ] = useState('');
  const [kind, setKind] = useState('');
  const [state, setState] = useState('');
  const [size, setSize] = useState<PageSize>('10');
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [preview, setPreview] = useState<PreviewValue | null>(null);
  const [opening, setOpening] = useState<string | null>(null);

  /** 목록에는 본문이 없어 클릭하실 때 읽습니다 */
  const openPreview = async (number: string) => {
    setOpening(number);
    setNotice(null);
    try {
      setPreview(previewOf(await post<Detail>(`${API}/detail`, { number })));
    } catch (e) {
      if (!isRedirected(e)) setNotice({ intent: 'error', text: messageOf(e) });
    } finally {
      setOpening(null);
    }
  };

  const load = useCallback(async (page: number, sz: PageSize, text: string, k: string, st: string) => {
    try {
      setData(await post<PageOf<Row>>(`${API}/list`, { page, size: sz, q: text || undefined, kind: k || undefined, state: st || undefined }));
    } catch (e) {
      if (!isRedirected(e)) setNotice({ intent: 'error', text: messageOf(e) });
    }
  }, []);

  useEffect(() => {
    void load(1, '10', '', '', '');
  }, [load]);

  return (
    <Page>
      <PageTitle
        description="개인정보 유출을 알게 되면 72시간 안에 정보주체에게 알려야 합니다. 연락처를 모르는 등 정당한 사유가 있으면 서비스 홈페이지에 30일 이상 게시해 통지를 갈음합니다."
        actions={
          <Button variant="primary" href={`${HREF}/write`}>
            공지 작성
          </Button>
        }
      >
        개인정보 유출 공지
      </PageTitle>
      <Notice value={notice} />
      <form
        className={filterRow}
        aria-label="유출 공지 찾기"
        onSubmit={(e) => {
          e.preventDefault();
          void load(1, size, q, kind, state);
        }}
      >
        <Select label="종류" className="w-40" value={kind} onChange={(e) => setKind(e.currentTarget.value)}>
          <option value="">전체</option>
          <option value="LEAK">유출</option>
          <option value="POSSIBLE">유출 가능성</option>
          <option value="CLEARED">유출 아님 확인</option>
        </Select>
        <Select label="상태" className="w-40" value={state} onChange={(e) => setState(e.currentTarget.value)}>
          <option value="">전체</option>
          <option value="DRAFT">임시저장</option>
          <option value="WAITING">게시 예정</option>
          <option value="POSTING">게시 중</option>
          <option value="ENDED">게시 기간 종료</option>
          <option value="TAKEN_DOWN">내림</option>
        </Select>
        <TextField label="제목" className="w-64" value={q} maxLength={100} onChange={(e) => setQ(e.currentTarget.value)} />
        <Button type="submit">찾기</Button>
      </form>
      {data && (
        <>
          <TableWrap>
            <Table aria-label="유출 공지 목록">
              <thead>
                <tr>
                  <Th>상태</Th>
                  <Th>종류</Th>
                  <Th>제목</Th>
                  <Th>통지 기한</Th>
                  <Th numeric>통지 / 대상자</Th>
                  <Th>게시 기간</Th>
                  <Th>수정 시각</Th>
                  <Th className="w-0">
                    <span className="sr-only">미리보기</span>
                  </Th>
                </tr>
              </thead>
              <tbody>
                {data.items.length === 0 && (
                  <tr>
                    <td colSpan={8}>
                      <EmptyState inline title="등록된 유출 공지가 없습니다" description="유출을 알게 되면 72시간 안에 알려야 합니다. 공지 작성으로 시작하세요." />
                    </td>
                  </tr>
                )}
                {data.items.map((r) => (
                  <tr key={r.number}>
                    <Td>
                      <StateBadge state={r.state} />
                    </Td>
                    <Td>
                      <Tag tone={KIND_TONE.get(r.kind)}>{KIND_LABEL[r.kind]}</Tag>
                    </Td>
                    <Td wrap className="min-w-[16rem] break-keep">
                      <NextLink className={rowLink} href={`${HREF}/view?number=${encodeURIComponent(r.number)}`}>
                        {r.title}
                      </NextLink>
                    </Td>
                    <Td>
                      <DeadlineText r={r} />
                    </Td>
                    <Td numeric className="text-graphite">
                      {r.kind === 'CLEARED' ? '—' : `${r.notified} / ${r.subjects}명`}
                    </Td>
                    <Td className="text-graphite tabular-nums">{r.state === 'DRAFT' ? '—' : periodText(r)}</Td>
                    <Td className="text-graphite tabular-nums">{formatTime(r.updatedAt)}</Td>
                    <Td className="text-right">
                      <Button
                        size="sm"
                        variant="quiet"
                        aria-label={`${r.title} 미리보기`}
                        loading={opening === r.number}
                        disabled={opening !== null}
                        onClick={() => void openPreview(r.number)}
                      >
                        미리보기
                      </Button>
                    </Td>
                  </tr>
                ))}
              </tbody>
            </Table>
          </TableWrap>
          <Pager
            label="유출 공지 목록"
            page={Number(data.page)}
            size={size}
            total={Number(data.total)}
            onChange={(p, sz) => {
              setSize(sz);
              void load(p, sz, q, kind, state);
            }}
          />
        </>
      )}
      {preview && <BreachPreview value={preview} onClose={() => setPreview(null)} />}
    </Page>
  );
}

/* ───────────────────────── 작성 ───────────────────────── */

/** 일시 입력 — 설명은 입력 칸 아래에 두어, 옆 칸과 입력 칸 높이가 맞는다 */
function WhenInput({ label, hint, disabled, value, onChange }: { label: string; hint: string; disabled?: boolean; value: string; onChange: (v: string) => void }) {
  return <DateTimeInput label={label} description={hint} disabled={disabled} value={value} onChange={(e) => onChange(e.currentTarget.value)} />;
}

function WriteInner() {
  const router = useRouter();
  const number = useSearchParams().get('number') ?? '';
  const [loaded, setLoaded] = useState<Detail | null>(null);
  const [kind, setKind] = useState<Kind>('LEAK');
  const [title, setTitle] = useState('');
  const [items, setItems] = useState<string[]>([]);
  const [knownAt, setKnownAt] = useState('');
  const [postStart, setPostStart] = useState('');
  const [postDays, setPostDays] = useState('30');
  const [lookupOn, setLookupOn] = useState(false);
  const [lookupLabel, setLookupLabel] = useState('');
  const [lookupUrl, setLookupUrl] = useState('');
  const [initial, setInitial] = useState<Record<DocKey, string> | null>(
    number ? null : { occurred: EMPTY_DOC, selfHelp: EMPTY_DOC, response: EMPTY_DOC, contact: EMPTY_DOC, rights: EMPTY_DOC, extra: EMPTY_DOC },
  );
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [preview, setPreview] = useState<PreviewValue | null>(null);
  const editors = useRef(new Map<DocKey, Editor>());
  const noImage = useRef<EditorImageContext>({ path: '', number: '' });
  const fail = useCallback((e: unknown) => {
    if (!isRedirected(e)) setNotice({ intent: 'error', text: messageOf(e) });
  }, []);
  const published = loaded !== null && loaded.status === 'PUBLISHED';
  /** 고칠 공지를 다 받았나 — 받기 전에 저장하면 빈 내용이 덮어쓴다 */
  const ready = initial !== null;
  const doc = (k: DocKey) => JSON.stringify(editors.current.get(k)?.getJSON() ?? JSON.parse(EMPTY_DOC));

  useEffect(() => {
    if (!number) return;
    void post<Detail>(`${API}/detail`, { number }).then((r) => {
      setLoaded(r);
      setKind(r.kind);
      setTitle(r.title);
      setItems(r.items);
      setKnownAt(r.knownAt ?? '');
      setPostStart(r.postStart ?? '');
      setPostDays(String(r.postDays ?? 30));
      setLookupOn(r.lookupOn === true);
      setLookupLabel(r.lookupLabel ?? '');
      setLookupUrl(r.lookupUrl ?? '');
      setInitial({ occurred: r.occurred, selfHelp: r.selfHelp, response: r.response, contact: r.contact, rights: r.rights, extra: r.extra });
    }, fail);
  }, [number, fail]);

  const save = async () => {
    if (!ready) return;
    setBusy(true);
    setNotice(null);
    try {
      const saved = await post<Detail>(`${API}/save`, {
        number: number || undefined,
        kind,
        title,
        items,
        knownAt: knownAt || undefined,
        postStart: postStart || undefined,
        postDays,
        lookupOn,
        lookupLabel: lookupLabel || undefined,
        lookupUrl: lookupUrl || undefined,
        ...Object.fromEntries(SECTIONS.map((s) => [s.key, doc(s.key)])),
      });
      router.push(`${HREF}/view?number=${encodeURIComponent(saved.number)}`);
    } catch (e) {
      fail(e);
      setBusy(false);
    }
  };

  const shown = SECTIONS.filter((s) => kind !== 'CLEARED' || s.key === 'extra');

  return (
    <Page className="max-w-page">
      <PageTitle description={published ? '게시 중인 공지입니다. 고친 내용은 저장하는 즉시 서비스에 보입니다.' : '임시저장한 뒤 보기 화면에서 게시합니다.'}>
        {`개인정보 유출 공지 ${number ? '수정' : '작성'}`}
      </PageTitle>
      <Notice value={notice} />
      <Section id="breach-basic" title="기본">
        <div className="grid items-start gap-4 sm:grid-cols-2">
          <Select label="종류" value={kind} disabled={published} onChange={(e) => setKind(e.currentTarget.value as Kind)}>
            <option value="LEAK">유출 (법 제34조①)</option>
            <option value="POSSIBLE">유출 가능성 (법 제34조②)</option>
            <option value="CLEARED">유출 아님 확인 (시행령 제39조의3③)</option>
          </Select>
          {kind !== 'CLEARED' && <WhenInput label="유출을 안 일시" hint="이 시각부터 72시간 안에 통지해야 합니다. 한국 시간입니다." value={knownAt} onChange={setKnownAt} />}
        </div>
        <TextField label="제목" required maxLength={100} value={title} onChange={(e) => setTitle(e.currentTarget.value)} />
        {kind !== 'CLEARED' && (
          <TagInput
            label="유출된 개인정보 항목 (법 제34조① 1호)"
            description={published ? '게시한 뒤에는 항목을 더할 수만 있습니다. 입력하고 Enter 를 치세요.' : '예: 이름, 휴대폰 번호, 이메일. 입력하고 Enter 를 치세요.'}
            value={items}
            onChange={(v) => setItems(v.map((x) => x.replace(/,/g, ' ').trim()).filter((x) => x !== ''))}
            max={30}
          />
        )}
        {kind === 'POSSIBLE' && (
          <Notice value={{ intent: 'info', text: '유출 가능성 공지에는 "유출 여부가 확정되면 다시 알려 드립니다." 문장이 자동으로 붙습니다 (시행령 제39조의2② 4호).' }} />
        )}
      </Section>
      <Section id="breach-content" title={kind === 'CLEARED' ? '내용' : '알릴 사항'}>
        <ol className="flex flex-col gap-6">
          {initial &&
            // 종류에 없는 칸도 지우지 않고 숨긴다 — 종류를 바꿨다 되돌려도 쓴 글이 남는다
            SECTIONS.map((s) => (
              <li key={s.key} className={shown.includes(s) ? 'grid grid-cols-[2rem_1fr] gap-x-2' : 'hidden'}>
                <span aria-hidden="true" className="pt-px font-mono text-caption text-subtle tabular-nums">
                  {String(shown.indexOf(s) + 1).padStart(2, '0')}
                </span>
                <FieldFrame label={s.law ? `${s.label} (${s.law})` : s.label} description={s.hint} required={s.need.includes(kind)}>
                  <NoticeEditor
                    initial={initial[s.key]}
                    context={noImage}
                    onReady={(e) => {
                      editors.current.set(s.key, e);
                    }}
                  />
                </FieldFrame>
              </li>
            ))}
        </ol>
      </Section>
      <Section id="breach-lookup" title="본인 조회 버튼">
        <Switch
          label="공지문 안에 본인 조회 버튼을 둡니다"
          description="클릭하시면 서비스의 본인 조회 화면으로 갑니다. 그 화면은 로그인한 이용자의 회원번호로 유출 여부를 보여 줍니다."
          checked={lookupOn}
          onCheckedChange={setLookupOn}
        />
        {lookupOn && (
          <div className="grid items-start gap-4 sm:grid-cols-2">
            <TextField
              label="버튼 문구"
              placeholder={DEFAULT_LOOKUP_LABEL}
              description="비우면 기본 문구입니다. 30자까지입니다."
              maxLength={30}
              value={lookupLabel}
              onChange={(e) => setLookupLabel(e.currentTarget.value)}
            />
            <TextField
              label="조회 화면 주소"
              required
              placeholder="/my/privacy/breach"
              description="https:// 로 시작하는 주소나 / 로 시작하는 서비스 안 경로입니다."
              maxLength={500}
              value={lookupUrl}
              onChange={(e) => setLookupUrl(e.currentTarget.value)}
            />
          </div>
        )}
      </Section>
      <Section id="breach-period" title="게시 기간">
        <div className="grid items-start gap-4 sm:grid-cols-2">
          <WhenInput
            label="게시 시작 일시"
            hint={published ? '게시한 뒤에는 바꿀 수 없습니다.' : '비우거나 지난 시각이면 게시하는 순간부터입니다. 한국 시간입니다.'}
            disabled={published}
            value={postStart}
            onChange={setPostStart}
          />
          <TextField
            label="게시 일수"
            required
            type="number"
            min={30}
            max={3650}
            inputClassName="tabular-nums"
            rightSection={<span className="pr-3 text-caption text-graphite">일</span>}
            description={`30일 이상입니다 (시행령 제39조③). 게시 종료: ${endPreview(postStart, postDays)}`}
            value={postDays}
            onChange={(e) => setPostDays(e.currentTarget.value)}
          />
        </div>
      </Section>
      <div className="flex flex-wrap justify-end gap-2">
        <Button href={number ? `${HREF}/view?number=${encodeURIComponent(number)}` : HREF}>취소</Button>
        <Button
          disabled={!ready}
          onClick={() =>
            setPreview({
              kind,
              title,
              items,
              occurred: doc('occurred'),
              selfHelp: doc('selfHelp'),
              response: doc('response'),
              contact: doc('contact'),
              rights: doc('rights'),
              extra: doc('extra'),
              postDays,
              lookupOn,
              lookupLabel,
              lookupUrl,
            })
          }
        >
          미리보기
        </Button>
        <Button variant="primary" disabled={busy || !ready} loading={busy} onClick={() => void save()}>
          {published ? '저장' : '임시저장'}
        </Button>
      </div>
      {preview && <BreachPreview value={preview} onClose={() => setPreview(null)} />}
    </Page>
  );
}

export function PiiBreachWritePage() {
  return (
    <Suspense>
      <WriteInner />
    </Suspense>
  );
}

/* ───────────────────────── 보기 ───────────────────────── */

function ViewInner() {
  const router = useRouter();
  const params = useSearchParams();
  const number = params.get('number') ?? '';
  const [tab, setTab] = useState<'content' | 'subjects' | 'history'>(params.get('tab') === 'subjects' ? 'subjects' : 'content');
  const [history, setHistory] = useState<History[]>([]);
  const [past, setPast] = useState<History | null>(null);
  const [row, setRow] = useState<Detail | null>(null);
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [confirm, setConfirm] = useState<'publish' | 'takeDown' | 'delete' | null>(null);
  const [previewing, setPreviewing] = useState(false);
  const [lookupOpen, setLookupOpen] = useState(false);
  const [busy, setBusy] = useState(false);
  const fail = useCallback((e: unknown) => {
    if (!isRedirected(e)) setNotice({ intent: 'error', text: messageOf(e) });
  }, []);
  const reload = useCallback(() => post<Detail>(`${API}/detail`, { number }).then(setRow, fail), [number, fail]);

  useEffect(() => {
    void reload();
  }, [reload]);

  useEffect(() => {
    post<History[]>(`${API}/history`, { number }).then(setHistory, fail);
  }, [number, fail]);

  const historyPanel = (
    <TableWrap>
      <Table aria-label="변경 이력">
        <thead>
          <tr>
            <Th>바꾼 시각</Th>
            <Th>바꾼 사람</Th>
            <Th>바꾸기 전 제목</Th>
            <Th>바꾸기 전 유출을 안 일시</Th>
            <Th>바꾸기 전 내용을 저장한 때</Th>
            <Th className="w-0">
              <span className="sr-only">바꾸기 전 내용 보기</span>
            </Th>
          </tr>
        </thead>
        <tbody>
          {history.map((h) => (
            <tr key={h.id}>
              <Td>{formatTime(h.replacedAt)}</Td>
              <Td>{h.replacedBy}</Td>
              <Td>{h.title}</Td>
              <Td>{minute(h.knownAt) || '—'}</Td>
              <Td>
                {formatTime(h.updatedAt)} · {h.updatedBy}
              </Td>
              <Td>
                <Button size="sm" onClick={() => setPast(h)}>
                  보기
                </Button>
              </Td>
            </tr>
          ))}
        </tbody>
      </Table>
    </TableWrap>
  );

  const act = async () => {
    const what = confirm;
    setBusy(true);
    try {
      if (what === 'delete') {
        await post(`${API}/delete`, { number });
        router.push(HREF);
        return;
      }
      setRow(await post<Detail>(`${API}/${what === 'publish' ? 'publish' : 'take-down'}`, { number }));
      setNotice({ intent: 'success', text: what === 'publish' ? '게시했습니다. 서비스 서버가 게시 목록을 조회하면 보입니다.' : '공지를 내렸습니다. 본인 조회에는 계속 남습니다.' });
    } catch (e) {
      fail(e);
    } finally {
      setBusy(false);
      setConfirm(null);
    }
  };

  const canTakeDown = row !== null && row.status === 'PUBLISHED' && row.takeDownFrom !== null && row.takeDownFrom <= nowMinute();

  const content = row && (
    <div className="flex flex-col gap-8">
      <Card className="p-6 sm:p-8">
        <DocHeader
          mark={
            <>
              <StateBadge state={row.state} />
              <Tag tone={KIND_TONE.get(row.kind)}>{KIND_LABEL[row.kind]}</Tag>
            </>
          }
          number={row.number}
          title={row.title}
          facts={[
            { label: '종류', value: KIND_LABEL[row.kind] },
            ...(row.kind !== 'CLEARED'
              ? [
                  { label: '유출을 안 일시', value: minute(row.knownAt) || '—' },
                  { label: '통지 기한 (72시간)', value: <DeadlineText r={row} /> },
                  { label: '통지', value: `완료 ${row.notified}명 · 실패 ${row.failed}명 · 대상자 ${row.subjects}명` },
                ]
              : []),
            { label: '게시 기간', value: row.state === 'DRAFT' ? `게시 전 · ${row.postDays ?? 30}일 게시` : `${periodText(row)} (${row.postDays ?? 30}일)` },
            ...(row.takeDownFrom && row.status === 'PUBLISHED' ? [{ label: '내릴 수 있는 때', value: `${minute(row.takeDownFrom)} 부터` }] : []),
            ...(row.publishedAt ? [{ label: '게시', value: `${row.publishedBy ?? ''} · ${formatTime(row.publishedAt)}` }] : []),
            ...(row.takenDownAt ? [{ label: '내림', value: `${row.takenDownBy ?? ''} · ${formatTime(row.takenDownAt)}` }] : []),
            { label: '작성', value: `${row.createdBy} · ${formatTime(row.createdAt)}` },
          ]}
        />
      </Card>
      <section aria-labelledby="breach-service-view" className="flex flex-col gap-3">
        <SectionTitle id="breach-service-view" as="h3">
          서비스에 보이는 공지
        </SectionTitle>
        <BreachNotice value={previewOf(row)} onLookup={() => setLookupOpen(true)} />
      </section>
    </div>
  );

  return (
    <Page>
      <PageTitle
        actions={
          <>
            <Button href={HREF}>목록</Button>
            {row && <Button onClick={() => setPreviewing(true)}>미리보기</Button>}
            {row && row.status !== 'TAKEN_DOWN' && <Button href={`${HREF}/write?number=${encodeURIComponent(row.number)}`}>수정</Button>}
            {row?.status === 'DRAFT' && (
              <>
                <Button variant="dangerOutline" onClick={() => setConfirm('delete')}>
                  삭제
                </Button>
                <Button variant="primary" onClick={() => setConfirm('publish')}>
                  게시
                </Button>
              </>
            )}
            {row?.status === 'PUBLISHED' && (
              <Button
                variant="dangerOutline"
                disabled={!canTakeDown}
                title={canTakeDown ? undefined : '게시 시작부터 30일이 지나야 내릴 수 있습니다.'}
                onClick={() => setConfirm('takeDown')}
              >
                내리기
              </Button>
            )}
          </>
        }
      >
        개인정보 유출 공지
      </PageTitle>
      <Notice value={notice} />
      {row && (
        <Tabs
          label="유출 공지 보기"
          value={tab}
          onChange={setTab}
          panelClassName="pt-6"
          items={[
            { value: 'content', label: '공지 내용', content },
            ...(row.kind !== 'CLEARED'
              ? [{ value: 'subjects' as const, label: `대상자 명단 (${row.subjects}명)`, content: <SubjectsPanel breach={row} onChanged={() => void reload()} /> }]
              : []),
            ...(history.length > 0 ? [{ value: 'history' as const, label: `변경 이력 (${history.length}건)`, content: historyPanel }] : []),
          ]}
        />
      )}
      {previewing && row && <BreachPreview value={previewOf(row)} onClose={() => setPreviewing(false)} />}
      {past && <BreachPreview value={past} past={{ at: past.replacedAt, by: past.replacedBy }} onClose={() => setPast(null)} />}
      {lookupOpen && row && (
        <Modal
          open
          size="xl"
          title="미리보기 — 본인 조회 화면"
          onClose={() => setLookupOpen(false)}
          actions={
            <Button variant="primary" onClick={() => setLookupOpen(false)}>
              닫기
            </Button>
          }
        >
          <LookupPreview value={previewOf(row)} />
        </Modal>
      )}
      {confirm && (
        <ConfirmDialog
          open
          danger={confirm !== 'publish'}
          title={confirm === 'publish' ? '유출 공지 게시' : confirm === 'takeDown' ? '유출 공지 내리기' : '임시저장 삭제'}
          confirmText={confirm === 'publish' ? '게시' : confirm === 'takeDown' ? '내리기' : '삭제'}
          busy={busy}
          onConfirm={() => void act()}
          onCancel={() => setConfirm(null)}
        >
          {confirm === 'publish' && '게시하면 서비스 게시 목록에 보이고, 게시 시작부터 30일이 지나기 전에는 내릴 수 없습니다. 게시한 공지는 삭제할 수 없습니다.'}
          {confirm === 'takeDown' && '서비스 게시 목록에서 내립니다. 기록과 대상자 명단은 남고, 본인 조회에는 계속 보입니다.'}
          {confirm === 'delete' && '임시저장한 공지와 등록한 대상자를 삭제합니다. 되돌릴 수 없습니다.'}
        </ConfirmDialog>
      )}
    </Page>
  );
}

export function PiiBreachViewPage() {
  return (
    <Suspense>
      <ViewInner />
    </Suspense>
  );
}

/* ───────────────────────── 대상자 명단 ───────────────────────── */

type SubjectQuery = { notify: string; memberNo: string; page: number; size: PageSize };

function SubjectsPanel({ breach, onChanged }: { breach: Detail; onChanged: () => void }) {
  const [query, setQuery] = useState<SubjectQuery>({ notify: '', memberNo: '', page: 1, size: '10' });
  const [notifyFilter, setNotifyFilter] = useState('');
  const [memberNo, setMemberNo] = useState('');
  const [data, setData] = useState<PageOf<Subject> | null>(null);
  const [revealed, setRevealed] = useState(false);
  // 원문을 보여 주는 중인가 — 다시 받지 못해도 원문은 화면에서 지운다
  const raw = useRef(false);
  const [reveal, setReveal] = useState<RevealRequest | null>(null);
  const [selected, setSelected] = useState<string[]>([]);
  const [adding, setAdding] = useState(false);
  const [notifying, setNotifying] = useState(false);
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [importing, setImporting] = useState<string | null>(null);
  const closed = breach.status === 'TAKEN_DOWN';
  const fail = useCallback((e: unknown) => {
    if (!isRedirected(e)) setNotice({ intent: 'error', text: messageOf(e) });
  }, []);

  const body = useCallback(
    (q: SubjectQuery) => toJson({ number: breach.number, notify: q.notify || undefined, memberNo: q.memberNo || undefined, page: String(q.page), size: q.size }),
    [breach.number],
  );
  const load = useCallback(
    async (q: SubjectQuery) => {
      setQuery(q);
      setSelected([]);
      if (raw.current) setData(null);
      raw.current = false;
      setRevealed(false);
      try {
        setData(await post<PageOf<Subject>>(`${API}/subject/list`, undefined, { raw: body(q) }));
      } catch (e) {
        fail(e);
      }
    },
    [body, fail],
  );

  useEffect(() => {
    void load({ notify: '', memberNo: '', page: 1, size: '10' });
  }, [load]);

  const refresh = () => {
    void load(query);
    onChanged();
  };

  const onFile = async (f: File) => {
    setNotice(null);
    let rows: ReturnType<typeof parseRoster>;
    try {
      rows = parseRoster(await f.text());
    } catch (err) {
      setNotice({ intent: 'error', text: err instanceof Error ? err.message : '파일을 읽지 못했습니다.' });
      return;
    }
    let added = 0;
    let duplicated = 0;
    for (let i = 0; i < rows.length; i += CHUNK) {
      setImporting(`${Math.min(i + CHUNK, rows.length)} / ${rows.length}명 보내는 중`);
      try {
        const r = await post<ImportResult>(`${API}/subject/import`, { number: breach.number, rows: rows.slice(i, i + CHUNK), firstLine: String(i + 2) });
        added += Number(r.added);
        duplicated += Number(r.duplicated);
      } catch (err) {
        setImporting(null);
        if (!isRedirected(err)) setNotice({ intent: 'error', text: `${messageOf(err)} 앞 묶음까지 ${added}명이 들어갔습니다. 이 줄부터 고쳐서 다시 올리세요.` });
        refresh();
        return;
      }
    }
    setImporting(null);
    setNotice({
      intent: 'success',
      text: `${added}명을 등록했습니다.${duplicated > 0 ? ` 이미 있는 회원번호 ${duplicated}명은 건너뛰었습니다.` : ''} 파일은 서버에 남지 않습니다.`,
    });
    refresh();
  };

  const all = data !== null && data.items.length > 0 && selected.length === data.items.length;

  return (
    <div className="flex flex-col gap-4">
      <Notice value={notice} />
      {revealed && <Notice value={{ intent: 'warning', text: '개인정보 원문을 보여 주는 중입니다. 다시 찾거나 화면을 벗어나면 가려집니다.' }} />}
      <form
        className={cx(filterRow, 'items-start')}
        aria-label="대상자 찾기"
        onSubmit={(e) => {
          e.preventDefault();
          void load({ ...query, notify: notifyFilter, memberNo: memberNo.trim(), page: 1 });
        }}
      >
        <Select label="통지" className="w-44" value={notifyFilter} onChange={(e) => setNotifyFilter(e.currentTarget.value)}>
          <option value="">전체</option>
          <option value="NONE">통지 기록 없음</option>
          <option value="DONE">통지 완료</option>
          <option value="FAILED">통지 실패</option>
        </Select>
        <TextField
          label="회원번호"
          className="w-56"
          description="전체 번호가 같아야 찾습니다."
          value={memberNo}
          maxLength={50}
          onChange={(e) => setMemberNo(e.currentTarget.value)}
        />
        <div className="flex flex-col">
          {/* 설명이 있는 칸 때문에 위로 맞춘다 — 찾기 버튼 위에 빈 이름 자리를 두어 입력칸과 같은 줄에 놓는다 (docs/16. 화면.md §1-13) */}
          <span aria-hidden="true" className="mb-1.5 block text-caption">
            {' '}
          </span>
          <Button type="submit">찾기</Button>
        </div>
      </form>
      <div className="flex flex-wrap items-center gap-2">
        <Button
          disabled={!data || data.items.length === 0 || revealed}
          onClick={() =>
            setReveal({
              api: `${API}/subject/list`,
              query: body(query),
              apply: (json) => {
                setData(json as PageOf<Subject>);
                raw.current = true;
                setRevealed(true);
              },
            })
          }
        >
          개인정보 보기
        </Button>
        {!closed && (
          <>
            <Button onClick={() => setAdding(true)}>대상자 추가</Button>
            <FilePickButton
              accept=".csv,text/csv"
              leftIcon={<ArrowUpload20Regular aria-hidden="true" />}
              disabled={importing !== null}
              onFiles={(files) => {
                const f = files.at(0);
                if (f) void onFile(f);
              }}
            >
              명단 파일 올리기
            </FilePickButton>
          </>
        )}
        {importing && <Spinner size="sm">{importing}</Spinner>}
      </div>
      {!closed && (
        <p className="flex items-start gap-1.5 text-micro text-graphite">
          <Info16Regular aria-hidden="true" className="mt-px size-3.5 shrink-0" />
          <span>
            명단 파일은 CSV(UTF-8)이고 첫 줄은 머리글입니다 — <code className="font-mono text-ink">회원번호,이름,휴대폰,이메일,유출항목</code>. 유출항목은 | 로 나누고, 비우면
            공지의 항목 전부입니다. 회원번호만 필수입니다.
          </span>
        </p>
      )}
      {/* 고른 대상자에 한꺼번에 — 고른 수가 늘 보인다 (Atlas bulk-actions) */}
      <BulkBar
        count={selected.length}
        label="고른 대상자 작업"
        idle={breach.status === 'DRAFT' ? '게시한 뒤에 통지를 기록할 수 있습니다.' : '대상자를 고르시면 통지를 한꺼번에 기록할 수 있습니다.'}
        onClear={() => setSelected([])}
      >
        <button
          type="button"
          className={onInkButton}
          disabled={breach.status === 'DRAFT'}
          title={breach.status === 'DRAFT' ? '게시한 뒤에 통지를 기록할 수 있습니다.' : undefined}
          onClick={() => setNotifying(true)}
        >
          {`통지 기록 (${selected.length}명)`}
        </button>
      </BulkBar>
      {data && (
        <>
          <TableWrap>
            <Table aria-label="대상자 명단">
              <thead>
                <tr>
                  <Th className="w-0">
                    <Checkbox
                      label={<span className="sr-only">이 쪽 전체 선택</span>}
                      aria-label="이 쪽 전체 선택"
                      checked={all}
                      indeterminate={selected.length > 0 && !all}
                      onCheckedChange={(on) => setSelected(on ? data.items.map((s) => s.id) : [])}
                    />
                  </Th>
                  <Th>회원번호</Th>
                  <Th>이름</Th>
                  <Th>휴대폰</Th>
                  <Th>이메일</Th>
                  <Th>유출 항목</Th>
                  <Th>통지</Th>
                  <Th>통지 일시</Th>
                </tr>
              </thead>
              <tbody>
                {data.items.length === 0 && (
                  <tr>
                    <td colSpan={8}>
                      <EmptyState inline title="등록된 대상자가 없습니다" description="대상자 추가 또는 명단 파일 올리기로 등록하세요." />
                    </td>
                  </tr>
                )}
                {data.items.map((s) => {
                  const on = selected.includes(s.id);
                  return (
                    <tr key={s.id} aria-selected={on} className="aria-selected:bg-marker/25">
                      <Td>
                        <Checkbox
                          label={<span className="sr-only">{`${s.memberNo} 선택`}</span>}
                          aria-label={`${s.memberNo} 선택`}
                          checked={on}
                          onCheckedChange={(c) => setSelected((v) => (c ? [...v, s.id] : v.filter((x) => x !== s.id)))}
                        />
                      </Td>
                      <Td>
                        <NextLink className={rowLink} href={`${HREF}/subject?id=${encodeURIComponent(s.id)}`}>
                          {s.memberNo}
                        </NextLink>
                      </Td>
                      <Td>{s.name ?? '—'}</Td>
                      <Td className="tabular-nums">{s.phone ?? '—'}</Td>
                      <Td wrap className="break-all">
                        {s.email ?? '—'}
                      </Td>
                      <Td wrap className="text-graphite">
                        {s.items.join(', ')}
                      </Td>
                      <Td>
                        <NotifyMark s={s} />
                      </Td>
                      <Td className="text-graphite tabular-nums">{minute(s.notifiedAt) || '—'}</Td>
                    </tr>
                  );
                })}
              </tbody>
            </Table>
          </TableWrap>
          <Pager label="대상자 명단" page={Number(data.page)} size={query.size} total={Number(data.total)} onChange={(p, sz) => void load({ ...query, page: p, size: sz })} />
        </>
      )}
      {reveal && (
        <RevealDialog
          request={reveal}
          onClose={() => setReveal(null)}
          onNeedAccess={(_, reason) => {
            setReveal(null);
            setNotice({ intent: 'error', text: reason });
          }}
        />
      )}
      {adding && (
        <AddSubjectDialog
          breach={breach}
          onClose={() => setAdding(false)}
          onSaved={() => {
            setAdding(false);
            setNotice({ intent: 'success', text: '대상자를 추가했습니다.' });
            refresh();
          }}
        />
      )}
      {notifying && (
        <NotifyDialog
          number={breach.number}
          ids={selected}
          onClose={() => setNotifying(false)}
          onSaved={() => {
            setNotifying(false);
            setNotice({ intent: 'success', text: `${selected.length}명의 통지를 기록했습니다.` });
            refresh();
          }}
        />
      )}
    </div>
  );
}

/** CSV 한 파일 → 대상자 줄. 따옴표 안의 쉼표 · 줄바꿈 · "" 를 받는다. 파일은 브라우저에서만 읽고 서버에 올리지 않는다 */
function parseRoster(text: string): { memberNo: string; name?: string; phone?: string; email?: string; items: string[] }[] {
  const cells: string[][] = [];
  let row: string[] = [];
  let cell = '';
  let quoted = false;
  const src = text.replace(/^\uFEFF/, '');
  for (let i = 0; i < src.length; i++) {
    const c = src.charAt(i);
    if (quoted) {
      if (c === '"' && src.charAt(i + 1) === '"') {
        cell += '"';
        i++;
      } else if (c === '"') quoted = false;
      else cell += c;
    } else if (c === '"') quoted = true;
    else if (c === ',') {
      row.push(cell);
      cell = '';
    } else if (c === '\n' || c === '\r') {
      if (c === '\r' && src.charAt(i + 1) === '\n') i++;
      row.push(cell);
      cells.push(row);
      row = [];
      cell = '';
    } else cell += c;
  }
  if (cell !== '' || row.length > 0) {
    row.push(cell);
    cells.push(row);
  }
  const lines = cells.filter((r) => r.some((c) => c.trim() !== ''));
  if (lines.length < 2) throw new Error('머리글 아래에 대상자가 한 줄 이상 있어야 합니다.');
  const head = lines[0].map((h) => h.trim().toLowerCase());
  const col = (...names: string[]) => head.findIndex((h) => names.includes(h));
  const at = {
    memberNo: col('회원번호', 'memberno'),
    name: col('이름', 'name'),
    phone: col('휴대폰', 'phone'),
    email: col('이메일', 'email'),
    items: col('유출항목', '유출 항목', 'items'),
  };
  if (at.memberNo < 0) throw new Error('머리글에 회원번호 칸이 없습니다.');
  // 모르는 머리글을 넘기면 그 칸이 통째로 빠진다 — 유출항목이 빠지면 모든 항목이 유출된 것으로 등록된다
  const unknown = lines[0].map((h) => h.trim()).filter((h, i) => h !== '' && !Object.values(at).includes(i));
  if (unknown.length > 0) {
    throw new Error(
      `머리글을 알 수 없습니다: ${unknown.join(', ')}. 쓸 수 있는 머리글은 회원번호, 이름, 휴대폰, 이메일, 유출항목입니다. 이름을 고치거나 그 칸을 지우고 다시 올리세요.`,
    );
  }
  const get = (r: string[], i: number) => (i >= 0 ? (r.at(i) ?? '').trim() : '');
  return lines.slice(1).map((r) => ({
    memberNo: get(r, at.memberNo),
    name: get(r, at.name) || undefined,
    phone: get(r, at.phone) || undefined,
    email: get(r, at.email) || undefined,
    items: get(r, at.items)
      .split('|')
      .map((x) => x.trim())
      .filter((x) => x !== ''),
  }));
}

function AddSubjectDialog({ breach, onClose, onSaved }: { breach: Detail; onClose: () => void; onSaved: () => void }) {
  const [memberNo, setMemberNo] = useState('');
  const [name, setName] = useState('');
  const [phone, setPhone] = useState('');
  const [email, setEmail] = useState('');
  const [items, setItems] = useState<string[]>(breach.items);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<NoticeValue>(null);

  const save = async () => {
    setBusy(true);
    setNotice(null);
    try {
      await post(`${API}/subject/add`, { number: breach.number, subject: { memberNo, name: name || undefined, phone: phone || undefined, email: email || undefined, items } });
      onSaved();
    } catch (e) {
      if (!isRedirected(e)) setNotice({ intent: 'error', text: messageOf(e) });
      setBusy(false);
    }
  };

  return (
    <Modal
      open
      title="대상자 추가"
      onClose={onClose}
      actions={
        <>
          <Button variant="primary" disabled={busy} loading={busy} onClick={() => void save()}>
            추가
          </Button>
          <Button onClick={onClose}>취소</Button>
        </>
      }
    >
      <div className="flex flex-col gap-4">
        <Notice value={notice} />
        <TextField label="회원번호" required maxLength={50} value={memberNo} onChange={(e) => setMemberNo(e.currentTarget.value)} data-autofocus="" />
        <TextField label="이름" maxLength={50} value={name} onChange={(e) => setName(e.currentTarget.value)} />
        <TextField label="휴대폰" maxLength={20} value={phone} onChange={(e) => setPhone(e.currentTarget.value)} />
        <TextField label="이메일" maxLength={100} value={email} onChange={(e) => setEmail(e.currentTarget.value)} />
        <CheckboxGroup
          label="이 사람의 유출 항목"
          description="고르지 않으면 공지의 항목 전부입니다."
          orientation="horizontal"
          options={breach.items.map((i) => ({ value: i, label: i }))}
          value={items}
          onChange={setItems}
        />
        <p className="text-micro text-graphite">입력한 개인정보는 암호화해 저장하고, 화면에는 가려서 보입니다.</p>
      </div>
    </Modal>
  );
}

function NotifyDialog({ number, ids, onClose, onSaved }: { number: string; ids: string[]; onClose: () => void; onSaved: () => void }) {
  const [method, setMethod] = useState('');
  const [result, setResult] = useState('DONE');
  const [at, setAt] = useState(nowMinute());
  const [memo, setMemo] = useState('');
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<NoticeValue>(null);

  const save = async () => {
    setBusy(true);
    setNotice(null);
    try {
      await post(`${API}/subject/notify`, { number, ids, method, result, notifiedAt: at || undefined, memo: memo || undefined });
      onSaved();
    } catch (e) {
      if (!isRedirected(e)) setNotice({ intent: 'error', text: messageOf(e) });
      setBusy(false);
    }
  };

  return (
    <Modal
      open
      title={`통지 기록 (${ids.length}명)`}
      description="실제로 보내지 않습니다. 이미 한 통지를 기록합니다. 기록을 고치면 앞 기록은 감사 로그에 남습니다."
      onClose={onClose}
      actions={
        <>
          <Button variant="primary" disabled={busy} loading={busy} onClick={() => void save()}>
            기록
          </Button>
          <Button onClick={onClose}>취소</Button>
        </>
      }
    >
      <div className="flex flex-col gap-4">
        <Notice value={notice} />
        <div className="grid items-start gap-4 sm:grid-cols-2">
          <Select label="통지 방법" required value={method} onChange={(e) => setMethod(e.currentTarget.value)}>
            <option value="">고르세요</option>
            {Object.entries(METHOD_LABEL).map(([k, v]) => (
              <option key={k} value={k}>
                {v}
              </option>
            ))}
          </Select>
          <Select label="결과" required value={result} onChange={(e) => setResult(e.currentTarget.value)}>
            <option value="DONE">통지 완료</option>
            <option value="FAILED">통지 실패</option>
          </Select>
        </div>
        <WhenInput label="통지 일시" hint="한국 시간입니다. 지금보다 뒤일 수 없습니다." value={at} onChange={setAt} />
        <Textarea label="메모" maxLength={200} rows={2} value={memo} onChange={(e) => setMemo(e.currentTarget.value)} />
      </div>
    </Modal>
  );
}

/* ───────────────────────── 대상자 상세 ───────────────────────── */

function SubjectInner() {
  const router = useRouter();
  const id = useSearchParams().get('id') ?? '';
  const [s, setS] = useState<SubjectDetail | null>(null);
  const [revealed, setRevealed] = useState(false);
  // 원문을 보여 주는 중인가 — 다시 받지 못해도 원문은 화면에서 지운다
  const raw = useRef(false);
  const [reveal, setReveal] = useState<RevealRequest | null>(null);
  const [notifying, setNotifying] = useState(false);
  const [removing, setRemoving] = useState(false);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<NoticeValue>(null);
  const fail = useCallback((e: unknown) => {
    if (!isRedirected(e)) setNotice({ intent: 'error', text: e instanceof ApiError && e.code === 'NOT_FOUND' ? '대상자를 찾을 수 없습니다.' : messageOf(e) });
  }, []);
  const load = useCallback(() => {
    if (raw.current) setS(null);
    raw.current = false;
    setRevealed(false);
    void post<SubjectDetail>(`${API}/subject/detail`, { id }).then(setS, fail);
  }, [id, fail]);

  useEffect(() => {
    load();
  }, [load]);

  const back = s ? `${HREF}/view?number=${encodeURIComponent(s.breachNumber)}&tab=subjects` : HREF;

  const remove = async () => {
    setBusy(true);
    try {
      await post(`${API}/subject/delete`, { id });
      router.push(back);
    } catch (e) {
      fail(e);
      setBusy(false);
      setRemoving(false);
    }
  };

  return (
    <Page>
      <PageTitle
        description="한 사람의 유출 항목과 통지 이행 기록입니다."
        actions={
          <>
            <Button href={back}>명단</Button>
            {s && (
              <Button
                disabled={revealed}
                onClick={() =>
                  setReveal({
                    api: `${API}/subject/detail`,
                    query: toJson({ id }),
                    apply: (json) => {
                      setS(json as SubjectDetail);
                      raw.current = true;
                      setRevealed(true);
                    },
                  })
                }
              >
                개인정보 보기
              </Button>
            )}
            {s && s.breachState !== 'DRAFT' && (
              <Button variant="primary" onClick={() => setNotifying(true)}>
                통지 기록
              </Button>
            )}
            {s && s.notifyResult === null && s.breachState !== 'TAKEN_DOWN' && (
              <Button variant="dangerOutline" onClick={() => setRemoving(true)}>
                삭제
              </Button>
            )}
          </>
        }
      >
        유출 대상자 상세
      </PageTitle>
      <Notice value={notice} />
      {revealed && <Notice value={{ intent: 'warning', text: '개인정보 원문을 보여 주는 중입니다. 화면을 벗어나거나 새로 고치면 가려집니다.' }} />}
      {s && (
        <Card className="flex flex-col gap-8 p-6 sm:p-8">
          <DocHeader
            mark={
              <>
                <NotifyMark s={s} />
                <Tag tone={KIND_TONE.get(s.breachKind)}>{KIND_LABEL[s.breachKind]}</Tag>
              </>
            }
            number={s.breachNumber}
            title={s.breachTitle}
            facts={[
              { label: '공지 종류', value: `${KIND_LABEL[s.breachKind]}` },
              { label: '공지 상태', value: <StateBadge state={s.breachState} /> },
              { label: '회원번호', value: s.memberNo },
              { label: '이름', value: s.name ?? '—' },
              { label: '휴대폰', value: s.phone ?? '—' },
              { label: '이메일', value: s.email ?? '—' },
              { label: '통지 기한 (72시간)', value: minute(s.deadline) || '—' },
              { label: '등록', value: `${s.createdBy} · ${formatTime(s.createdAt)}` },
            ]}
          />
          <section aria-labelledby="subject-items" className="flex flex-col gap-3">
            <SectionTitle id="subject-items" as="h3">
              이 사람의 유출 항목
            </SectionTitle>
            <ul className="flex flex-wrap gap-1.5">
              {s.breachItems.map((i) => (
                <li key={i}>
                  <Tag tone={s.items.includes(i) ? 'negative' : 'outline'}>{`${i} · ${s.items.includes(i) ? '유출' : '해당 없음'}`}</Tag>
                </li>
              ))}
            </ul>
          </section>
          <section aria-labelledby="subject-notify" className="flex flex-col gap-3">
            <SectionTitle id="subject-notify" as="h3">
              통지 기록
            </SectionTitle>
            <DescriptionList
              className="border-t border-rule pt-3"
              termWidth="sm:grid-cols-[8.5rem_1fr]"
              items={[
                { term: '결과', value: s.notifyResult ? RESULT_LABEL[s.notifyResult] : '기록 없음' },
                { term: '방법', value: s.notifyMethod ? METHOD_LABEL[s.notifyMethod] : '—' },
                { term: '통지 일시', value: <span className="tabular-nums">{minute(s.notifiedAt) || '—'}</span> },
                { term: '메모', value: <span className="break-words">{s.notifyMemo ?? '—'}</span> },
                { term: '기록한 사람', value: s.notifiedBy ? `${s.notifiedBy} · ${formatTime(s.updatedAt)}` : '—' },
              ]}
            />
          </section>
        </Card>
      )}
      {reveal && (
        <RevealDialog
          request={reveal}
          onClose={() => setReveal(null)}
          onNeedAccess={(_, reason) => {
            setReveal(null);
            setNotice({ intent: 'error', text: reason });
          }}
        />
      )}
      {notifying && s && (
        <NotifyDialog
          number={s.breachNumber}
          ids={[s.id]}
          onClose={() => setNotifying(false)}
          onSaved={() => {
            setNotifying(false);
            setNotice({ intent: 'success', text: '통지를 기록했습니다.' });
            load();
          }}
        />
      )}
      {removing && (
        <ConfirmDialog open danger title="대상자 삭제" confirmText="삭제" busy={busy} onConfirm={() => void remove()} onCancel={() => setRemoving(false)}>
          이 대상자를 명단에서 삭제합니까? 통지를 기록한 대상자는 삭제할 수 없습니다.
        </ConfirmDialog>
      )}
    </Page>
  );
}

export function PiiBreachSubjectPage() {
  return (
    <Suspense>
      <SubjectInner />
    </Suspense>
  );
}
