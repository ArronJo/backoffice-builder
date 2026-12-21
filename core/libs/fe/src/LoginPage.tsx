'use client';
// 로그인 화면 — 생김새는 UI Pattern Atlas 의 login-form 패턴(이름표 위 · 칸 · ink 주 버튼 전체 폭)과 사이트 토큰을 따랐다 (MIT, THIRD_PARTY/ui-pattern-atlas.LICENSE)
// 최초 등록 · 재설정 팝업, 세션 종료 사유 안내, 오픈소스 고지 링크 (docs/16. 화면.md §1 · docs/05. 계정 그룹.md §2 · docs/03. 로그인.md §7)
import { useEffect, useState, type FormEvent } from 'react';
import { ApiError, messageOf, post, sealFor, takeEnded, type Ended, installClickGuard, markJustLoggedIn } from './api';
import { endedMessage, formatTime } from './labels';
import { BrandLogo, BrandName } from './branding';
import { Button, LinkButton, Notice, PasswordInput, PasswordRuleGuide, Popup, sameInput, StatusBadge, Textarea, TextField, TextLink, type NoticeValue } from './ui';

type LoginResult = { loginId: string; role: string; mustChangePassword: boolean };
type Mode = 'REGISTER' | 'RESET' | null;

/** 서버 상태 (docs/16. 화면.md §1-12) — DOWN 은 응답이 없거나 알아볼 수 없는 응답 */
type Health = 'CHECKING' | 'UP' | 'RESTRICTED' | 'DB_DOWN' | 'RESTART_NEEDED' | 'DOWN';

const HEALTH = new Map<Health, { tone: 'success' | 'danger' | 'warning' | 'informative'; label: string; text: string }>([
  ['CHECKING', { tone: 'informative', label: '확인 중', text: '서버 상태를 확인하고 있습니다.' }],
  ['UP', { tone: 'success', label: '접속 가능', text: '로그인할 수 있습니다.' }],
  ['RESTRICTED', { tone: 'warning', label: '접속 제한', text: 'owner 이상만 로그인할 수 있습니다.' }],
  ['DB_DOWN', { tone: 'danger', label: '오류', text: '서버가 데이터베이스에 연결하지 못했습니다. 서버 관리자에게 알리세요.' }],
  ['RESTART_NEEDED', { tone: 'warning', label: '다시 기동 필요', text: '서버 파일이 바뀌었습니다. 서버를 다시 기동해야 로그인할 수 있습니다. 서버 관리자에게 알리세요.' }],
  ['DOWN', { tone: 'danger', label: '응답 없음', text: '서버에 연결할 수 없습니다. 잠시 뒤 다시 확인하시거나 서버 관리자에게 알리세요.' }],
]);

async function checkHealth(onRestricted: (text: string | null) => void, onSignup: (open: boolean) => void): Promise<Health> {
  try {
    const r = await post<{ status?: string; access?: string; title?: string; message?: string; signup?: boolean }>('/api/health');
    // 회원 가입 — 시스템 설정에서 켰을 때만 버튼을 보인다 (docs/16. 화면.md §1-38)
    onSignup(r.signup === true);
    // 서버가 살아 있어도 로그인을 받지 않을 수 있다 — 응답과 로그인 가능 여부를 나눈다 (docs/22. 공지사항.md §5-5)
    if (r.status === 'UP' && r.access === 'BO_BLOCKED') {
      onRestricted([r.title, r.message].filter(Boolean).join(' — '));
      return 'RESTRICTED';
    }
    onRestricted(null);
    return r.status === 'UP' || r.status === 'DB_DOWN' || r.status === 'RESTART_NEEDED' ? r.status : 'DOWN';
  } catch {
    return 'DOWN';
  }
}

