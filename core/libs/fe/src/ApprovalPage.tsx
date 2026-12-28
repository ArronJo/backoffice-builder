'use client';
// 결재 — 내게 온 결재 대기 · 최근 처리 내역. 결재자 · owner 이상 (docs/16. 화면.md §2-5 · §2-6 · §1-28)
// 모양: UI Pattern Atlas — data-table · status-dot · modal-dialog (ui/*)
import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { messageOf, post, sealFor } from './api';
import { ApprovalTable, decide, usePasswordAction } from './approvals';
import { canSee, formatTime, isOwner, lowerRoles, roleLabel } from './labels';
import { countryName } from './DevicesPage';
import { lockOf } from './UsersPage';
import { useShell, type Dashboard } from './shell';
import {
  Button,
  Checkbox,
  EmptyState,
  Modal,
  Notice,
  Page,
  PageTitle,
  PasswordField,
  Section,
  Select,
  StatusBadge,
  Table,
  TableWrap,
  Td,
  Textarea,
  TextLink,
  Th,
  type NoticeValue,
} from './ui';

/** 결재 대기 · 최근 처리 내역 — 대시보드와 결재 화면이 함께 쓴다 (§2-5 · §2-6) */
export function ApprovalSections({ d, onDecide }: { d: Dashboard; onDecide: (id: string, approve: boolean) => void }) {
  return (
    <>
      <Section id="pending" title={`내게 온 결재 대기 (${d.pendingApprovals.length}건)`}>
        <ApprovalTable label="결재 대기" rows={d.pendingApprovals} menus={d.menus} onDecide={onDecide} />
      </Section>
      <Section id="recent" title="최근 처리 내역 (30일)">
        <ApprovalTable label="최근 처리 내역" rows={d.recentDecisions} menus={d.menus} />
        <p className="text-caption">
          <TextLink href="/pii-access">개인정보 권한 관리에서 모두 보기 →</TextLink>
        </p>
      </Section>
    </>
  );
}

type IpRequest = {
  id: string;
  ip: string;
  requester: string;
  reason: string;
  requestedAt: string;
  status: 'PENDING' | 'APPROVED' | 'REJECTED';
  reviewer: string | null;
  reviewedAt: string | null;
  country: string | null;
  region: string | null;
  city: string | null;
  stillBlocked: boolean;
};

