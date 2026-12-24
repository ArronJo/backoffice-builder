'use client';
// 감사 로그 조회 — 감사인 · owner 이상 (docs/09. 감사 로그/01. 요구사항.md §5-8 · §5-9, API.md §6)
// 모양: UI Pattern Atlas — filter row · data-table · status-dot · alert-banner · modal-dialog · description-list (ui/*)
import { Search20Regular, ShieldCheckmark20Regular } from '@fluentui/react-icons';
import { actionHelp } from './actions';
import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { messageOf, post, type PageOf, type PageSize } from './api';
import { canSee, formatTime, todayKst } from './labels';
import { useShell } from './shell';
import {
  AlertBanner,
  Button,
  DateTimeInput,
  DescriptionList,
  EmptyRow,
  Modal,
  Notice,
  Page,
  PageTitle,
  Pager,
  Select,
  StatusBadge,
  Table,
  TableWrap,
  Td,
  TextField,
  Th,
  type NoticeValue,
} from './ui';

/** ip · browser · os 는 레코드의 client (2026-11-18 전 기록 · 배치는 없다) */
type AuditRow = {
  seq: string;
  occurredAt: string;
  actor: string;
  action: string;
  result: string;
  record: string;
  ip: string | null;
  browser: string | null;
  os: string | null;
  target: string | null;
};
type VerifyResult = { verifiedAt: string; ok: boolean; firstBad: number | string | null };
type AuditResult = { page: PageOf<AuditRow>; lastVerify: VerifyResult | null };
type Filter = { from: string; to: string; actor: string; action: string; result: string };

/** 결과 값 (docs/09. 감사 로그/02. 레코드.md §5) */
const RESULTS = [
  'SUCCESS',
  'LOGIN_FAILED',
  'DENIED',
  'INVALID',
  'REJECTED_NUMBER_NOT_STRING',
  'REJECTED_DUPLICATE',
  'REJECTED_ENVELOPE',
  'REJECTED_NONCE',
  'ERROR',
  'RATE_LIMITED',
  'IP_DENIED',
  'IP_BLOCKED',
];

/** 기록 원문을 읽기 좋게 */
function pretty(record: string): string {
  try {
    return JSON.stringify(JSON.parse(record), null, 2);
  } catch {
    return record;
  }
}

function resultTone(result: string): 'success' | 'warning' | 'danger' {
  return result === 'SUCCESS' ? 'success' : result === 'RATE_LIMITED' || result === 'INVALID' || result === 'REJECTED_DUPLICATE' ? 'warning' : 'danger';
}

/* 목록 글자는 기본보다 1px 작게 — 14 → 13px(text-code 토큰) (docs/16. 화면.md §1-16). 줄 위아래 12px (§7-3) */
const CELL = 'py-3 text-code leading-5';