/** 로그인 화면 — 끊긴 이유는 탭 저장소로 넘겨받아 한 번 보여 준다 (주소에 싣지 않는다, api.ts 의 goLogin) */
export function LoginPage() {
  useEffect(installClickGuard, []);
  const [loginId, setLoginId] = useState('');
  const [password, setPassword] = useState('');
  const [busy, setBusy] = useState(false);
  const [signup, setSignup] = useState(false);
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [mode, setMode] = useState<Mode>(null);
  const [ended, setEnded] = useState<Ended | null>(null);
  const [health, setHealth] = useState<Health>('CHECKING');
  const [restricted, setRestricted] = useState<string | null>(null);
  const [signupOpen, setSignupOpen] = useState(false);
  // 잠긴 계정 — 로그인이 ACCOUNT_LOCKED 로 끝난 ID. 잠금 해제 요청 버튼을 보인다 (docs/03. 로그인.md §2-8-1)
  const [lockedId, setLockedId] = useState<string | null>(null);
  const [unlock, setUnlock] = useState(false);
  const recheck = () => {
    setHealth('CHECKING');
    void checkHealth(setRestricted, setSignupOpen).then(setHealth);
  };

  // 서버 상태 — 화면을 열 때 한 번, "다시 확인" 과 서버 오류가 난 뒤에 다시 (docs/16. 화면.md §1-12)
  useEffect(() => {
    void checkHealth(setRestricted, setSignupOpen).then(setHealth);
  }, []);

  // 저장소는 브라우저에만 있다 — 그린 뒤에 읽는다. 개발 모드의 두 번 실행에도 처음 읽은 값을 지운 null 로 덮지 않는다
  useEffect(() => {
    const e = takeEnded();
    if (e) setEnded(e);
  }, []);

  // 세션이 끊겨서 왔으면 이유를 안내한다 (docs/16. 화면.md §1-3). 다른 곳에서 로그인했으면 그 시각 · IP 도 (docs/03. 로그인.md §6-20)
  const endedText = ended
    ? ended.reason === 'OTHER_LOGIN' && (ended.at || ended.ip)
      ? `${endedMessage(ended.reason)} (새 로그인 시각 ${formatTime(ended.at)} · 접속 IP ${ended.ip ?? '-'})`
      : endedMessage(ended.reason)
    : null;

  // primary-owner 가 없거나 재설정 대기면 등록 팝업 (docs/16. 화면.md §1-1)
  useEffect(() => {
    post<{ mode: Mode }>('/api/auth/registration/status')
      .then((r) => setMode(r.mode ?? null))
      .catch(() => setMode(null));
  }, []);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setNotice(null);
    setLockedId(null);
    if (!loginId.trim() || !password) {
      setNotice({ intent: 'error', text: 'ID 와 비밀번호를 입력하세요.' });
      return;
    }
    setBusy(true);
    try {
      const sealed = await sealFor('/api/auth/login', { password });
      const r = await post<LoginResult>('/api/auth/login', { loginId: loginId.trim(), sealed });
      setPassword('');
      markJustLoggedIn();
      // 비밀번호를 바꿔야 하면 변경 화면만, 감사인은 감사 로그가 첫 화면 (docs/16. 화면.md §1-4 · §2-3)
      window.location.assign(r.mustChangePassword ? '/password' : r.role === 'AUDITOR' ? '/audit' : '/');
    } catch (err) {
      setPassword('');
      setNotice({ intent: 'error', text: messageOf(err) });
      if (err instanceof ApiError && err.code === 'ACCOUNT_LOCKED') setLockedId(loginId.trim());
      setBusy(false);
      if (!(err instanceof ApiError) || err.code === 'ERROR') recheck();
    }
  };

  return (
    // 왼쪽 소개 판 4 : 오른쪽 로그인 판 6 (사용자 요청 2026-11-18). 좁은 화면에서는 소개 판을 위로 줄인다
    <main className="grid min-h-dvh grid-cols-1 grid-rows-[auto_1fr] bg-paper text-ink md:grid-cols-[minmax(0,4fr)_minmax(0,6fr)] md:grid-rows-1">
      {/* 소개 판 — ink 바탕 단색. 다크에서는 field 바탕(밝은 판이 눈부시지 않게) */}
      <section className="flex flex-col justify-between gap-6 bg-ink px-6 py-7 text-paper md:p-12 dark:border-r dark:border-rule dark:bg-field dark:text-ink" aria-label="소개">
        <span className="inline-flex items-center gap-2 text-lead font-semibold">
          <BrandLogo markClass="block size-7 shrink-0" logoClass="block h-7 w-auto max-w-40 shrink-0 object-contain" />
          <BrandName />
        </span>
        <div className="max-md:hidden">
          <p className="text-title font-semibold">
            업무 관리
            <br />
            백오피스
          </p>
          <ul className="mt-5 flex flex-col gap-2.5 text-body-sm text-paper/70 dark:text-graphite">
            {['허용된 IP 에서만 접속할 수 있습니다', '모든 조회 · 변경은 감사 로그에 남습니다', '개인정보는 가려서 보여 주고, 원문 보기는 권한이 필요합니다'].map((t) => (
              <li key={t} className="flex gap-2.5">
                <span aria-hidden="true" className="mt-2.5 size-1.5 shrink-0 rounded-full bg-marker" />
                {t}
              </li>
            ))}
          </ul>
        </div>
        <span className="text-micro text-paper/60 max-md:hidden dark:text-graphite">인가된 사용자만 이용할 수 있습니다.</span>
      </section>
      <div className="flex items-center justify-center px-4 py-10 sm:px-6">
        <form className="flex w-full max-w-sm flex-col gap-4" onSubmit={(e) => void submit(e)} noValidate aria-labelledby="login-title">
          <div className="flex flex-col gap-1">
            <h1 id="login-title" className="text-title font-semibold text-ink">
              로그인
            </h1>
            <p className="text-body-sm text-graphite">ID 와 비밀번호를 입력하세요.</p>
          </div>
          <ServerStatus health={health} restricted={restricted} onRecheck={recheck} />
          {endedText && !notice && <Notice value={{ intent: 'warning', text: endedText }} />}
          <Notice value={notice} />
          {lockedId && (
            <LinkButton onClick={() => setUnlock(true)} className="self-start">
              잠금 해제 요청
            </LinkButton>
          )}
          <TextField label="ID" required value={loginId} onChange={(e) => setLoginId(e.currentTarget.value)} autoComplete="username" />
          <PasswordInput label="비밀번호" required value={password} onChange={(e) => setPassword(e.currentTarget.value)} autoComplete="current-password" />
          <Button variant="primary" type="submit" fullWidth disabled={busy} className="mt-2">
            {busy ? '확인 중' : '로그인'}
          </Button>
          <div className="flex flex-wrap items-center justify-between gap-2 border-t border-rule pt-4">
            {/* 계정이 없는 사람 — 가입을 요청하고 primary-owner 가 승인한다 (docs/06. 사용자 관리.md §5) */}
            {signupOpen ? <LinkButton onClick={() => setSignup(true)}>계정이 없으신가요? 회원 가입</LinkButton> : <span />}
            <TextLink href="/oss" className="text-caption">
              오픈소스 고지
            </TextLink>
          </div>
        </form>
      </div>
      <SignupDialog
        opened={signup}
        onClose={() => setSignup(false)}
        onDone={(text) => {
          setSignup(false);
          setNotice({ intent: 'success', text });
        }}
      />
      {lockedId && (
        <UnlockDialog
          opened={unlock}
          loginId={lockedId}
          onClose={() => setUnlock(false)}
          onDone={(text) => {
            setUnlock(false);
            setLockedId(null);
            setNotice({ intent: 'success', text });
          }}
        />
      )}
      {mode && (
        <RegistrationDialog
          mode={mode}
          onDone={(text) => {
            setMode(null);
            setNotice({ intent: 'success', text });
          }}
        />
      )}
    </main>
  );
}

