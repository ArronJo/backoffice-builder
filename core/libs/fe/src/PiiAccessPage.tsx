'use client';
// 개인정보 권한 관리 — 요청 · 결재 중 · 승인 · 반려 · 만료 목록과 이력 (docs/07. 개인정보 처리.md §4-18 ~ §4-20, API.md §7)
// 모양: UI Pattern Atlas — tabs(ink 밑줄) · filter row · data-table · status-dot · tag · pagination (ui/*)
import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { messageOf, post, sealFor, type PageOf, type PageSize } from './api';
import { decide, useApprovers, usePasswordAction } from './approvals';
import { approvalStatusLabel, canSee, formatTime, roleLabel, targetLabel } from './labels';
import { useShell } from './shell';
import {
  Button,
  EmptyRow,
  Notice,
  Page,
  PageTitle,
  Pager,
  PasswordField,
  Section,
  Select,
  StatusBadge,
  Table,
  TableWrap,
  Tabs,
  Tag,
  Td,
  Th,
  Toolbar,
  type NoticeValue,
  type TagTone,
} from './ui';

type Row = {
  id: string;
  kind: string;
  target: string;
  requester: string;
  requesterEmployeeNo: string;
  approver: string;
  status: string;
  requestedAt: string;
  decidedAt: string | null;
  expiresAt: string | null;
};
type HistoryRow = { id: string; requestId: string | null; event: string; actor: string; target: string; detail: string; at: string };
type Target = { kind: string; target: string; name: string };

function eventLabel(e: string): string {
  switch (e) {
    case 'REQUEST':
      return '요청';
    case 'APPROVE':
      return '승인';
    case 'REJECT':
      return '반려';
    case 'VIEW':
      return '원문 조회';
    default:
      return e;
  }
}

function eventTone(e: string): TagTone {
  switch (e) {
    case 'APPROVE':
      return 'positive';
    case 'REJECT':
      return 'negative';
    case 'VIEW':
      return 'warning';
    default:
      return 'neutral';
  }
}

function statusTone(s: string): 'success' | 'danger' | 'informative' | 'warning' {
  return s === 'APPROVED' ? 'success' : s === 'REJECTED' ? 'danger' : s === 'PENDING' ? 'informative' : 'warning';
}

function kindLabel(k: string): string {
  return k === 'PII_VIEW' ? '개인정보 보기' : k === 'FEATURE' ? '결재 기능' : k;
}