export function AuditPage() {
  const { dashboard } = useShell();
  // 설명 칸 — 간단(한글 이름) ↔ 상세(한글 이름 + 언제 남는지) (docs/16. 화면.md §1-10)
  const [detail, setDetail] = useState(false);
  const [filter, setFilter] = useState<Filter>({ from: '', to: '', actor: '', action: '', result: '' });
  const [page, setPage] = useState(1);
  const [size, setSize] = useState<PageSize>('10');
  const [data, setData] = useState<AuditResult | null>(null);
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [open, setOpen] = useState<AuditRow | null>(null);
  const [verifying, setVerifying] = useState(false);

  const load = useCallback(async (p: number, sz: PageSize, f: Filter) => {
    setNotice(null);
    try {
      setData(await post<AuditResult>('/api/audit/list', { ...f, page: String(p), size: sz }));
    } catch (e) {
      setNotice({ intent: 'error', text: messageOf(e) });
    }
  }, []);

  // 기간은 필수, 기본은 오늘 (§5-8)
  useEffect(() => {
    const today = todayKst();
    const f = { from: today, to: today, actor: '', action: '', result: '' };
    setFilter(f);
    void load(1, '10', f);
  }, [load]);

  if (!canSee.audit(dashboard.me.role)) return <Notice value={{ intent: 'error', text: '권한이 없습니다.' }} />;

  const set = (k: keyof Filter) => (v: string) => setFilter((f) => ({ ...f, [k]: v }));
  const search = (e: FormEvent) => {
    e.preventDefault();
    if (!filter.from || !filter.to) {
      setNotice({ intent: 'error', text: '기간을 입력하세요.' });
      return;
    }
    setPage(1);
    void load(1, size, filter);
  };
  const v = data?.lastVerify;
  const verify = async () => {
    setNotice(null);
    setVerifying(true);
    try {
      const lastVerify = await post<VerifyResult>('/api/audit/verify', {});
      setData((d) => (d ? { ...d, lastVerify } : d));
    } catch (e) {
      setNotice({ intent: 'error', text: messageOf(e) });
    } finally {
      setVerifying(false);
    }
  };

  return (
    <Page>
      <PageTitle>감사 로그</PageTitle>
      {/* 마지막 체인 검증 시각 · 결과 (§5-9) — 지금 검증 버튼은 띠 안 동작 자리 */}
      {data && (
        <AlertBanner
          tone={!v ? 'info' : v.ok ? 'success' : 'error'}
          title={!v ? '체인 검증 기록이 아직 없습니다.' : v.ok ? '마지막 체인 검증 — 정상' : '마지막 체인 검증 — 실패'}
          action={
            <Button size="sm" leftIcon={<ShieldCheckmark20Regular aria-hidden="true" />} loading={verifying} onClick={() => void verify()}>
              지금 검증
            </Button>
          }
        >
          {v && (
            <span className="tabular-nums">
              {formatTime(v.verifiedAt)}
              {!v.ok && ` · 처음 어긋난 줄 번호 ${String(v.firstBad ?? '-')}`}
            </span>
          )}
        </AlertBanner>
      )}
      <Notice value={notice} />
      {/* 검색 조건은 위로 맞춘다 — 도움말이 있는 칸 때문에 입력칸 높이가 어긋나지 않게. 도움말은 입력칸 아래 (docs/16. 화면.md §1-13) */}
      <form className="flex flex-wrap items-start gap-4 rounded-surface border border-rule bg-paper px-6 py-4" onSubmit={search} aria-label="감사 로그 찾기">
        <DateTimeInput kind="date" size="sm" className="w-40" label="기간 시작" required value={filter.from} onChange={(e) => set('from')(e.currentTarget.value)} />
        <DateTimeInput kind="date" size="sm" className="w-40" label="기간 끝" required value={filter.to} onChange={(e) => set('to')(e.currentTarget.value)} />
        <TextField size="sm" className="w-52" label="누가" description="계정 ID · 배치 이름 · 접속 IP" value={filter.actor} onChange={(e) => set('actor')(e.currentTarget.value)} />
        <TextField size="sm" className="w-52" label="무엇을" description="행위 코드 · API 명" value={filter.action} onChange={(e) => set('action')(e.currentTarget.value)} />
        <Select
          size="sm"
          className="w-56"
          label="결과"
          value={filter.result}
          onChange={(e) => set('result')(e.currentTarget.value)}
          data={[{ value: '', label: '전체' }, ...RESULTS.map((r) => ({ value: r, label: r }))]}
        />
        {/* 찾기 버튼 위에 빈 이름 자리를 두어 입력칸과 같은 줄에 놓는다 (§1-13) */}
        <div className="flex flex-col">
          <span aria-hidden="true" className="mb-1.5 block text-caption">
            {' '}
          </span>
          <Button type="submit" size="sm" variant="primary" leftIcon={<Search20Regular aria-hidden="true" />}>
            찾기
          </Button>
        </div>
      </form>
      {data && (
        <>
          <TableWrap>
            <Table aria-label="감사 로그">
              <thead>
                <tr>
                  <Th numeric>번호</Th>
                  <Th>시각</Th>
                  <Th>누가</Th>
                  <Th>무엇을</Th>
                  <Th>대상</Th>
                  <Th>
                    <span className="inline-flex items-center gap-2">
                      설명
                      <Button
                        size="sm"
                        variant={detail ? 'primary' : 'outline'}
                        className="h-6 px-2 text-micro"
                        aria-pressed={detail}
                        onClick={() => setDetail((x) => !x)}
                        aria-label="설명 상세 보기"
                      >
                        {detail ? '간단히' : '상세히'}
                      </Button>
                    </span>
                  </Th>
                  <Th>접속 IP</Th>
                  <Th>브라우저</Th>
                  <Th>OS</Th>
                  <Th>결과</Th>
                </tr>
              </thead>
              <tbody>
                {data.page.items.length === 0 && <EmptyRow colSpan={10}>찾은 기록이 없습니다. (현재 {page}페이지)</EmptyRow>}
                {data.page.items.map((r) => (
                  // 줄을 클릭하시면 상세가 열린다 — 키보드는 Enter · Space (docs/16. 화면.md §1-19)
                  <tr
                    key={r.seq}
                    className="cursor-pointer focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-ink"
                    tabIndex={0}
                    aria-label={`${r.seq}번 기록 상세 보기`}
                    onClick={() => setOpen(r)}
                    onKeyDown={(e) => {
                      if (e.key === 'Enter' || e.key === ' ') {
                        e.preventDefault();
                        setOpen(r);
                      }
                    }}
                  >
                    <Td numeric className={CELL}>
                      {r.seq}
                    </Td>
                    <Td className={CELL}>
                      {/* 시각은 날짜 · 시간 두 줄 — 가로 스크롤을 줄인다 (docs/16. 화면.md §1-20) */}
                      <TwoLines text={formatTime(r.occurredAt)} at="first" />
                    </Td>
                    <Td wrap className={CELL}>
                      {/* 누가 — 자동 작업(system:<이름>)은 길어서 system: 뒤에서 줄을 바꾼다 (docs/16. 화면.md §1-20) */}
                      <span className="inline-block max-w-[150px]">
                        {r.actor.startsWith('system:') ? (
                          <>
                            system:
                            <wbr />
                            <span className="font-mono text-micro whitespace-nowrap">{r.actor.slice('system:'.length)}</span>
                          </>
                        ) : (
                          r.actor
                        )}
                      </span>
                    </Td>
                    <Td wrap className={`${CELL} max-w-[150px]`}>
                      <span className="font-mono text-micro break-all">{r.action}</span>
                    </Td>
                    {/* 대상 — 첨부 기록은 파일 이름(200자까지)이라 두 줄까지만 보이고 전체는 상세 · 말풍선으로 (docs/16. 화면.md §1-17) */}
                    <Td wrap className={`${CELL} max-w-[220px] min-w-[110px]`}>
                      <span className="line-clamp-2 break-all" title={r.target ?? undefined}>
                        {r.target ?? '-'}
                      </span>
                    </Td>
                    {/* 상세 설명이 옆 칸으로 넘치지 않게 — 칸 안에서 줄을 바꾼다 */}
                    <Td wrap className={`${CELL} max-w-[360px] min-w-[140px] align-top`}>
                      <ActionHelpCell action={r.action} detail={detail} />
                    </Td>
                    <Td className={`${CELL} font-mono`}>{r.ip ?? '-'}</Td>
                    <Td className={CELL}>
                      <TwoLines text={r.browser ?? '-'} at="last" />
                    </Td>
                    <Td className={CELL}>
                      <TwoLines text={r.os ?? '-'} at="last" />
                    </Td>
                    <Td className={CELL}>
                      <StatusBadge tone={resultTone(r.result)}>{r.result}</StatusBadge>
                    </Td>
                  </tr>
                ))}
              </tbody>
            </Table>
          </TableWrap>
          <Pager
            label="감사 로그"
            page={Number(data.page.page)}
            size={size}
            total={Number(data.page.total)}
            onChange={(p, sz) => {
              setPage(p);
              setSize(sz);
              void load(p, sz, filter);
            }}
          />
        </>
      )}
      <Modal open={open !== null} title={`${open?.seq ?? ''}번 기록`} onClose={() => setOpen(null)} size="lg" actions={<Button onClick={() => setOpen(null)}>닫기</Button>}>
        {open && (
          <div className="flex flex-col gap-4">
            <DescriptionList
              termWidth="sm:grid-cols-[6rem_1fr]"
              items={[
                { term: '시각', value: <span className="tabular-nums">{formatTime(open.occurredAt)}</span> },
                { term: '누가', value: open.actor },
                { term: '무엇을', value: <span className="font-mono text-micro break-all">{open.action}</span> },
                { term: '결과', value: <StatusBadge tone={resultTone(open.result)}>{open.result}</StatusBadge> },
              ]}
            />
            <pre className="max-h-[50vh] overflow-auto rounded-input border border-rule bg-field px-4 py-3 font-mono text-micro leading-5 whitespace-pre-wrap text-ink">
              {pretty(open.record)}
            </pre>
          </div>
        )}
      </Modal>
    </Page>
  );
}

