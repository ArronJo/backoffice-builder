'use client';
// 사용자관리 — owner 이상 (docs/06. 사용자 관리.md · docs/05. 계정 그룹.md §3, API.md §5)
import { PersonAdd20Regular, Search20Regular } from '@fluentui/react-icons';
import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { Code, DbIpSource, FilterBar, RowAction } from './adminParts';
import { messageOf, post, type PageOf, type PageSize } from './api';
import { formatTime, isOwner, lowerRoles, roleLabel, ROLES } from './labels';
import { useShell } from './shell';
import {
  Button,
  Checkbox,
  ConfirmDialog,
  EmptyRow,
  LoginWhen,
  Notice,
  Page,
  PageTitle,
  Pager,
  Popup,
  SearchField,
  Select,
  SortTh,
  StatusDot,
  Table,
  TableWrap,
  Tag,
  Td,
  TextField,
  TextLink,
  Th,
  type LoginTrace,
  type NoticeValue,
  type Sort,
  type StatusTone,
} from './ui';

type Login = LoginTrace;

/** 계정 목록의 칸 (docs/06. 사용자 관리.md §4-4) — 이름은 서버가 가려서 준다 */
type UserRow = {
  loginId: string;
  name: string;
  employeeNo: string;
  deptCode: string;
  role: string;
  roleValid: boolean;
  status: string;
  lockedReason: string | null;
  online: boolean;
  passwordChangedAt: string;
  passwordExpiring: boolean;
  createdAt: string;
  createdBy: string;
  login: Login | null;
  login2: Login | null;
  /** 잠기지 않았고 30일 넘게 로그인하지 않은 날수 — 아니면 null */
  inactiveDays: number | null;
  /** 최근 로그인 IP 가 지금 차단 목록에 있다 */
  ipBlocked: boolean;
  /** backoffice 에 없는 ID 로 5회 실패해 막힌 줄 — 계정이 아니다 (docs/06. 사용자 관리.md §1-3) */
  unknown: boolean;
  failedCount: number | string | null;
  blockedAt: string | null;
};

type Issued = { account: UserRow; tempPassword: string };

const STATES = [
  { value: '', label: '전체' },
  { value: 'LOCKED', label: '잠김' },
  { value: 'ISSUED', label: '임시 비밀번호 발급' },
  { value: 'ONLINE', label: '접속 중' },
  { value: 'EXPIRING', label: '비밀번호 만료 임박' },
  { value: 'INACTIVE', label: '장기 미사용 (30일 이상)' },
  { value: 'IP_BLOCKED', label: 'IP 차단' },
  { value: 'UNKNOWN_BLOCKED', label: '로그인 막힌 ID (없는 ID)' },
];

/** 정렬되는 칸 — 서버 UsersController.SORTS 와 같은 이름 (docs/06. 사용자 관리.md §4-9-1) */
const SORT_LABELS = {
  loginId: 'ID',
  employeeNo: '사번',
  deptCode: '부서 코드',
  role: '등급',
  state: '계정 상태',
  passwordChangedAt: '비밀번호 변경일',
  createdAt: '만든 날 · 만든 사람',
  login: '최근 로그인',
  login2: '그 전 로그인',
} as const;

/** 처음 정렬 — 계정 상태 오름차순: 정상 → 임시 비밀번호 발급 → 장기 미사용 → IP 차단 → 잠김 (docs/06. 사용자 관리.md §4-9-1, 사용자 결정 2026-11-26) */
const DEFAULT_SORT: Sort = { key: 'state', dir: 'asc' };

/** 잠김 사유 → 글자 (docs/06. 사용자 관리.md §2-1) */
export function lockOf(reason: string): string {
  return reason === 'DORMANT' ? '장기 미사용' : reason === 'FAILED' ? '5회 실패' : reason === 'ADMIN' ? '관리자가 차단' : reason;
}