export function PiiAccessPage() {
  const { dashboard, reload } = useShell();
  const me = dashboard.me;
  const [tab, setTab] = useState<'list' | 'history'>('list');
  const [status, setStatus] = useState('');
  const [page, setPage] = useState(1);
  const [size, setSize] = useState<PageSize>('10');
  const [list, setList] = useState<PageOf<Row> | null>(null);
  const [history, setHistory] = useState<PageOf<HistoryRow> | null>(null);
  const [notice, setNotice] = useState<NoticeValue>(null);
  // 승인 · 반려 앞의 비밀번호 확인 (docs/07. 개인정보 처리.md §4-12-1)
  const [askPassword, passwordDialog] = usePasswordAction();

  const loadList = useCallback(async (p: number, sz: PageSize, st: string) => {
    try {
      setList(await post<PageOf<Row>>('/api/pii-access/list', { status: st || null, page: String(p), size: sz }));
    } catch (e) {
      setNotice({ intent: 'error', text: messageOf(e) });
    }
  }, []);
  const loadHistory = useCallback(async (p: number, sz: PageSize) => {
    try {
      setHistory(await post<PageOf<HistoryRow>>('/api/pii-access/history', { page: String(p), size: sz }));
    } catch (e) {
      setNotice({ intent: 'error', text: messageOf(e) });
    }
  }, []);

  useEffect(() => {
    if (tab === 'list') void loadList(1, '10', '');
    else void loadHistory(1, '10');
    setPage(1);
    setSize('10');
    setStatus('');
  }, [tab, loadList, loadHistory]);

  // 감사인은 이 메뉴를 쓰지 않는다 (§4-20)
  if (!canSee.piiAccess(me.role)) return <Notice value={{ intent: 'error', text: '권한이 없습니다.' }} />;

  const onDecide = (id: string, approve: boolean) =>
    askPassword({
      title: approve ? '승인' : '반려',
      text: `${id}번 요청을 ${approve ? '승인' : '반려'}합니다. 본인 확인을 위해 비밀번호를 입력하세요.`,
      confirm: approve ? '승인' : '반려',
      run: async (password) => {
        setNotice({ intent: 'success', text: await decide(id, approve, password) });
        void loadList(page, size, status);
        void reload();
      },
    });

  return (
    <Page>
      <PageTitle>개인정보 권한 관리</PageTitle>
      {passwordDialog}
      <Notice value={notice} />
      {me.role === 'USER' && <RequestForm menus={dashboard.menus} onRequested={() => void loadList(1, size, status)} setNotice={setNotice} />}
      <Tabs
        label="개인정보 권한 관리 보기"
        value={tab}
        onChange={(v) => setTab(v)}
        items={[
          { value: 'list', label: '요청 목록' },
          { value: 'history', label: '이력' },
        ]}
      />
      {tab === 'list' && (
        <>
          <Toolbar>
            <Select
              label="상태"
              size="sm"
              className="w-40"
              value={status}
              onChange={(e) => {
                const v = e.currentTarget.value;
                setStatus(v);
                setPage(1);
                void loadList(1, size, v);
              }}
              data={[{ value: '', label: '전체' }, ...['PENDING', 'APPROVED', 'REJECTED', 'EXPIRED'].map((s) => ({ value: s, label: approvalStatusLabel(s) }))]}
            />
          </Toolbar>
          {list && (
            <>
              <TableWrap>
                <Table aria-label="권한 요청 목록">
                  <thead>
                    <tr>
                      <Th numeric>번호</Th>
                      <Th>종류</Th>
                      <Th>화면 · 기능</Th>
                      <Th>요청자 (사번)</Th>
                      <Th>결재자</Th>
                      <Th>상태</Th>
                      <Th>요청 시각</Th>
                      <Th>결재 시각</Th>
                      <Th>만료 시각</Th>
                      <Th>결재</Th>
                    </tr>
                  </thead>
                  <tbody>
                    {list.items.length === 0 && <EmptyRow colSpan={10}>요청이 없습니다.</EmptyRow>}
                    {list.items.map((r) => (
                      <tr key={r.id}>
                        <Td numeric>{r.id}</Td>
                        <Td>
                          <Tag tone="outline">{kindLabel(r.kind)}</Tag>
                        </Td>
                        <Td>{targetLabel(r.kind, r.target, dashboard.menus)}</Td>
                        <Td>
                          {r.requester} <span className="text-graphite">({r.requesterEmployeeNo})</span>
                        </Td>
                        <Td>{r.approver}</Td>
                        <Td>
                          <StatusBadge tone={statusTone(r.status)}>{approvalStatusLabel(r.status)}</StatusBadge>
                        </Td>
                        <Td className="tabular-nums">{formatTime(r.requestedAt)}</Td>
                        <Td className="tabular-nums">{formatTime(r.decidedAt)}</Td>
                        <Td className="tabular-nums">{formatTime(r.expiresAt)}</Td>
                        <Td>
                          {canSee.approve(me.role) && r.approver === me.loginId && r.status === 'PENDING' ? (
                            <span className="inline-flex gap-2">
                              <Button size="sm" variant="primary" onClick={() => void onDecide(r.id, true)} aria-label={`${r.id}번 승인`}>
                                승인
                              </Button>
                              <Button size="sm" onClick={() => void onDecide(r.id, false)} aria-label={`${r.id}번 반려`}>
                                반려
                              </Button>
                            </span>
                          ) : (
                            <span className="text-subtle">-</span>
                          )}
                        </Td>
                      </tr>
                    ))}
                  </tbody>
                </Table>
              </TableWrap>
              <Pager
                label="권한 요청 목록"
                page={Number(list.page)}
                size={size}
                total={Number(list.total)}
                onChange={(p, sz) => {
                  setPage(p);
                  setSize(sz);
                  void loadList(p, sz, status);
                }}
              />
            </>
          )}
        </>
      )}
      {tab === 'history' && history && (
        <>
          <TableWrap>
            <Table aria-label="이력">
              <thead>
                <tr>
                  <Th numeric>번호</Th>
                  <Th numeric>요청 번호</Th>
                  <Th>일</Th>
                  <Th>누가</Th>
                  <Th>화면 · 기능</Th>
                  <Th>내용</Th>
                  <Th>시각</Th>
                </tr>
              </thead>
              <tbody>
                {history.items.length === 0 && <EmptyRow colSpan={7}>이력이 없습니다.</EmptyRow>}
                {history.items.map((h) => (
                  <tr key={h.id}>
                    <Td numeric>{h.id}</Td>
                    <Td numeric>{h.requestId ?? '-'}</Td>
                    <Td>
                      <Tag tone={eventTone(h.event)}>{eventLabel(h.event)}</Tag>
                    </Td>
                    <Td>{h.actor}</Td>
                    <Td>{h.target}</Td>
                    <Td wrap>
                      <code className="font-mono text-micro break-all text-graphite">{h.detail}</code>
                    </Td>
                    <Td className="tabular-nums">{formatTime(h.at)}</Td>
                  </tr>
                ))}
              </tbody>
            </Table>
          </TableWrap>
          <Pager
            label="이력"
            page={Number(history.page)}
            size={size}
            total={Number(history.total)}
            onChange={(p, sz) => {
              setPage(p);
              setSize(sz);
              void loadHistory(p, sz);
            }}
          />
        </>
      )}
    </Page>
  );
}