/**
 * 가입 요청 팝업 — 로그인 없이 요청을 남긴다. 비밀번호는 받지 않는다: 승인되면 관리자가 임시 비밀번호를 알려 준다 (docs/06. 사용자 관리.md §5).
 * 결과 문구는 ID 가 이미 있든 없든 같다 — 서버가 정한다
 */
function SignupDialog({ opened, onClose, onDone }: { opened: boolean; onClose: () => void; onDone: (text: string) => void }) {
  const [loginId, setLoginId] = useState('');
  const [name, setName] = useState('');
  const [employeeNo, setEmployeeNo] = useState('');
  const [deptCode, setDeptCode] = useState('');
  const [reason, setReason] = useState('');
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [busy, setBusy] = useState(false);
  const reset = () => {
    setLoginId('');
    setName('');
    setEmployeeNo('');
    setDeptCode('');
    setReason('');
    setNotice(null);
  };
  const close = () => {
    reset();
    onClose();
  };
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!loginId.trim() || !name.trim() || !employeeNo.trim() || !deptCode.trim() || !reason.trim()) {
      setNotice({ intent: 'error', text: 'ID · 이름 · 사번 · 부서 코드 · 요청 사유를 모두 입력하세요.' });
      return;
    }
    setBusy(true);
    setNotice(null);
    try {
      // 사번 · 이름 · 부서 코드 · 요청 사유는 봉투(ML-KEM-1024 + AES-256-GCM)에 넣는다. ID 는 로그인처럼 밖에 둔다 (docs/06. 사용자 관리.md §5-8)
      const sealed = await sealFor('/api/auth/signup', { employeeNo, name, deptCode, reason });
      const r = await post<{ message: string }>('/api/auth/signup', { loginId, sealed });
      reset();
      onDone(r.message);
    } catch (err) {
      setNotice({ intent: 'error', text: messageOf(err) });
    } finally {
      setBusy(false);
    }
  };
  return (
    <Popup
      opened={opened}
      title="회원 가입"
      onClose={close}
      actions={
        <>
          <Button variant="primary" type="submit" form="signup-form" loading={busy}>
            요청 보내기
          </Button>
          <Button onClick={close}>취소</Button>
        </>
      }
    >
      <form id="signup-form" onSubmit={(e) => void submit(e)} noValidate aria-describedby="signup-guide" className="flex flex-col gap-4">
        <p id="signup-guide" className="text-caption text-graphite">
          primary-owner 가 확인해 승인하면 계정이 만들어집니다. 승인되면 관리자가 임시 비밀번호를 알려 드리고, 처음 로그인하실 때 비밀번호를 바꾸셔야 합니다. 7일 안에 처리되지
          않으면 요청은 만료됩니다.
        </p>
        <Notice value={notice} />
        <TextField
          label="ID"
          description="영문 · 숫자 5 ~ 20자"
          required
          value={loginId}
          onChange={(e) => setLoginId(e.currentTarget.value)}
          autoComplete="username"
          data-autofocus
        />
        <TextField label="이름" required value={name} onChange={(e) => setName(e.currentTarget.value)} autoComplete="name" maxLength={40} />
        <TextField label="사번" required value={employeeNo} onChange={(e) => setEmployeeNo(e.currentTarget.value)} maxLength={20} />
        <TextField label="부서 코드" required value={deptCode} onChange={(e) => setDeptCode(e.currentTarget.value)} maxLength={20} />
        <Textarea label="요청 사유" description="200자 이하" required value={reason} onChange={(e) => setReason(e.currentTarget.value)} maxLength={200} rows={2} />
      </form>
    </Popup>
  );
}