/**
 * 계정 상태 — 잠김 · 장기 미사용 · IP 차단 · 발급 · 접속 중을 한 칸에 모아 바로 식별한다 (docs/06. 사용자 관리.md §2-1-1).
 * Atlas 상태 점: 위험(잠김 · 막힘 · IP 차단) · 주의(장기 미사용 · 임시 비밀번호) · 성공(접속 중) · 중립(정상). 뜻은 글자가 전한다
 */
function StateBadges({ u }: { u: UserRow }) {
  if (u.unknown)
    return (
      <div className="flex flex-nowrap items-center gap-3">
        <StatusDot tone="negative">로그인 막힘</StatusDot>
        <StatusDot tone="neutral">{`없는 ID · ${String(u.failedCount)}회 실패`}</StatusDot>
      </div>
    );
  const states: { key: string; text: string; tone: StatusTone }[] = [];
  if (u.lockedReason) states.push({ key: 'lock', text: `잠김 · ${lockOf(u.lockedReason)}`, tone: 'negative' });
  if (u.inactiveDays !== null) states.push({ key: 'inactive', text: `장기 미사용 ${u.inactiveDays}일`, tone: 'warning' });
  if (u.ipBlocked) states.push({ key: 'ip', text: 'IP 차단', tone: 'negative' });
  states.push(u.status === 'ISSUED' ? { key: 'status', text: '임시 비밀번호 발급', tone: 'warning' } : { key: 'status', text: '정상', tone: 'neutral' });
  if (u.online) states.push({ key: 'online', text: '접속 중', tone: 'positive' });
  return (
    <div className="flex flex-nowrap items-center gap-3">
      {states.map((b) => (
        <StatusDot key={b.key} tone={b.tone}>
          {b.text}
        </StatusDot>
      ))}
    </div>
  );
}