/** 디바이스 관리의 IP 차단 요청 — 이미 막혀 있다. owner 이상이 승인(그대로) · 반려(풀기). 자기 요청은 다른 owner 가 (docs/01. 접근 통제.md §2-9) */
function IpRequests({ me, setNotice, onChanged }: { me: string; setNotice: (n: NoticeValue) => void; onChanged: () => Promise<unknown> }) {
  const [rows, setRows] = useState<IpRequest[] | null>(null);
  const load = useCallback(async () => {
    try {
      setRows(await post<IpRequest[]>('/api/ip-block/requests'));
    } catch (e) {
      setNotice({ intent: 'error', text: messageOf(e) });
    }
  }, [setNotice]);
  useEffect(() => {
    void load();
  }, [load]);
  const act = async (id: string, approve: boolean) => {
    try {
      const r = await post<{ message: string }>(approve ? '/api/ip-block/requests/approve' : '/api/ip-block/requests/reject', { id });
      setNotice({ intent: 'success', text: r.message });
      await load();
      await onChanged();
    } catch (e) {
      setNotice({ intent: 'error', text: messageOf(e) });
    }
  };
  const waiting = rows?.filter((r) => r.status === 'PENDING').length ?? 0;
  const place = (r: IpRequest) => [r.country ? countryName(r.country) : null, r.region, r.city].filter(Boolean).join(' · ') || '-';
  return (
    <Section
      id="ip-requests"
      title={`IP 차단 요청 확인 (${waiting}건)`}
      description="사용자가 디바이스 관리에서 요청해 이미 차단된 IP 입니다. 승인하시면 차단을 유지하고, 반려하시면 차단을 풉니다. 최근 30일 처리 내역도 함께 보여 줍니다."
    >
      {rows && rows.length === 0 && <EmptyState inline title="없습니다." />}
      {rows && rows.length > 0 && (
        <TableWrap>
          <Table aria-label="IP 차단 요청">
            <thead>
              <tr>
                <Th>처리</Th>
                <Th>요청자</Th>
                <Th>IP</Th>
                <Th>위치</Th>
                <Th>사유</Th>
                <Th>요청 시각</Th>
                <Th>상태</Th>
              </tr>
            </thead>
            <tbody>
              {rows.map((r) => (
                <tr key={r.id}>
                  <Td>
                    {r.status === 'PENDING' && r.requester !== me && (
                      <span className="inline-flex gap-2">
                        <Button size="sm" variant="danger" disabled={!r.stillBlocked} onClick={() => void act(r.id, true)}>
                          승인
                        </Button>
                        <Button size="sm" onClick={() => void act(r.id, false)}>
                          반려
                        </Button>
                      </span>
                    )}
                    {r.status === 'PENDING' && r.requester === me && <span className="text-caption text-graphite">본인 요청은 다른 owner 가 확인합니다.</span>}
                  </Td>
                  <Td>{r.requester}</Td>
                  <Td className="font-mono">{r.ip}</Td>
                  <Td>{place(r)}</Td>
                  <Td wrap className="min-w-48 [overflow-wrap:anywhere]">
                    {r.reason}
                  </Td>
                  <Td className="tabular-nums">{formatTime(r.requestedAt)}</Td>
                  <Td>
                    {r.status === 'PENDING' ? (
                      <StatusBadge tone="warning">{r.stillBlocked ? '확인 대기 · 차단 중' : '확인 대기 · 이미 풀림'}</StatusBadge>
                    ) : (
                      <StatusBadge tone={r.status === 'APPROVED' ? 'danger' : 'informative'}>
                        {r.status === 'APPROVED' ? '승인 · 차단 유지' : '반려 · 차단 풂'} ({r.reviewer ?? '-'}, {formatTime(r.reviewedAt)})
                      </StatusBadge>
                    )}
                  </Td>
                </tr>
              ))}
            </tbody>
          </Table>
        </TableWrap>
      )}
    </Section>
  );
}

type SignupRow = {
  id: string;
  loginId: string;
  name: string;
  employeeNo: string;
  deptCode: string;
  reason: string;
  requestedIp: string;
  requestedAt: string;
  status: 'PENDING' | 'APPROVED' | 'REJECTED' | 'EXPIRED';
  role: string | null;
  reviewer: string | null;
  reviewedAt: string | null;
  rejectReason: string | null;
  /** 같은 ID 의 계정이 이미 있다 — 승인할 수 없다 */
  taken: boolean;
};

type Decision = { row: SignupRow; approve: boolean };