/**
 * 잠금 해제 요청 팝업 — 비밀번호를 봉투에 넣어 보낸다. 결과 문구는 비밀번호가 맞든 틀리든 같다 — 서버가 정한다 (docs/03. 로그인.md §2-8-1).
 * 비밀번호가 맞고 잠긴 계정일 때만 결재 메뉴에 요청이 쌓이고, owner 이상이 승인하면 풀린다
 */
function UnlockDialog({ opened, loginId, onClose, onDone }: { opened: boolean; loginId: string; onClose: () => void; onDone: (text: string) => void }) {
  const [password, setPassword] = useState('');
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [busy, setBusy] = useState(false);
  const close = () => {
    setPassword('');
    setNotice(null);
    onClose();
  };
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!password) {
      setNotice({ intent: 'error', text: '비밀번호를 입력하세요.' });
      return;
    }
    setBusy(true);
    setNotice(null);
    try {
      const sealed = await sealFor('/api/auth/unlock-request', { password });
      const r = await post<{ message: string }>('/api/auth/unlock-request', { loginId, sealed });
      setPassword('');
      onDone(r.message);
    } catch (err) {
      setPassword('');
      setNotice({ intent: 'error', text: messageOf(err) });
    } finally {
      setBusy(false);
    }
  };
  return (
    <Popup
      opened={opened}
      title="잠금 해제 요청"
      onClose={close}
      actions={
        <>
          <Button variant="primary" type="submit" form="unlock-form" loading={busy}>
            요청 보내기
          </Button>
          <Button onClick={close}>취소</Button>
        </>
      }
    >
      <form id="unlock-form" onSubmit={(e) => void submit(e)} noValidate aria-describedby="unlock-guide" className="flex flex-col gap-4">
        <p id="unlock-guide" className="text-caption text-graphite">
          {loginId} 계정의 비밀번호를 입력하세요. 관리자가 확인해 승인하면 잠금이 풀립니다. 7일 안에 처리되지 않으면 요청은 만료됩니다.
        </p>
        <Notice value={notice} />
        <PasswordInput label="비밀번호" required value={password} onChange={(e) => setPassword(e.currentTarget.value)} autoComplete="current-password" data-autofocus />
      </form>
    </Popup>
  );
}