export function UsersPage() {
  const { dashboard } = useShell();
  const me = dashboard.me;
  const [q, setQ] = useState('');
  const [deptCode, setDeptCode] = useState('');
  const [role, setRole] = useState('');
  const [state, setState] = useState('');
  const [overseas, setOverseas] = useState(false);
  const [page, setPage] = useState(1);
  const [size, setSize] = useState<PageSize>('10');
  const [data, setData] = useState<PageOf<UserRow> | null>(null);
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [target, setTarget] = useState<UserRow | null>(null);
  const [creating, setCreating] = useState(false);
  const [issued, setIssued] = useState<Issued | null>(null);
  const [sort, setSort] = useState<Sort>(DEFAULT_SORT);
  const [quick, setQuick] = useState<Quick | null>(null);
  const [quickBusy, setQuickBusy] = useState(false);

  const load = useCallback(async (p: number, sz: PageSize, filter: { q: string; deptCode: string; role: string; state: string; overseas: boolean }, by: Sort = DEFAULT_SORT) => {
    try {
      setData(await post<PageOf<UserRow>>('/api/users/list', { ...filter, sort: by.key, dir: by.dir, page: String(p), size: sz }));
    } catch (e) {
      setNotice({ intent: 'error', text: messageOf(e) });
    }
  }, []);

  // 대시보드 바로가기의 골라 보기 (예: ?state=LOCKED)
  useEffect(() => {
    const initial = new URLSearchParams(window.location.search).get('state') ?? '';
    const st = STATES.some((x) => x.value === initial) ? initial : '';
    setState(st);
    void load(1, '10', { q: '', deptCode: '', role: '', state: st, overseas: false }, DEFAULT_SORT);
  }, [load]);

  if (!isOwner(me.role)) return <Notice value={{ intent: 'error', text: '권한이 없습니다.' }} />;

  const filter = { q, deptCode, role, state, overseas };
  const search = (e: FormEvent) => {
    e.preventDefault();
    setPage(1);
    void load(1, size, filter, sort);
  };
  const refresh = () => void load(page, size, filter, sort);
  // 정렬을 바꾸면 첫 쪽부터 — 서버가 걸러 낸 전체를 정렬한다
  const sortBy = (next: Sort) => {
    setSort(next);
    setPage(1);
    void load(1, size, filter, next);
  };
  const th = (key: keyof typeof SORT_LABELS) => <SortTh label={new Map(Object.entries(SORT_LABELS)).get(key) ?? key} sortKey={key} sort={sort} onSort={sortBy} />;

  return (
    <Page>
      <PageTitle>사용자관리</PageTitle>
      <Notice value={notice} />
      <FilterBar onSubmit={search} label="계정 찾기">
        <SearchField label="ID · 이름 · 사번" value={q} onChange={(e) => setQ(e.currentTarget.value)} onClear={() => setQ('')} className="w-56" />
        <TextField label="부서 코드" value={deptCode} onChange={(e) => setDeptCode(e.currentTarget.value)} className="w-36" />
        <Select
          label="등급"
          value={role}
          onChange={(e) => setRole(e.currentTarget.value)}
          data={[{ value: '', label: '전체' }, ...ROLES.map((r) => ({ value: r, label: roleLabel(r) }))]}
          className="w-40"
        />
        <Select label="상태" value={state} onChange={(e) => setState(e.currentTarget.value)} data={STATES} className="w-52" />
        <Checkbox label="해외 접속 (최근 두 번 로그인 중 한국이 아닌 나라)" checked={overseas} onCheckedChange={setOverseas} className="mb-2" />
        <Button type="submit" variant="primary" leftIcon={<Search20Regular aria-hidden="true" />}>
          찾기
        </Button>
        <Button leftIcon={<PersonAdd20Regular aria-hidden="true" />} onClick={() => setCreating(true)} className="ml-auto">
          계정 만들기
        </Button>
      </FilterBar>

      {data && (
        <>
          <DbIpSource title="IP별 나라 정보 확인하기" />
          <div className="flex flex-col gap-4">
            <TableWrap>
              <Table aria-label="계정 목록">
                <thead>
                  <tr>
                    <Th>관리</Th>
                    {th('loginId')}
                    <Th>이름</Th>
                    {th('employeeNo')}
                    {th('deptCode')}
                    {th('role')}
                    {th('state')}
                    {th('passwordChangedAt')}
                    {th('createdAt')}
                    {th('login')}
                    {th('login2')}
                  </tr>
                </thead>
                <tbody>
                  {data.items.length === 0 && <EmptyRow colSpan={11}>조건에 맞는 계정이 없습니다.</EmptyRow>}
                  {data.items.map((u) => (
                    // 장기 미사용으로 잠긴 줄 — 옅은 주의 바탕으로 목록에서 바로 보이게
                    <tr key={u.loginId} className={u.lockedReason === 'DORMANT' ? 'bg-warning/10' : undefined}>
                      <Td>
                        <ManageCell
                          u={u}
                          canManage={u.loginId !== me.loginId && (lowerRoles(me.role) as string[]).includes(u.role)}
                          onManage={() => setTarget(u)}
                          onQuick={setQuick}
                        />
                      </Td>
                      <Td className="font-medium">{u.loginId}</Td>
                      <Td>{u.unknown ? '-' : u.name}</Td>
                      <Td className="tabular-nums">{u.unknown ? '-' : u.employeeNo}</Td>
                      <Td>{u.unknown ? '-' : <Code>{u.deptCode}</Code>}</Td>
                      <Td>
                        {u.unknown ? '-' : <Tag tone="outline">{roleLabel(u.role)}</Tag>}
                        {u.roleValid ? '' : <span className="ml-1.5 text-micro text-negative">(권한 풀림 — 사번 · 부서 코드가 바뀜)</span>}
                      </Td>
                      <Td>
                        <StateBadges u={u} />
                      </Td>
                      <Td className="tabular-nums">
                        {u.unknown ? '-' : formatTime(u.passwordChangedAt)}
                        {u.passwordExpiring ? <span className="text-warning"> (만료 임박)</span> : ''}
                      </Td>
                      <Td className="tabular-nums">{u.unknown ? `막힌 시각 ${formatTime(u.blockedAt ?? '')}` : `${formatTime(u.createdAt)} · ${u.createdBy}`}</Td>
                      <Td className="tabular-nums">
                        <LoginWhen l={u.login} />
                      </Td>
                      <Td className="tabular-nums">
                        <LoginWhen l={u.login2} />
                      </Td>
                    </tr>
                  ))}
                </tbody>
              </Table>
            </TableWrap>
            <Pager
              label="계정 목록"
              page={Number(data.page)}
              size={size}
              total={Number(data.total)}
              onChange={(p, sz) => {
                setPage(p);
                setSize(sz);
                void load(p, sz, filter, sort);
              }}
            />
          </div>
        </>
      )}

      <ConfirmDialog
        open={quick !== null}
        title={quick?.kind === 'unblock' ? '로그인 막힘 풀기' : '잠금 해제'}
        confirmText={quick?.kind === 'unblock' ? '풀기' : '잠금 해제'}
        busy={quickBusy}
        onCancel={() => setQuick(null)}
        onConfirm={() => {
          if (!quick) return;
          const { kind, loginId } = quick;
          setQuickBusy(true);
          void post(kind === 'unblock' ? '/api/users/blocked/unblock' : '/api/users/unlock', { loginId })
            .then(() => {
              setNotice({ intent: 'success', text: kind === 'unblock' ? `${loginId} 의 로그인 막힘을 풀었습니다.` : `${loginId} 의 잠금을 풀었습니다.` });
              refresh();
            })
            .catch((e: unknown) => setNotice({ intent: 'error', text: messageOf(e) }))
            .finally(() => {
              setQuickBusy(false);
              setQuick(null);
            });
        }}
      >
        {quick?.kind === 'unblock' ? `${quick.loginId} 의 로그인 막힘을 풉니까? 이 ID 는 backoffice 에 없는 ID 입니다.` : `${quick?.loginId ?? ''} 의 잠금을 풉니까?`}
      </ConfirmDialog>

      {target && (
        <ManageDialog
          user={target}
          myRole={me.role}
          onClose={() => setTarget(null)}
          onDone={(text, temp) => {
            setTarget(null);
            if (temp) setIssued(temp);
            setNotice({ intent: 'success', text });
            refresh();
          }}
        />
      )}
      {creating && (
        <CreateDialog
          myRole={me.role}
          onClose={() => setCreating(false)}
          onDone={(r) => {
            setCreating(false);
            setIssued(r);
            refresh();
          }}
        />
      )}
      <Popup
        opened={issued !== null}
        title="임시 비밀번호"
        onClose={() => setIssued(null)}
        actions={
          <Button variant="primary" onClick={() => setIssued(null)}>
            확인
          </Button>
        }
      >
        <div className="flex flex-col gap-4">
          <p>
            {issued?.account.loginId} 의 임시 비밀번호입니다. <strong className="font-semibold">지금 한 번만</strong> 보입니다. 24시간 안에 첫 로그인해 바꿔야 합니다.
          </p>
          <pre className="rounded-control border border-rule bg-field px-4 py-3 font-mono text-body break-all whitespace-pre-wrap text-ink select-all">{issued?.tempPassword}</pre>
        </div>
      </Popup>
    </Page>
  );
}