/** 공백에서 두 줄로 나눈다 — 시각은 첫 공백(날짜 / 시간), 브라우저 · OS 는 마지막 공백(이름 / 버전). 줄 안에서는 끊지 않는다 (docs/16. 화면.md §1-20) */
function TwoLines({ text, at }: { text: string; at: 'first' | 'last' }) {
  const i = at === 'first' ? text.indexOf(' ') : text.lastIndexOf(' ');
  if (i < 0) return <span className="block whitespace-nowrap tabular-nums">{text}</span>;
  return (
    <>
      <span className="block whitespace-nowrap tabular-nums">{text.slice(0, i)}</span>
      <span className="block whitespace-nowrap text-graphite tabular-nums">{text.slice(i + 1)}</span>
    </>
  );
}

/** 설명 칸 — 한글 이름, 상세면 언제 남는지까지. 설명이 없으면 그렇다고 적는다 (docs/16. 화면.md §1-10) */
function ActionHelpCell({ action, detail }: { action: string; detail: boolean }) {
  const { dashboard } = useShell();
  const help = actionHelp(action, dashboard.menus);
  if (!help) return <span className="text-subtle">설명이 아직 없습니다.</span>;
  return (
    <span className="flex flex-col gap-0.5 py-1 break-keep">
      <span className="font-medium">{help.title}</span>
      {detail && <span className="text-micro text-graphite">{help.detail}</span>}
    </span>
  );
}