/** 가입 요청 — 로그인 화면에서 들어온 요청. primary-owner 만 승인(등급을 고르고 임시 비밀번호 발급) · 반려(사유) (docs/06. 사용자 관리.md §5) */
function SignupRequests({ setNotice, onChanged }: { setNotice: (n: NoticeValue) => void; onChanged: () => Promise<unknown> }) {
  const [rows, setRows] = useState<SignupRow[] | null>(null);
  const [decision, setDecision] = useState<Decision | null>(null);
  const [issued, setIssued] = useState<{ loginId: string; tempPassword: string } | null>(null);
  const load = useCallback(async () => {
    try {
      setRows(await post<SignupRow[]>('/api/signup/requests'));
    } catch (e) {
      setNotice({ intent: 'error', text: messageOf(e) });
    }
  }, [setNotice]);
  useEffect(() => {
    void load();
  }, [load]);
  const waiting = rows?.filter((r) => r.status === 'PENDING').length ?? 0;
  const statusBadge = (r: SignupRow) => {
    switch (r.status) {
      case 'PENDING':
        return <StatusBadge tone="warning">{r.taken ? '대기 · 이미 있는 ID' : '대기'}</StatusBadge>;
      case 'APPROVED':
        return (
          <StatusBadge tone="success">
            승인 · {roleLabel(r.role)} ({r.reviewer ?? '-'}, {formatTime(r.reviewedAt)})
          </StatusBadge>
        );
      case 'REJECTED':
        return (
          <StatusBadge tone="danger">
            반려 · {r.rejectReason ?? '-'} ({r.reviewer ?? '-'}, {formatTime(r.reviewedAt)})
          </StatusBadge>
        );
      case 'EXPIRED':
        return <StatusBadge tone="informative">만료 ({formatTime(r.reviewedAt)})</StatusBadge>;
    }
  };
  return (
    <Section
      id="signup-requests"
      title={`가입 요청 (${waiting}건)`}
      description="로그인 화면에서 들어온 가입 요청입니다. 승인하시면 고르신 등급으로 계정을 만들고 임시 비밀번호를 한 번만 보여 드립니다 — 신청자에게 직접 전해 주세요. 7일 안에 처리하지 않으면 만료됩니다. 최근 30일 처리 내역도 함께 보여 줍니다."
    >
      {rows && rows.length === 0 && <EmptyState inline title="없습니다." />}
      {rows && rows.length > 0 && (
        <TableWrap>
          <Table aria-label="가입 요청">
            <thead>
              <tr>
                <Th>처리</Th>
                <Th>ID</Th>
                <Th>이름</Th>
                <Th>사번</Th>
                <Th>부서 코드</Th>
                <Th>요청 사유</Th>
                <Th>요청 시각 · IP</Th>
                <Th>상태</Th>
              </tr>
            </thead>
            <tbody>
              {rows.map((r) => (
                <tr key={r.id}>
                  <Td>
                    {r.status === 'PENDING' && (
                      <span className="inline-flex gap-2">
                        <Button size="sm" variant="primary" disabled={r.taken} onClick={() => setDecision({ row: r, approve: true })}>
                          승인
                        </Button>
                        <Button size="sm" onClick={() => setDecision({ row: r, approve: false })}>
                          반려
                        </Button>
                      </span>
                    )}
                  </Td>
                  <Td className="font-medium">{r.loginId}</Td>
                  <Td>{r.name}</Td>
                  <Td>{r.employeeNo}</Td>
                  <Td>{r.deptCode}</Td>
                  <Td wrap className="min-w-48 [overflow-wrap:anywhere]">
                    {r.reason}
                  </Td>
                  <Td>
                    <div className="tabular-nums">{formatTime(r.requestedAt)}</div>
                    <div className="mt-0.5 font-mono text-micro text-graphite">{r.requestedIp}</div>
                  </Td>
                  <Td>{statusBadge(r)}</Td>
                </tr>
              ))}
            </tbody>
          </Table>
        </TableWrap>
      )}
      {decision && (
        <SignupDecision
          decision={decision}
          onClose={() => setDecision(null)}
          onDone={async (text, temp) => {
            setDecision(null);
            if (temp) setIssued(temp);
            setNotice({ intent: 'success', text });
            await load();
            await onChanged();
          }}
        />
      )}
      <Modal open={issued !== null} title="임시 비밀번호" onClose={() => setIssued(null)}>
        <div className="flex flex-col gap-4">
          <p className="text-body-sm text-ink">
            {issued?.loginId} 의 임시 비밀번호입니다. <strong className="font-semibold">지금 한 번만</strong> 보입니다. 신청자에게 직접 전해 주세요. 24시간 안에 첫 로그인해 바꿔야
            합니다.
          </p>
          <pre className="rounded-input border border-rule bg-field px-4 py-3 font-mono text-body select-all">{issued?.tempPassword}</pre>
        </div>
      </Modal>
    </Section>
  );
}