/** 관리 칸에서 바로 하는 일 — 잠금 해제 · 로그인 막힘 풀기 */
type Quick = { kind: 'unlock' | 'unblock'; loginId: string };

/** 관리 칸 — 맨 왼쪽. 잠긴 계정은 '잠금 해제', 막힌 ID 는 '풀기' 를 바로 두고, 나머지는 '관리' 팝업으로 (docs/06. 사용자 관리.md §2-1-1) */
function ManageCell({ u, canManage, onManage, onQuick }: { u: UserRow; canManage: boolean; onManage: () => void; onQuick: (q: Quick) => void }) {
  if (u.unknown)
    return (
      <Button size="sm" onClick={() => onQuick({ kind: 'unblock', loginId: u.loginId })} aria-label={`${u.loginId} 로그인 막힘 풀기`}>
        풀기
      </Button>
    );
  if (!canManage) return null;
  return (
    <div className="flex flex-nowrap items-center gap-1">
      <RowAction onClick={onManage} label={`${u.loginId} 관리`}>
        관리
      </RowAction>
      {u.lockedReason && (
        <Button size="sm" onClick={() => onQuick({ kind: 'unlock', loginId: u.loginId })} aria-label={`${u.loginId} 잠금 해제`}>
          잠금 해제
        </Button>
      )}
    </div>
  );
}