/** 권한 요청 — 사용자만. owner 이상은 결재 없이 쓴다 (§4-11) */
function RequestForm({ menus, onRequested, setNotice }: { menus: { id: string; name: string }[]; onRequested: () => void; setNotice: (n: NoticeValue) => void }) {
  const { approvers } = useApprovers(true);
  const [targets, setTargets] = useState<Target[]>([]);
  const [target, setTarget] = useState('');
  const [approver, setApprover] = useState('');
  const [password, setPassword] = useState('');
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    post<Target[]>('/api/pii-access/targets')
      .then(setTargets)
      .catch(() => setTargets([]));
  }, []);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const t = targets.find((x) => `${x.kind}|${x.target}` === target);
    if (!t || !approver || !password) {
      setNotice({ intent: 'error', text: !password && t && approver ? '비밀번호를 입력하세요.' : '대상과 결재자를 고르세요.' });
      return;
    }
    setBusy(true);
    try {
      // 요청할 때도 본인 비밀번호를 다시 확인한다 (docs/07. 개인정보 처리.md §4-12-1)
      const sealed = await sealFor('/api/pii-access/request', { password });
      setPassword('');
      const r = await post<{ message: string }>('/api/pii-access/request', { kind: t.kind, target: t.target, approver, sealed });
      setNotice({ intent: 'success', text: r.message });
      onRequested();
    } catch (err) {
      setNotice({ intent: 'error', text: messageOf(err) });
    } finally {
      setBusy(false);
    }
  };

  return (
    <Section id="request" title="권한 요청">
      <form className="flex flex-wrap items-end gap-4" onSubmit={(e) => void submit(e)}>
        <Select
          label="화면 · 기능"
          required
          className="w-64"
          value={target}
          onChange={(e) => setTarget(e.currentTarget.value)}
          data={[
            { value: '', label: '고르세요' },
            ...targets.map((t) => ({ value: `${t.kind}|${t.target}`, label: t.kind === 'PII_VIEW' ? targetLabel(t.kind, t.target, menus) : `${t.name} (결재 기능)` })),
          ]}
        />
        <Select
          label="결재자"
          required
          className="w-64"
          value={approver}
          onChange={(e) => setApprover(e.currentTarget.value)}
          data={[{ value: '', label: '고르세요' }, ...approvers.map((a) => ({ value: a.loginId, label: `${a.loginId} · ${a.name} · ${roleLabel(a.role)}` }))]}
        />
        <PasswordField label="비밀번호" required className="w-56" value={password} onChange={(e) => setPassword(e.currentTarget.value)} autoComplete="current-password" />
        <Button type="submit" variant="primary" disabled={busy} loading={busy}>
          요청
        </Button>
      </form>
    </Section>
  );
}