type UnlockRow = {
  id: string;
  loginId: string;
  requestedIp: string;
  requestedAt: string;
  status: 'PENDING' | 'APPROVED' | 'REJECTED' | 'EXPIRED';
  reviewer: string | null;
  reviewedAt: string | null;
  rejectReason: string | null;
  lockedReason: string | null;
  /** 보는 사람이 처리할 수 있다 — 자기보다 낮은 등급만 (서버가 판정) */
  approvable: boolean;
};

/** 잠금 해제 요청 — 잠긴 계정의 주인이 로그인 화면에서 비밀번호를 넣어 보낸 요청. owner 이상이 승인(잠금 해제) · 반려(사유) (docs/03. 로그인.md §2-8-1) */
function UnlockRequests({ setNotice, onChanged }: { setNotice: (n: NoticeValue) => void; onChanged: () => Promise<unknown> }) {
  const [rows, setRows] = useState<UnlockRow[] | null>(null);
  const [rejecting, setRejecting] = useState<UnlockRow | null>(null);
  const load = useCallback(async () => {
    try {
      setRows(await post<UnlockRow[]>('/api/unlock/requests'));
    } catch (e) {
      setNotice({ intent: 'error', text: messageOf(e) });
    }
  }, [setNotice]);
  useEffect(() => {
    void load();
  }, [load]);
  const done = async (text: string) => {
    setNotice({ intent: 'success', text });
    await load();
    await onChanged();
  };
  const approve = async (id: string) => {
    try {
      await done((await post<{ message: string }>('/api/unlock/requests/approve', { id })).message);
    } catch (e) {
      setNotice({ intent: 'error', text: messageOf(e) });
    }
  };
  const waiting = rows?.filter((r) => r.status === 'PENDING').length ?? 0;
  const statusBadge = (r: UnlockRow) => {
    switch (r.status) {
      case 'PENDING':
        return <StatusBadge tone="warning">대기{r.lockedReason ? ` · 잠김 사유 ${lockOf(r.lockedReason)}` : ''}</StatusBadge>;
      case 'APPROVED':
        return (
          <StatusBadge tone="success">
            승인 · 잠금 해제 ({r.reviewer ?? '-'}, {formatTime(r.reviewedAt)})
          </StatusBadge>
        );
      case 'REJECTED':
        return (
          <StatusBadge tone="danger">
            반려 · {r.rejectReason ?? '-'} ({r.reviewer ?? '-'}, {formatTime(r.reviewedAt)})
          </StatusBadge>
        );
      case 'EXPIRED':
        return <StatusBadge tone="informative">만료 ({formatTime(r.reviewedAt)})</StatusBadge>;
    }
  };
  return (
    <Section
      id="unlock-requests"
      title={`잠금 해제 요청 (${waiting}건)`}
      description="잠긴 계정의 주인이 로그인 화면에서 비밀번호를 확인받아 보낸 요청입니다. 승인하시면 잠금이 풀립니다. 자기보다 낮은 등급의 계정만 처리하실 수 있습니다. 7일 안에 처리하지 않거나 사용자관리에서 먼저 풀면 만료됩니다. 최근 30일 처리 내역도 함께 보여 줍니다."
    >
      {rows && rows.length === 0 && <EmptyState inline title="없습니다." />}
      {rows && rows.length > 0 && (
        <TableWrap>
          <Table aria-label="잠금 해제 요청">
            <thead>
              <tr>
                <Th>처리</Th>
                <Th>ID</Th>
                <Th>요청 시각 · IP</Th>
                <Th>상태</Th>
              </tr>
            </thead>
            <tbody>
              {rows.map((r) => (
                <tr key={r.id}>
                  <Td>
                    {r.status === 'PENDING' && r.approvable && (
                      <span className="inline-flex gap-2">
                        <Button size="sm" variant="primary" onClick={() => void approve(r.id)}>
                          승인
                        </Button>
                        <Button size="sm" onClick={() => setRejecting(r)}>
                          반려
                        </Button>
                      </span>
                    )}
                    {r.status === 'PENDING' && !r.approvable && <span className="text-caption text-graphite">더 높은 등급이 처리합니다.</span>}
                  </Td>
                  <Td className="font-medium">{r.loginId}</Td>
                  <Td>
                    <div className="tabular-nums">{formatTime(r.requestedAt)}</div>
                    <div className="mt-0.5 font-mono text-micro text-graphite">{r.requestedIp}</div>
                  </Td>
                  <Td>{statusBadge(r)}</Td>
                </tr>
              ))}
            </tbody>
          </Table>
        </TableWrap>
      )}
      {rejecting && (
        <UnlockReject
          row={rejecting}
          onClose={() => setRejecting(null)}
          onDone={async (text) => {
            setRejecting(null);
            await done(text);
          }}
        />
      )}
    </Section>
  );
}