type Action = 'role' | 'lock' | 'unlock' | 'reset' | 'terminate' | 'delete';

/** 계정 하나 관리 — 등급 변경 · 잠금 · 잠금 해제 · 비밀번호 초기화 · 강제 종료 · 삭제 */
function ManageDialog({ user, myRole, onClose, onDone }: { user: UserRow; myRole: string | null; onClose: () => void; onDone: (text: string, issued?: Issued) => void }) {
  const [newRole, setNewRole] = useState(user.role);
  const [confirm, setConfirm] = useState<Action | null>(null);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<NoticeValue>(null);

  const run = async (a: Action) => {
    setBusy(true);
    try {
      const body = { loginId: user.loginId };
      switch (a) {
        case 'role':
          await post('/api/users/role', { ...body, role: newRole });
          onDone(`${user.loginId} 의 등급을 ${roleLabel(newRole)}(으)로 바꿨습니다. 그 사람의 접속은 끊겼습니다.`);
          break;
        case 'lock':
          await post('/api/users/lock', body);
          onDone(`${user.loginId} 을(를) 잠갔습니다.`);
          break;
        case 'unlock':
          await post('/api/users/unlock', body);
          onDone(`${user.loginId} 의 잠금을 풀었습니다.`);
          break;
        case 'reset':
          onDone(`${user.loginId} 의 비밀번호를 초기화했습니다.`, await post<Issued>('/api/users/reset-password', body));
          break;
        case 'terminate':
          await post('/api/users/terminate', body);
          onDone(`${user.loginId} 의 접속을 종료했습니다.`);
          break;
        case 'delete':
          await post('/api/users/delete', body);
          onDone(`${user.loginId} 을(를) 삭제했습니다.`);
          break;
      }
    } catch (e) {
      setNotice({ intent: 'error', text: messageOf(e) });
      setConfirm(null);
    } finally {
      setBusy(false);
    }
  };

  const confirmText = (a: Action): string => {
    switch (a) {
      case 'role':
        return `${user.loginId} 의 등급을 ${roleLabel(newRole)}(으)로 바꿉니까? 그 사람의 접속은 끊깁니다.`;
      case 'lock':
        return `${user.loginId} 을(를) 잠급니까? 그 사람의 접속은 끊깁니다.`;
      case 'unlock':
        return `${user.loginId} 의 잠금을 풉니까?`;
      case 'reset':
        return `${user.loginId} 의 비밀번호를 초기화합니까? 임시 비밀번호를 새로 발급하고 그 사람의 접속은 끊깁니다.`;
      case 'terminate':
        return `${user.loginId} 의 접속을 종료합니까?`;
      case 'delete':
        return `${user.loginId} 을(를) 삭제합니까? 되돌릴 수 없습니다.`;
    }
  };

  return (
    <>
      <Popup opened={confirm === null} title={`${user.loginId} 관리`} onClose={onClose} actions={<Button onClick={onClose}>닫기</Button>}>
        <div className="flex flex-col gap-4">
          <Notice value={notice} />
          <div className="flex flex-wrap items-end gap-2">
            <Select
              label="등급"
              value={newRole}
              onChange={(e) => setNewRole(e.currentTarget.value)}
              data={lowerRoles(myRole).map((r) => ({ value: r, label: roleLabel(r) }))}
              className="min-w-40 flex-1"
            />
            <Button onClick={() => setConfirm('role')} disabled={newRole === user.role}>
              등급 바꾸기
            </Button>
          </div>
          <RoleGuideLink />
          <div className="flex flex-wrap items-center gap-2 border-t border-rule pt-4">
            {user.lockedReason ? <Button onClick={() => setConfirm('unlock')}>잠금 해제</Button> : <Button onClick={() => setConfirm('lock')}>잠그기</Button>}
            <Button onClick={() => setConfirm('reset')}>비밀번호 초기화</Button>
            {user.online && <Button onClick={() => setConfirm('terminate')}>강제 종료</Button>}
            <Button variant="dangerOutline" onClick={() => setConfirm('delete')}>
              삭제
            </Button>
          </div>
        </div>
      </Popup>
      {confirm && (
        <ConfirmDialog open title="확인" confirmText="예" busy={busy} danger={confirm === 'delete'} onConfirm={() => void run(confirm)} onCancel={() => setConfirm(null)}>
          {confirmText(confirm)}
        </ConfirmDialog>
      )}
    </>
  );
}