/** 최초 등록 · primary-owner 재설정 팝업 — 임시번호 · 비밀번호는 봉투로 보낸다 (docs/05. 계정 그룹.md §2-4 · §2-9 · §3-2-1) */
function RegistrationDialog({ mode, onDone }: { mode: 'REGISTER' | 'RESET'; onDone: (text: string) => void }) {
  const [code, setCode] = useState('');
  const [loginId, setLoginId] = useState('');
  const [password, setPassword] = useState('');
  const [confirm, setConfirm] = useState('');
  const [employeeNo, setEmployeeNo] = useState('');
  const [name, setName] = useState('');
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [busy, setBusy] = useState(false);
  const register = mode === 'REGISTER';

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setNotice(null);
    // 안내용 — 서버도 같은 것을 본다 (§2-12). 화면 입력 두 칸을 견주는 것이라 시간차 공격 대상이 아니다
    if (!sameInput(password, confirm)) {
      setNotice({ intent: 'error', text: '비밀번호 확인이 일치하지 않습니다.' });
      return;
    }
    setBusy(true);
    try {
      const path = register ? '/api/auth/registration' : '/api/auth/registration/reset';
      const sealed = await sealFor(path, { code: code.trim(), password, confirm });
      const r = await post<{ message: string }>(path, register ? { loginId: loginId.trim(), employeeNo: employeeNo.trim(), name: name.trim(), sealed } : { sealed });
      onDone(r.message || '등록되었습니다. 로그인하세요.');
    } catch (err) {
      setNotice({ intent: 'error', text: messageOf(err) });
    } finally {
      setBusy(false);
    }
  };

  // 닫을 수 없다 — 등록 · 재설정을 마쳐야 로그인할 수 있다 (닫기 버튼 · Esc 없음)
  return (
    <Popup opened title={register ? 'primary-owner 최초 등록' : 'primary-owner 비밀번호 재설정'}>
      <form onSubmit={(e) => void submit(e)} noValidate aria-describedby="registration-guide" className="flex flex-col gap-4">
        <p id="registration-guide" className="text-caption text-graphite">
          서버 로그에 나온 등록용 임시번호(8자리)를 넣으세요. 10분 동안, 모두 합쳐 5회까지 쓸 수 있습니다.
        </p>
        <Notice value={notice} />
        <TextField label="임시번호" required value={code} onChange={(e) => setCode(e.currentTarget.value)} autoComplete="one-time-code" />
        {register && (
          <TextField
            label="ID"
            required
            description="영문 · 숫자 5 ~ 20자. admin · test 처럼 쉽게 추측되는 ID 는 쓸 수 없습니다"
            maxLength={20}
            value={loginId}
            onChange={(e) => setLoginId(e.currentTarget.value)}
            autoComplete="username"
          />
        )}
        <PasswordInput
          label={register ? '비밀번호' : '새 비밀번호'}
          required
          value={password}
          onChange={(e) => setPassword(e.currentTarget.value)}
          autoComplete="new-password"
          aria-describedby="registration-rule"
        />
        <PasswordRuleGuide value={password} id="registration-rule" />
        <PasswordInput label="비밀번호 확인" required value={confirm} onChange={(e) => setConfirm(e.currentTarget.value)} autoComplete="new-password" />
        {register && (
          <>
            <TextField label="사번" required value={employeeNo} onChange={(e) => setEmployeeNo(e.currentTarget.value)} />
            <TextField label="이름" required value={name} onChange={(e) => setName(e.currentTarget.value)} autoComplete="name" />
          </>
        )}
        <div className="flex justify-end">
          <Button variant="primary" type="submit" loading={busy}>
            {register ? '등록' : '재설정'}
          </Button>
        </div>
      </form>
    </Popup>
  );
}

/** 서버 상태 한 줄 — 정상이 아니면 무엇을 해야 하는지까지 (docs/16. 화면.md §1-12) */
function ServerStatus({ health, restricted, onRecheck }: { health: Health; restricted: string | null; onRecheck: () => void }) {
  const h = HEALTH.get(health);
  if (!h) return null;
  return (
    <div className="flex flex-col gap-1 rounded-control border border-rule px-3 py-2 text-caption" role="status" aria-live="polite">
      <span className="flex items-center gap-2 text-graphite">
        접속 상태 <StatusBadge tone={h.tone}>{h.label}</StatusBadge>
        <Button size="sm" variant="quiet" className="ml-auto" onClick={onRecheck} disabled={health === 'CHECKING'}>
          다시 확인
        </Button>
      </span>
      {health !== 'UP' && health !== 'CHECKING' && <span className="text-ink">{health === 'RESTRICTED' && restricted ? restricted : h.text}</span>}
    </div>
  );
}