/** 잠금 해제 요청 반려 팝업 — 사유만 받는다 */
function UnlockReject({ row, onClose, onDone }: { row: UnlockRow; onClose: () => void; onDone: (text: string) => Promise<void> }) {
  const [reason, setReason] = useState('');
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [busy, setBusy] = useState(false);
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!reason.trim()) {
      setNotice({ intent: 'error', text: '반려 사유를 입력하세요.' });
      return;
    }
    setBusy(true);
    setNotice(null);
    try {
      await onDone((await post<{ message: string }>('/api/unlock/requests/reject', { id: row.id, reason })).message);
    } catch (err) {
      setNotice({ intent: 'error', text: messageOf(err) });
    } finally {
      setBusy(false);
    }
  };
  return (
    <Modal
      open
      title={`잠금 해제 반려 — ${row.loginId}`}
      onClose={onClose}
      actions={
        <>
          <Button type="submit" form="unlock-reject" loading={busy} variant="danger">
            반려
          </Button>
          <Button onClick={onClose}>취소</Button>
        </>
      }
    >
      <form id="unlock-reject" className="flex flex-col gap-4" onSubmit={(e) => void submit(e)} noValidate>
        <Notice value={notice} />
        <Textarea
          label="반려 사유"
          description="200자 이하. 처리 내역에 남습니다"
          required
          value={reason}
          onChange={(e) => setReason(e.currentTarget.value)}
          maxLength={200}
          rows={2}
          data-autofocus=""
        />
      </form>
    </Modal>
  );
}