/** 계정 만들기 — 사번 · 이름 · 부서 코드 · 등급. 임시 비밀번호를 한 번만 보여 준다 (docs/06. 사용자 관리.md §4-1 · docs/04. 비밀번호.md §5) */
function CreateDialog({ myRole, onClose, onDone }: { myRole: string | null; onClose: () => void; onDone: (r: Issued) => void }) {
  const roles = lowerRoles(myRole);
  const [loginId, setLoginId] = useState('');
  const [employeeNo, setEmployeeNo] = useState('');
  const [name, setName] = useState('');
  const [deptCode, setDeptCode] = useState('');
  const [role, setRole] = useState<string>(roles.includes('USER') ? 'USER' : (roles[0] ?? ''));
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [busy, setBusy] = useState(false);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setBusy(true);
    try {
      onDone(await post<Issued>('/api/users/create', { loginId: loginId.trim(), employeeNo: employeeNo.trim(), name: name.trim(), deptCode: deptCode.trim(), role }));
    } catch (err) {
      setNotice({ intent: 'error', text: messageOf(err) });
    } finally {
      setBusy(false);
    }
  };

  return (
    <Popup opened title="계정 만들기" onClose={onClose}>
      <form className="flex flex-col gap-4" onSubmit={(e) => void submit(e)} noValidate>
        <Notice value={notice} />
        <TextField
          label="ID"
          required
          description="영문 · 숫자 5 ~ 20자. admin · test 처럼 쉽게 추측되는 ID 는 쓸 수 없습니다"
          maxLength={20}
          value={loginId}
          onChange={(e) => setLoginId(e.currentTarget.value)}
          data-autofocus=""
        />
        <TextField label="사번" required value={employeeNo} onChange={(e) => setEmployeeNo(e.currentTarget.value)} />
        <TextField label="이름" required value={name} onChange={(e) => setName(e.currentTarget.value)} />
        <TextField label="부서 코드" required value={deptCode} onChange={(e) => setDeptCode(e.currentTarget.value)} />
        <Select
          label="등급"
          description={<RoleGuideLink />}
          required
          value={role}
          onChange={(e) => setRole(e.currentTarget.value)}
          data={roles.map((r) => ({ value: r, label: roleLabel(r) }))}
        />
        {/* 제출 버튼이 양식 안에 있어야 Enter 로도 만든다 — Popup 의 actions 칸 대신 여기에 둔다 */}
        <div className="mt-2 flex flex-wrap justify-end gap-2">
          <Button type="submit" variant="primary" loading={busy}>
            만들기
          </Button>
          <Button onClick={onClose}>취소</Button>
        </div>
      </form>
    </Popup>
  );
}

/** 등급 안내로 가는 링크 — 도움말 화면의 등급 안내 절 (docs/16. 화면.md §1-24-1). 입력 중인 팝업을 지키려고 새 창으로 연다 */
function RoleGuideLink() {
  return (
    <TextLink href="/help#help-roles" external className="text-micro">
      등급별로 할 수 있는 일 보기 (새 창)
    </TextLink>
  );
}