/** 승인 · 반려 팝업 — 승인은 등급(기본 사용자), 반려는 사유. 둘 다 본인 비밀번호를 다시 묻는다 (docs/07. 개인정보 처리.md §4-12-1) */
function SignupDecision({
  decision,
  onClose,
  onDone,
}: {
  decision: Decision;
  onClose: () => void;
  onDone: (text: string, issued?: { loginId: string; tempPassword: string }) => Promise<void>;
}) {
  const { row, approve } = decision;
  const [role, setRole] = useState('USER');
  const [reason, setReason] = useState('');
  const [sameIp, setSameIp] = useState(false);
  const [password, setPassword] = useState('');
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [busy, setBusy] = useState(false);
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!approve && !reason.trim()) {
      setNotice({ intent: 'error', text: '반려 사유를 입력하세요.' });
      return;
    }
    if (!password) {
      setNotice({ intent: 'error', text: '비밀번호를 입력하세요.' });
      return;
    }
    setBusy(true);
    setNotice(null);
    try {
      if (approve) {
        const path = '/api/signup/requests/approve';
        const r = await post<{ message: string; loginId: string; tempPassword: string }>(path, { id: row.id, role, sealed: await sealFor(path, { password }) });
        await onDone(r.message, { loginId: r.loginId, tempPassword: r.tempPassword });
      } else {
        const path = '/api/signup/requests/reject';
        const r = await post<{ message: string }>(path, { id: row.id, reason, sameIp, sealed: await sealFor(path, { password }) });
        await onDone(r.message);
      }
    } catch (err) {
      setPassword('');
      setNotice({ intent: 'error', text: messageOf(err) });
    } finally {
      setBusy(false);
    }
  };
  return (
    <Modal
      open
      title={approve ? `가입 승인 — ${row.loginId}` : `가입 반려 — ${row.loginId}`}
      onClose={onClose}
      actions={
        <>
          <Button type="submit" form="signup-decision" loading={busy} variant={approve ? 'primary' : 'danger'}>
            {approve ? '승인' : '반려'}
          </Button>
          <Button onClick={onClose}>취소</Button>
        </>
      }
    >
      <form id="signup-decision" className="flex flex-col gap-4" onSubmit={(e) => void submit(e)} noValidate>
        <p className="text-body-sm text-ink">
          {row.name} · 사번 {row.employeeNo} · 부서 {row.deptCode}
        </p>
        <Notice value={notice} />
        {approve ? (
          <Select label="등급" value={role} onChange={(e) => setRole(e.currentTarget.value)} data={lowerRoles('PRIMARY_OWNER').map((r) => ({ value: r, label: roleLabel(r) }))} />
        ) : (
          <Textarea
            label="반려 사유"
            description="200자 이하. 처리 내역에 남습니다"
            required
            value={reason}
            onChange={(e) => setReason(e.currentTarget.value)}
            maxLength={200}
            rows={2}
            data-autofocus=""
          />
        )}
        {!approve && <Checkbox label={`같은 IP(${row.requestedIp})의 다른 대기 요청도 함께 반려합니다`} checked={sameIp} onCheckedChange={setSameIp} />}
        <PasswordField
          label="본인 비밀번호"
          description="본인 확인을 위해 입력하세요"
          required
          value={password}
          onChange={(e) => setPassword(e.currentTarget.value)}
          autoComplete="current-password"
        />
      </form>
    </Modal>
  );
}

export function ApprovalPage() {
  const { dashboard: d, reload } = useShell();
  const [notice, setNotice] = useState<NoticeValue>(null);
  // 승인 · 반려 앞의 비밀번호 확인 (docs/07. 개인정보 처리.md §4-12-1)
  const [askPassword, passwordDialog] = usePasswordAction();

  // 들어올 때마다 새로 받는다 — 다른 곳에서 처리됐을 수 있다
  useEffect(() => {
    void reload();
  }, [reload]);

  if (!canSee.approve(d.me.role)) return <Notice value={{ intent: 'error', text: '권한이 없습니다.' }} />;

  const onDecide = (id: string, approve: boolean) =>
    askPassword({
      title: approve ? '승인' : '반려',
      text: `${id}번 요청을 ${approve ? '승인' : '반려'}합니다. 본인 확인을 위해 비밀번호를 입력하세요.`,
      confirm: approve ? '승인' : '반려',
      run: async (password) => {
        setNotice({ intent: 'success', text: await decide(id, approve, password) });
        await reload();
      },
    });

  return (
    <Page>
      <PageTitle>결재</PageTitle>
      {passwordDialog}
      <Notice value={notice} />
      {d.me.role === 'PRIMARY_OWNER' && <SignupRequests setNotice={setNotice} onChanged={reload} />}
      {isOwner(d.me.role) && <UnlockRequests setNotice={setNotice} onChanged={reload} />}
      {isOwner(d.me.role) && <IpRequests me={d.me.loginId} setNotice={setNotice} onChanged={reload} />}
      <ApprovalSections d={d} onDecide={(id, a) => void onDecide(id, a)} />
    </Page>
  );
}
