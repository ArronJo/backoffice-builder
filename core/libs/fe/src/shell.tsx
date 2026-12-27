'use client';
// 로그인한 뒤의 틀 — 머리글(공통 메뉴 · 개인정보 · 설정) · 왼쪽 업무 메뉴 · 세션 시계 (docs/03. 로그인.md §6 · docs/16. 화면.md §1 · §2)
// 생김새는 UI Pattern Atlas 사이트 틀(src/app/layout/RootLayout.tsx 머리글 · src/pages/catalog/ui/TopicNavigation.tsx 주제 목차)을 따랐다.
// 원본: https://github.com/ydj515/ui-pattern-atlas (커밋 8e896a3) — MIT License, Copyright (c) 2026 ydj515 (THIRD_PARTY/ui-pattern-atlas.LICENSE)
import {
  Board20Regular,
  Globe20Regular,
  Options20Regular,
  Phone20Regular,
  TaskListSquareLtr20Regular,
  ChevronDown16Regular,
  DocumentSearch20Regular,
  Edit16Regular,
  Folder20Regular,
  GlobeShield20Regular,
  Megaphone20Regular,
  PanelLeftContract20Regular,
  PanelLeftExpand20Regular,
  Password20Regular,
  People20Regular,
  QuestionCircle20Regular,
  Settings20Regular,
  ShieldKeyhole20Regular,
  ShieldProhibited20Regular,
  SignOut20Regular,
  Timer16Regular,
  DocumentFolder20Regular,
  ShieldError20Regular,
  PlugDisconnected20Regular,
  ContactCard20Regular,
  DocumentText20Regular,
  PersonAdd20Regular,
  DocumentArrowUp20Regular,
} from '@fluentui/react-icons';
import NextLink from 'next/link';
import { usePathname, useRouter } from 'next/navigation';
import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { goLogin, isRedirected, markAlive, messageOf, onSessionExpiresIn, post, installClickGuard, takeJustLoggedIn } from './api';
import { canSee, formatSeconds, roleLabel } from './labels';
import { isAnimalAvatar, isObjectAvatar, isPrimaryOwnerAvatar, UserAvatar } from './avatars';
import { Button, ConfirmDialog, cx, IconButton, LoginWhen, Notice, Popover, Popup, ProgressBar, Spinner, ThemeToggle, type LoginTrace } from './ui';
import { BrandLogo, BrandName } from './branding';
import { isSystemPath, SYSTEM_MENU, systemHref, systemMenuOf } from './systemMenu';

/** 결재 한 건 (API.md §4) */
export type Approval = {
  id: string;
  kind: string;
  target: string;
  requester: string;
  requesterEmployeeNo: string;
  status: string;
  requestedAt: string;
  decidedAt: string | null;
  expiresAt: string | null;
  longWaiting: boolean;
};

export type MenuView = {
  id: string;
  name: string;
  order: number | string;
  features: string[];
  approval: string[];
  /** 대시보드 카드가 있고 목록 권한이 있다 — 카드는 /api/<id>/dashboard 로 받는다 */
  dashboard?: boolean;
};
/** 대시보드 카드의 순서 · 보이기 (docs/16. 화면.md §2-8) */
export type LayoutItem = { id: string; visible: boolean };

/** 대시보드 응답 — 화면은 이 응답 하나로 메뉴 · 공통 정보를 그린다 (API.md §4) */
export type LoginPoint = { key: string; users: number | string; logins: number | string; totalUsers: number | string; totalLogins: number | string };

export type Dashboard = {
  me: {
    loginId: string;
    role: string | null;
    kind: string;
    mustChangePassword: boolean;
    passwordDaysLeft: number | string | null;
    passwordExpiring: boolean;
    /** 고른 아바타 — 없으면 null */
    avatar: string | null;
  };
  menus: MenuView[];
  /** 저장한 카드 순서 · 보이기 — null 이면 등급별 기본 구성 */
  layout?: LayoutItem[] | null;
  common: {
    loginAt: string | null;
    previousLoginAt: string | null;
    secondPreviousLoginAt: string | null;
    failuresBeforeLogin: number | string;
    sessionRemaining: number | string;
    absoluteRemaining: number | string;
    /** 이번 · 직전 · 전전 로그인 — IP · 브라우저 · OS · 나라 */
    logins?: (LoginTrace | null)[];
    /** 직전 로그인에서 최근 90일의 다른 로그인에 없던 항목(IP · 브라우저 · OS) — 서버가 판정한다 */
    unusual?: string[];
  };
  alerts: { code: string; message: string; raisedAt: string }[];
  counts: {
    locked?: number | string;
    blocked?: number | string;
    online?: number | string;
    ipRequests?: number | string;
    signupRequests?: number | string;
    unlockRequests?: number | string;
  };
  /** 기간별 접속 — owner 이상만. users 는 서로 다른 ID 수, logins 는 중복 포함 로그인 횟수 */
  loginStats: { period: string; users: number | string; logins: number | string }[];
  /** 이번 주 월요일부터 오늘까지 하루씩 — owner 이상만. key 는 날짜, total* 은 처음 칸부터의 누적 */
  loginWeek: LoginPoint[];
  /** 올해 1월부터 이번 달까지 한 달씩 — owner 이상만. key 는 YYYY-MM */
  loginYear: LoginPoint[];
  pendingApprovals: Approval[];
  recentDecisions: Approval[];
  myRequests: Approval[];
  /** 고를 수 있는 아바타 (서버가 등급에 따라 정한다) */
  avatars: string[];
};

type SessionStatus = {
  active: boolean;
  /** 이 세션의 로그인 ID — 다른 탭에서 사람이 바뀌었는지 본다 */
  loginId?: string | null;
  remaining: number | string;
  absoluteRemaining: number | string;
  ended: { reason: string; message: string; at: string | null; ip: string | null } | null;
};

type Shell = {
  dashboard: Dashboard;
  /** 대시보드를 새로 받는다 — 받은 값을 돌려준다 (실패하면 null) */
  reload: () => Promise<Dashboard | null>;
  /** 세션이 끊기기까지 남은 초 · 최대 시간까지 남은 초 (화면 시계, 안내용) */
  idleLeft: number | null;
  absoluteLeft: number | null;
};

const ShellContext = createContext<Shell | null>(null);

/** AppShell 안에서 로그인한 사람 · 메뉴 · 세션 시계를 읽는다 */
export function useShell(): Shell {
  const v = useContext(ShellContext);
  if (!v) throw new Error('AppShell 안에서만 쓸 수 있습니다.');
  return v;
}

/** 팝업 기준 — 끊기기 10분 전 · 최대 시간 10분 전 (docs/03. 로그인.md §6-5 · §6-18) */
const WARN_SECONDS = 600;
/** 세션 상태 확인 주기 — 1분 (docs/03. 로그인.md §6-31) */
const POLL_MS = 60_000;

type NavItem = { href: string; label: string; icon: ReactNode };

const NAV_FOLDED_KEY = 'backoffice.navFolded';

/** 업무 메뉴 아이콘 — 메뉴마다 다른 모양이어야 한눈에 찾는다. 모르는 메뉴는 폴더 */
const WORK_ICONS = new Map<string, ReactNode>([
  ['service-notice', <Megaphone20Regular key="i" />],
  ['service-block', <PlugDisconnected20Regular key="i" />],
  ['pii-breach', <ShieldError20Regular key="i" />],
  ['customer', <ContactCard20Regular key="i" />],
  ['board', <DocumentText20Regular key="i" />],
]);

/** 등급별 메뉴 — 업무 메뉴는 대시보드의 menus, 공통 메뉴는 등급에 따라. 숨기기만 한다 — 판정은 서버 (docs/14. 빌더 구조.md §6-5 · §6-9) */
function navItems(d: Dashboard): { work: NavItem[]; common: NavItem[]; settings: NavItem[] } {
  const role = d.me.role;
  const work = [...d.menus].sort((a, b) => Number(a.order) - Number(b.order)).map((m) => ({ href: `/${m.id}`, label: m.name, icon: WORK_ICONS.get(m.id) ?? <Folder20Regular /> }));
  const common: NavItem[] = [];
  if (role !== 'AUDITOR' && role !== null) common.unshift({ href: '/', label: '대시보드', icon: <Board20Regular /> });
  // 결재 — 대기 건수를 이름 뒤에 붙인다 (docs/16. 화면.md §1-28)
  // 결재 대기 + IP 차단 요청 확인 대기(owner 이상, docs/01. 접근 통제.md §2-9) + 가입 요청 + 잠금 해제 요청(owner 이상, docs/03. 로그인.md §2-8-1)
  const waiting = d.pendingApprovals.length + Number(d.counts.ipRequests ?? 0) + Number(d.counts.signupRequests ?? 0) + Number(d.counts.unlockRequests ?? 0);
  if (canSee.approve(role)) common.push({ href: '/approval', label: waiting > 0 ? `결재 (${waiting})` : '결재', icon: <TaskListSquareLtr20Regular /> });
  if (role !== null) common.push({ href: '/bo-notice', label: 'BO 공지사항', icon: <Megaphone20Regular /> });
  if (canSee.users(role)) common.push({ href: '/users', label: '사용자관리', icon: <People20Regular /> });
  if (canSee.piiAccess(role)) common.push({ href: '/pii-access', label: '개인정보 권한 관리', icon: <ShieldKeyhole20Regular /> });
  // 감사 · 접근 통제는 머리글의 설정 안에 둔다
  const settings: NavItem[] = [];
  if (canSee.audit(role)) settings.push({ href: '/audit', label: '감사 로그', icon: <DocumentSearch20Regular /> });
  if (canSee.ipAllow(role)) settings.push({ href: '/ip-allow', label: '접근 IP 관리', icon: <GlobeShield20Regular /> });
  if (canSee.ipBlock(role)) settings.push({ href: '/ip-block', label: '차단 IP 관리', icon: <ShieldProhibited20Regular /> });
  if (canSee.ipGeo(role)) settings.push({ href: '/ip-geo', label: 'IP 위치 DB', icon: <Globe20Regular /> });
  if (canSee.attachments(role)) settings.push({ href: '/attachments', label: '업로드 파일 관리', icon: <DocumentFolder20Regular /> });
  if (canSee.systemSettings(role)) settings.push({ href: '/system-settings', label: '시스템 설정', icon: <Options20Regular /> });
  // 비밀번호 변경은 머리글의 설정에 있다. 바꿔야만 쓸 수 있는 상태(docs/16. 화면.md §1-4)일 때만 메뉴에도 둔다
  if (d.me.mustChangePassword) return { work: [], common: d.me.kind !== 'AD' ? [{ href: '/password', label: '비밀번호 변경', icon: <Password20Regular /> }] : [], settings: [] };
  return { work, common, settings };
}

/** 세션 시계 — 1분마다 상태 확인 · 연장 팝업 · 최대 시간 팝업 (docs/03. 로그인.md §6-5 ~ §6-9 · §6-18 · §6-31 · §8) */
function useSessionWatch(me: string | undefined) {
  const [idleAt, setIdleAt] = useState<number | null>(null);
  const [absAt, setAbsAt] = useState<number | null>(null);
  const [now, setNow] = useState<number>(0);
  const [popup, setPopup] = useState<'extend' | 'absolute' | null>(null);
  const [extendError, setExtendError] = useState<string | null>(null);
  const absShown = useRef(false);
  const checking = useRef(false);
  const user = useRef(me);
  useEffect(() => {
    user.current = me;
  }, [me]);

  const apply = useCallback((s: SessionStatus) => {
    const t = Date.now();
    setIdleAt(t + Number(s.remaining) * 1000);
    setAbsAt(t + Number(s.absoluteRemaining) * 1000);
  }, []);

  /** 상태 확인 — 마지막 사용 시각을 바꾸지 않는다 (§6-8). 끊겼으면 사유를 들고 로그인 화면으로 (§6-29) */
  const check = useCallback(async (): Promise<SessionStatus | null> => {
    if (checking.current) return null;
    checking.current = true;
    try {
      const s = await post<SessionStatus>('/api/session/status');
      if (!s.active) {
        goLogin(s.ended);
        return null;
      }
      // 다른 탭에서 로그아웃하고 다른 사람이 로그인했다 — 앞 사람의 화면(원문 등)을 버리고 새로 연다
      if (user.current && s.loginId && s.loginId !== user.current) {
        window.location.assign('/');
        return null;
      }
      apply(s);
      return s;
    } catch {
      return null;
    } finally {
      checking.current = false;
    }
  }, [apply]);

  // 모든 응답의 남은 초로 시계를 다시 맞춘다 (§6-7)
  useEffect(() => {
    onSessionExpiresIn((sec) => setIdleAt(Date.now() + sec * 1000));
    return () => onSessionExpiresIn(null);
  }, []);

  useEffect(() => {
    void check();
    const poll = setInterval(() => void check(), POLL_MS);
    setNow(Date.now());
    const tick = setInterval(() => setNow(Date.now()), 1000);
    // 화면으로 돌아오는 순간에도 확인한다 — 다른 곳에서 로그인해 끊겼으면 그 자리에서 로그인 화면으로 (docs/03. 로그인.md §6-31-1)
    const onFocus = () => void check(); // 다른 앱에서 돌아올 때 — 창이 가려지지 않았으면 visibilitychange 가 오지 않는다
    const onVisible = () => {
      if (document.visibilityState === 'visible') void check();
    };
    const onShow = (e: PageTransitionEvent) => {
      if (e.persisted) void check(); // 뒤로 가기 캐시에서 다시 보일 때
    };
    document.addEventListener('visibilitychange', onVisible);
    window.addEventListener('pageshow', onShow);
    window.addEventListener('focus', onFocus);
    return () => {
      clearInterval(poll);
      clearInterval(tick);
      document.removeEventListener('visibilitychange', onVisible);
      window.removeEventListener('pageshow', onShow);
      window.removeEventListener('focus', onFocus);
    };
  }, [check]);

  useEffect(() => {
    if (idleAt === null || absAt === null || now === 0) return;
    const idle = (idleAt - now) / 1000;
    const abs = (absAt - now) / 1000;
    if (idle <= 0) {
      // 로그아웃 화면으로 가기 직전에 한 번 더 확인한다 — 다른 탭에서 늘어났을 수 있다 (§6-9)
      void check();
      return;
    }
    if (popup === 'extend' && idle > WARN_SECONDS) {
      setPopup(null);
      return;
    }
    if (popup !== null) return;
    if (abs <= WARN_SECONDS && !absShown.current) {
      // 띄우기 직전에 한 번 더 확인 (§6-18)
      void check().then((s) => {
        if (s && Number(s.absoluteRemaining) <= WARN_SECONDS && !absShown.current) {
          absShown.current = true;
          setPopup('absolute');
        }
      });
    } else if (idle <= WARN_SECONDS && abs > WARN_SECONDS) {
      void check().then((s) => {
        if (s && Number(s.remaining) <= WARN_SECONDS && Number(s.absoluteRemaining) > WARN_SECONDS) setPopup('extend');
      });
    }
  }, [now, idleAt, absAt, popup, check]);

  const extend = useCallback(async () => {
    setExtendError(null);
    try {
      apply(await post<SessionStatus>('/api/session/extend'));
      setPopup(null);
    } catch (e) {
      setExtendError(messageOf(e));
    }
  }, [apply]);

  return {
    idleLeft: idleAt === null || now === 0 ? null : Math.max(0, (idleAt - now) / 1000),
    absoluteLeft: absAt === null || now === 0 ? null : Math.max(0, (absAt - now) / 1000),
    popup,
    closePopup: () => setPopup(null),
    extend,
    extendError,
  };
}

/** 아바타 고르기 — 고를 수 있는 것은 서버가 준 목록뿐이다. primary-owner 전용은 따로 묶어 보여 준다 (docs/16. 화면.md §1-6). 고른 것은 marker 바탕 + ink 테두리 */
function AvatarPicker() {
  const { dashboard, reload } = useShell();
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const me = dashboard.me;
  const choose = async (avatar: string) => {
    setBusy(true);
    setError(null);
    try {
      await post('/api/settings/avatar', { avatar });
      await reload();
    } catch (e) {
      setError(messageOf(e));
    } finally {
      setBusy(false);
    }
  };
  const groups: [string, string[]][] = [
    ['색', dashboard.avatars.filter((a) => !isPrimaryOwnerAvatar(a) && !isAnimalAvatar(a) && !isObjectAvatar(a))],
    ['동물', dashboard.avatars.filter(isAnimalAvatar)],
    ['사물', dashboard.avatars.filter(isObjectAvatar)],
    ['primary-owner 전용', dashboard.avatars.filter(isPrimaryOwnerAvatar)],
  ];
  return (
    <div className="flex flex-col gap-3 border-t border-rule pt-3">
      {groups
        .filter(([, list]) => list.length > 0)
        .map(([title, list]) => (
          <div key={title}>
            <p className="mb-1.5 text-micro font-medium text-graphite">{title}</p>
            <div className="flex flex-wrap gap-1" role="group" aria-label={`${title} 고르기`}>
              {list.map((a) => (
                <button
                  key={a}
                  type="button"
                  className="rounded-full border-2 border-transparent p-0.5 hover:bg-field disabled:opacity-50 aria-pressed:border-ink aria-pressed:bg-marker"
                  aria-pressed={me.avatar === a}
                  aria-label={`아바타 ${a}`}
                  disabled={busy}
                  onClick={() => void choose(a)}
                >
                  <UserAvatar loginId={me.loginId} avatar={a} size={32} />
                </button>
              ))}
            </div>
          </div>
        ))}
      <Notice value={error ? { intent: 'error', text: error } : null} />
    </div>
  );
}

/** 로그아웃 안내 팝업을 최소한 보여 주는 시간 (docs/16. 화면.md §1-23) */
const LOGOUT_POPUP_MIN_MS = 600;

/** 머리글 공통 메뉴 링크 — graphite 글자, 올리면 field 바탕 · ink. 지금 화면은 marker 바탕(사이트의 고른 분류 탭) */
const TOP_LINK =
  'inline-flex h-9 items-center gap-1.5 rounded-control px-3 text-body-sm font-medium whitespace-nowrap text-graphite transition-colors hover:bg-field hover:text-ink aria-[current=page]:bg-marker aria-[current=page]:text-marker-ink motion-reduce:transition-none max-[1599px]:px-2 max-[1379px]:px-2.5';

/** 왼쪽 메뉴 링크 — 사이트 주제 목차: graphite 글자, 지금 화면은 field 바탕 + ink 굵게 + 작은 marker 점 */
const SIDE_LINK =
  'group/nav relative flex min-h-10 items-center gap-2.5 rounded-control text-body-sm text-graphite transition-colors hover:bg-field hover:text-ink aria-[current=page]:bg-field aria-[current=page]:font-semibold aria-[current=page]:text-ink motion-reduce:transition-none';

/** 설정 · 개인정보 팝오버 안의 링크 줄 */
const MENU_LINK =
  'group/menu flex min-h-9 w-full items-center gap-2.5 rounded-control px-2.5 text-caption font-medium text-ink hover:bg-field aria-[current=page]:bg-field aria-[current=page]:font-semibold';

/** 로그인한 뒤의 화면 틀 — 생성된 `(app)/layout.tsx` 가 감싼다 */
export function AppShell({ children, overlay }: { children: ReactNode; overlay?: ReactNode }) {
  useEffect(installClickGuard, []);
  const router = useRouter();
  const pathname = usePathname();
  const [dashboard, setDashboard] = useState<Dashboard | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loggingOut, setLoggingOut] = useState(false);
  // 왼쪽 메뉴 접기 — 이 브라우저에만 기억한다. 저장소를 못 쓰면 펼친 채로 (docs/16. 화면.md §1-14)
  const [navFolded, setNavFolded] = useState(false);
  useEffect(() => {
    try {
      if (localStorage.getItem(NAV_FOLDED_KEY) === '1') setNavFolded(true);
    } catch {
      // 펼친 채로 둔다
    }
  }, []);
  // 좁은 창에서는 접힌 채로 시작하고, 화면을 옮기면 다시 접는다 — 넓은 창에서 고른 값은 건드리지 않는다 (docs/16. 화면.md §1-14-1)
  const [narrow, setNarrow] = useState(false);
  const [narrowOpen, setNarrowOpen] = useState(false);
  useEffect(() => {
    const q = window.matchMedia('(max-width: 899px)');
    const apply = () => setNarrow(q.matches);
    apply();
    q.addEventListener('change', apply);
    return () => q.removeEventListener('change', apply);
  }, []);
  useEffect(() => setNarrowOpen(false), [pathname, narrow]);
  const folded = narrow ? !narrowOpen : navFolded;
  const toggleNav = () => {
    if (narrow) return setNarrowOpen((v) => !v);
    setNavFolded((v) => {
      try {
        localStorage.setItem(NAV_FOLDED_KEY, v ? '0' : '1');
      } catch {
        // 기억하지 못해도 접기 · 펼치기는 된다
      }
      return !v;
    });
  };
  const [settingsOpen, setSettingsOpen] = useState(false);
  const [profileOpen, setProfileOpen] = useState(false);
  const [editAvatar, setEditAvatar] = useState(false);
  const session = useSessionWatch(dashboard?.me.loginId);
  const [unusualOpen, setUnusualOpen] = useState(false);

  const reload = useCallback(async () => {
    try {
      const d = await post<Dashboard>('/api/dashboard');
      markAlive();
      setDashboard(d);
      // 평소와 다른 직전 로그인 — 로그인한 뒤 첫 화면에서 한 번만. 비밀번호를 먼저 바꿔야 하면 바꾼 뒤로 미룬다 (docs/16. 화면.md §2-9)
      if (!d.me.mustChangePassword && takeJustLoggedIn() && (d.common.unusual?.length ?? 0) > 0) setUnusualOpen(true);
      setError(null);
      return d;
    } catch (e) {
      setError(messageOf(e));
      return null;
    }
  }, []);

  useEffect(() => {
    void reload();
  }, [reload]);

  // 임시 비밀번호 · 90일 만료면 비밀번호 변경 화면만 (docs/16. 화면.md §1-4)
  useEffect(() => {
    if (dashboard?.me.mustChangePassword && pathname !== '/password') router.replace('/password');
  }, [dashboard, pathname, router]);

  // 로그아웃 진행 팝업 (docs/16. 화면.md §1-23) — 진행 표시라 닫을 수 없다(닫기 버튼 · Esc · 배경 클릭 없음). 로그인 화면으로 가면서 사라진다
  const [logoutPopup, setLogoutPopup] = useState(false);
  const [logoutError, setLogoutError] = useState<string | null>(null);
  const logout = async () => {
    setLogoutError(null);
    setLoggingOut(true);
    setProfileOpen(false);
    setSettingsOpen(false);
    setLogoutPopup(true);
    const shown = Date.now();
    try {
      await post('/api/auth/logout');
    } catch (e) {
      // 이미 끊긴 세션이면 로그인 화면으로 간다. 그 밖의 실패는 세션이 살아 있을 수 있어, 로그아웃된 것처럼 보이지 않게 알린다
      if (!isRedirected(e)) {
        setLogoutPopup(false);
        setLoggingOut(false);
        setLogoutError(messageOf(e));
        return;
      }
    }
    // 너무 빨리 끝나면 팝업이 깜빡이고 사라져 무엇이 떴는지 알 수 없다 — 잠깐은 보여 준다
    const left = LOGOUT_POPUP_MIN_MS - (Date.now() - shown);
    if (left > 0) await new Promise((r) => setTimeout(r, left));
    window.location.assign('/login');
  };

  const shell = useMemo<Shell | null>(
    () => (dashboard ? { dashboard, reload, idleLeft: session.idleLeft, absoluteLeft: session.absoluteLeft } : null),
    [dashboard, reload, session.idleLeft, session.absoluteLeft],
  );

  if (!shell) {
    return <main className="min-h-dvh bg-paper p-6">{error ? <Notice value={{ intent: 'error', text: error }} /> : <Spinner>불러오는 중입니다</Spinner>}</main>;
  }

  const me = shell.dashboard.me;
  const nav = navItems(shell.dashboard);
  const isActive = (href: string) => (href === '/' ? pathname === '/' : pathname === href || pathname.startsWith(`${href}/`));
  // 시스템 설정 화면 — 왼쪽에 업무 메뉴 대신 시스템 메뉴. 지금 메뉴는 주소로 (/system-settings 는 첫 메뉴)
  const systemNav = isSystemPath(pathname) && canSee.systemSettings(me.role);
  const systemCurrent = systemMenuOf(pathname)?.key;
  const systemIcon = new Map<string, ReactNode>([
    ['account-policy', <Password20Regular key="a" />],
    ['signup', <PersonAdd20Regular key="s" />],
    ['ip-block', <ShieldProhibited20Regular key="i" />],
    ['upload-types', <DocumentArrowUp20Regular key="u" />],
  ]);
  const systemGroups = [...new Set(SYSTEM_MENU.map((m) => m.category))].map(
    (c) =>
      [
        c,
        SYSTEM_MENU.filter((m) => m.category === c).map((m) => ({
          href: systemHref(m.key),
          label: m.label,
          icon: systemIcon.get(m.key) ?? <Options20Regular />,
          current: m.key === systemCurrent,
        })),
      ] as const,
  );
  const settingsCurrent = nav.settings.some((i) => isActive(i.href));
  const renderTop = (items: NavItem[]) =>
    items.map((i) => (
      <li key={i.href} className="shrink-0">
        <NextLink href={i.href} className={TOP_LINK} aria-current={isActive(i.href) ? 'page' : undefined} title={i.label}>
          <span className="inline-flex shrink-0" aria-hidden="true">
            {i.icon}
          </span>
          {/* 창이 좁으면 글자를 숨기고 아이콘만 — 이름은 마우스를 올리면(title) · 화면 읽기 프로그램에는 그대로 (docs/16. 화면.md §1-11-1) */}
          <span className="max-[1379px]:sr-only">{i.label}</span>
        </NextLink>
      </li>
    ));
  const renderLinks = (items: (NavItem & { current?: boolean })[]) =>
    items.map((i) => (
      <li key={i.href}>
        <NextLink
          href={i.href}
          className={cx(SIDE_LINK, folded ? 'justify-center px-0' : 'px-3')}
          aria-current={(i.current ?? isActive(i.href)) ? 'page' : undefined}
          aria-label={folded ? i.label : undefined}
          title={folded ? i.label : undefined}
        >
          <span className="inline-flex shrink-0" aria-hidden="true">
            {i.icon}
          </span>
          {!folded && <span className="min-w-0 flex-1 truncate">{i.label}</span>}
          <span aria-hidden="true" className={cx('hidden size-1.5 shrink-0 rounded-full bg-marker group-aria-[current=page]/nav:block', folded && 'absolute top-1.5 right-1.5')} />
        </NextLink>
      </li>
    ));

  return (
    <ShellContext.Provider value={shell}>
      <div className="flex min-h-dvh flex-col bg-paper text-ink">
        <a
          href="#main"
          className="sr-only focus:not-sr-only focus:fixed focus:top-3 focus:left-3 focus:z-50 focus:rounded-control focus:bg-paper focus:px-4 focus:py-2 focus:shadow-overlay"
        >
          본문 바로가기
        </a>
        <header className="sticky top-0 z-30 border-b border-rule bg-paper">
          <div className="flex h-14 items-center gap-4 px-4 max-[899px]:gap-2 sm:px-6">
            {/* 로고를 클릭하시면 첫 화면(대시보드 — 감사인은 대시보드가 감사 로그로 보낸다)으로 간다 */}
            <NextLink
              href="/"
              aria-label="첫 화면으로 이동"
              title="첫 화면으로 이동"
              className="inline-flex shrink-0 items-center gap-2 rounded-control text-lead font-semibold text-ink focus-visible:outline-2 focus-visible:outline-offset-2"
            >
              <BrandLogo markClass="block size-6 shrink-0" logoClass="block h-6 w-auto max-w-30 shrink-0 object-contain" />
              <span className="max-[899px]:hidden">
                <BrandName />
              </span>
            </NextLink>
            {/* 공통 메뉴는 위, 업무 메뉴는 왼쪽 (docs/16. 화면.md §1-11). 메뉴 줄이 머리글 높이를 다 쓰고 링크는 가운데에 놓인다 */}
            <nav className="flex min-w-0 flex-1 items-center self-stretch overflow-x-auto [scrollbar-width:none]" aria-label="공통 메뉴">
              <ul className="flex items-center gap-1">{renderTop(nav.common)}</ul>
            </nav>
            <div className="flex shrink-0 items-center gap-2">
              {session.idleLeft !== null && (
                <span
                  className={cx(
                    'inline-flex h-7 items-center gap-1 rounded-full border px-2.5 text-micro whitespace-nowrap tabular-nums',
                    session.idleLeft <= WARN_SECONDS ? 'border-warning/60 bg-warning/10 font-medium text-warning' : 'border-rule text-graphite',
                  )}
                  role="timer"
                  aria-label="세션 남은 시간"
                >
                  <Timer16Regular aria-hidden="true" />
                  세션 {formatSeconds(session.idleLeft)}
                </span>
              )}
              <ThemeToggle />
              <span aria-hidden="true" className="h-5 w-px bg-rule" />
              {/* 개인정보 — 머리글의 내 아바타 · ID 를 클릭하시면 프로필 · 아바타 편집 · 비밀번호 변경 · 로그아웃이 나온다 (docs/16. 화면.md §1-5) */}
              <Popover
                label="개인정보"
                align="end"
                width="w-[22.5rem]"
                open={profileOpen}
                onOpenChange={(o) => {
                  setProfileOpen(o);
                  if (!o) setEditAvatar(false);
                }}
                trigger={(p) => (
                  <button
                    {...p}
                    type="button"
                    aria-label="개인정보"
                    className="flex items-center gap-2 rounded-full py-0.5 pr-2 pl-0.5 text-left text-graphite hover:bg-field hover:text-ink aria-expanded:bg-field"
                  >
                    <UserAvatar loginId={me.loginId} avatar={me.avatar} size={32} />
                    <span className="flex flex-col leading-tight max-[899px]:hidden">
                      <span className="text-caption font-semibold text-ink">{me.loginId}</span>
                      <span className="text-micro text-graphite">{roleLabel(me.role)}</span>
                    </span>
                    <ChevronDown16Regular aria-hidden="true" />
                  </button>
                )}
              >
                {/* 화면 높이를 넘지 않게 하고 안에서 스크롤 (아바타 고르기를 펼치면 길어진다) */}
                <div className="-mr-2 flex max-h-[min(35rem,calc(100dvh-7.5rem))] flex-col gap-4 overflow-y-auto overscroll-contain pr-2 *:shrink-0">
                  <div className="flex items-center gap-3">
                    <span className="relative inline-flex">
                      <UserAvatar loginId={me.loginId} avatar={me.avatar} size={48} />
                      <button
                        type="button"
                        aria-label="아바타 편집"
                        title="아바타 편집"
                        aria-expanded={editAvatar}
                        onClick={() => setEditAvatar((v) => !v)}
                        className="absolute -right-1.5 -bottom-1 grid size-6 place-items-center rounded-full border border-rule-strong bg-paper text-graphite hover:bg-field hover:text-ink aria-expanded:bg-marker aria-expanded:text-marker-ink"
                      >
                        <Edit16Regular aria-hidden="true" className="size-3.5" />
                      </button>
                    </span>
                    <div className="min-w-0">
                      <p className="truncate text-body font-semibold text-ink">{me.loginId}</p>
                      <p className="text-micro text-graphite">{roleLabel(me.role)}</p>
                    </div>
                  </div>
                  <dl className="grid grid-cols-[max-content_1fr] gap-x-3 gap-y-2.5 text-micro [&_dd]:min-w-0 [&_dd]:text-ink [&_dt]:text-graphite">
                    <dt>계정 종류</dt>
                    <dd>{me.kind === 'AD' ? 'AD (회사 계정)' : '내부 계정'}</dd>
                    <dt>이번 로그인</dt>
                    <dd>
                      <LoginWhen l={shell.dashboard.common.logins?.[0]} />
                    </dd>
                    <dt>직전 로그인</dt>
                    <dd>
                      <LoginWhen l={shell.dashboard.common.logins?.[1]} />
                    </dd>
                    <dt>전전 로그인</dt>
                    <dd>
                      <LoginWhen l={shell.dashboard.common.logins?.[2]} />
                    </dd>
                    {me.kind !== 'AD' && me.passwordDaysLeft !== null && (
                      <>
                        <dt>비밀번호 만료까지</dt>
                        <dd className="tabular-nums">{String(me.passwordDaysLeft)}일</dd>
                      </>
                    )}
                  </dl>
                  {editAvatar && <AvatarPicker />}
                  {/* 버튼은 글자 길이만큼 — 팝업 폭에 맞춰 늘리지 않는다 (사용자 요청, 2026-12-03) */}
                  <div className="flex flex-wrap gap-2 border-t border-rule pt-3">
                    {/* 디바이스 관리 — 내가 로그인한 기기 · IP 차단 요청 (docs/16. 화면.md §1-29) */}
                    {me.role !== null && !me.mustChangePassword && (
                      <Button size="sm" href="/devices" leftIcon={<Phone20Regular aria-hidden="true" />} onClick={() => setProfileOpen(false)}>
                        디바이스 관리
                      </Button>
                    )}
                    {me.kind !== 'AD' && (
                      <Button size="sm" href="/password" leftIcon={<Password20Regular aria-hidden="true" />} onClick={() => setProfileOpen(false)}>
                        비밀번호 변경
                      </Button>
                    )}
                    <Button size="sm" leftIcon={<SignOut20Regular aria-hidden="true" />} onClick={() => void logout()} disabled={loggingOut}>
                      로그아웃
                    </Button>
                  </div>
                </div>
              </Popover>
              {/* 설정 — 감사 · 접근 통제 화면과 도움말. 오픈소스 라이선스 · SBOM · CBOM 은 도움말 화면에 있다 (docs/16. 화면.md §1-5 · §1-24) */}
              <Popover
                label="설정"
                align="end"
                width="w-60"
                open={settingsOpen}
                onOpenChange={setSettingsOpen}
                trigger={(p) => (
                  <button
                    {...p}
                    type="button"
                    className={cx(
                      'inline-flex h-9 items-center gap-1.5 rounded-control px-3 text-body-sm font-medium whitespace-nowrap transition-colors motion-reduce:transition-none',
                      settingsCurrent ? 'bg-marker text-marker-ink' : 'text-graphite hover:bg-field hover:text-ink aria-expanded:bg-field aria-expanded:text-ink',
                    )}
                  >
                    <Settings20Regular aria-hidden="true" />
                    <span className="max-[899px]:sr-only">설정</span>
                  </button>
                )}
              >
                {(close) => (
                  <ul className="-m-2 flex flex-col gap-0.5">
                    {[...nav.settings, { href: '/help', label: '도움말', icon: <QuestionCircle20Regular /> }].map((i) => (
                      <li key={i.href}>
                        <NextLink href={i.href} className={MENU_LINK} aria-current={isActive(i.href) ? 'page' : undefined} onClick={close}>
                          <span className="inline-flex shrink-0 text-graphite group-aria-[current=page]/menu:text-ink" aria-hidden="true">
                            {i.icon}
                          </span>
                          <span className="min-w-0 flex-1">{i.label}</span>
                          <span aria-hidden="true" className="hidden size-1.5 shrink-0 rounded-full bg-marker group-aria-[current=page]/menu:block" />
                        </NextLink>
                      </li>
                    ))}
                  </ul>
                )}
              </Popover>
            </div>
          </div>
        </header>
        <div className="flex min-h-0 flex-1">
          {/* 시스템 설정 화면에서는 업무 메뉴 대신 시스템 메뉴 (docs/16. 화면.md §1-38-2) */}
          {systemNav && (
            <nav
              className={cx(
                'sticky top-14 h-[calc(100dvh-3.5rem)] shrink-0 self-start overflow-y-auto border-r border-rule bg-paper py-5 transition-[width] motion-reduce:transition-none',
                folded ? 'w-16 px-2' : 'w-58 px-3',
              )}
              aria-label="시스템 메뉴"
            >
              <div className={cx('mb-4 flex items-center gap-1', folded ? 'justify-center' : 'justify-between pl-3')}>
                {!folded && <p className="text-micro font-medium text-graphite">시스템 설정</p>}
                <IconButton size="sm" label={folded ? '메뉴 펼치기' : '메뉴 접기'} aria-expanded={!folded} onClick={toggleNav}>
                  {folded ? <PanelLeftExpand20Regular aria-hidden="true" /> : <PanelLeftContract20Regular aria-hidden="true" />}
                </IconButton>
              </div>
              {systemGroups.map(([category, items]) => (
                <div key={category} className="mb-8 last:mb-0">
                  {!folded && <p className="mb-1 pl-3 text-micro font-semibold text-graphite">{category}</p>}
                  <ul className="flex flex-col gap-0.5" aria-label={category}>
                    {renderLinks(items)}
                  </ul>
                </div>
              ))}
            </nav>
          )}
          {!systemNav && nav.work.length > 0 && (
            <nav
              className={cx(
                'sticky top-14 h-[calc(100dvh-3.5rem)] shrink-0 self-start overflow-y-auto border-r border-rule bg-paper py-5 transition-[width] motion-reduce:transition-none',
                folded ? 'w-16 px-2' : 'w-58 px-3',
              )}
              aria-label="업무 메뉴"
            >
              <div className={cx('mb-2 flex items-center gap-1', folded ? 'justify-center' : 'justify-between pl-3')}>
                {!folded && (
                  <p className="text-micro font-medium text-graphite" id="nav-work">
                    업무
                  </p>
                )}
                <IconButton size="sm" label={folded ? '메뉴 펼치기' : '메뉴 접기'} aria-expanded={!folded} onClick={toggleNav}>
                  {folded ? <PanelLeftExpand20Regular aria-hidden="true" /> : <PanelLeftContract20Regular aria-hidden="true" />}
                </IconButton>
              </div>
              <ul className="flex flex-col gap-0.5" aria-label="업무">
                {renderLinks(nav.work)}
              </ul>
            </nav>
          )}
          <main id="main" className="min-w-0 flex-1 px-4 py-6 focus:outline-none sm:px-10 sm:py-8" tabIndex={-1}>
            {/* 아직 Mantine Stack 으로 짠 화면도 같은 폭 · 절 간격 (docs/16. 화면.md §7) */}
            <div className="mx-auto w-full max-w-wide">{children}</div>
          </main>
        </div>
      </div>
      {/* 로그아웃 진행 — 닫을 수 없다. 닫기 버튼 · Esc · 배경 클릭 모두 없다 */}
      <Popup opened={logoutPopup} title="로그아웃" progress size={400}>
        <div aria-busy="true" className="flex flex-col gap-3">
          <ProgressBar label="로그아웃 진행 중" />
          <p role="status">로그아웃하고 있습니다. 잠시만 기다려 주세요.</p>
        </div>
      </Popup>
      <ConfirmDialog
        open={logoutError !== null}
        title="로그아웃하지 못했습니다"
        confirmText="다시 시도"
        cancelText="닫기"
        onConfirm={() => void logout()}
        onCancel={() => setLogoutError(null)}
      >
        {`${logoutError ?? ''} 아직 로그인되어 있습니다. 자리를 비우기 전에 다시 시도하세요.`}
      </ConfirmDialog>
      {/* 미사용 연장 — 연장하거나 시간이 다 될 때까지 떠 있다. 닫으면 곧바로 다시 뜨므로 닫기 버튼 · Esc 를 두지 않는다 */}
      <Popup
        opened={session.popup === 'extend'}
        blur={4}
        title="곧 로그아웃됩니다"
        actions={
          <Button variant="primary" onClick={() => void session.extend()}>
            연장
          </Button>
        }
      >
        <div className="flex flex-col gap-3">
          {/* 남은 시간 — 1초마다 줄어든다 (docs/16. 화면.md §1-18) */}
          {session.idleLeft !== null && <Countdown seconds={session.idleLeft} />}
          <p>남은 시간 동안 아무것도 하지 않으면 로그아웃됩니다. 연장하면 지금부터 다시 30분입니다.</p>
          <Notice value={session.extendError ? { intent: 'error', text: session.extendError } : null} />
        </div>
      </Popup>
      <Popup
        opened={session.popup === 'absolute'}
        title="곧 로그아웃됩니다"
        onClose={session.closePopup}
        actions={
          <Button variant="primary" onClick={session.closePopup}>
            확인
          </Button>
        }
      >
        <div className="flex flex-col gap-3">
          {session.absoluteLeft !== null && <Countdown seconds={session.absoluteLeft} />}
          <p>로그인한 지 6시간이 다 되어 남은 시간이 지나면 로그아웃됩니다. 하던 작업을 저장하세요.</p>
        </div>
      </Popup>
      {/* 평소와 다른 로그인 — 로그인 때 한 번 (docs/16. 화면.md §2-9) */}
      <Popup
        opened={unusualOpen}
        title="평소와 다른 로그인이 있었습니다"
        onClose={() => setUnusualOpen(false)}
        actions={
          <Button variant="primary" onClick={() => setUnusualOpen(false)}>
            확인
          </Button>
        }
      >
        <div className="flex flex-col gap-3">
          <p>직전 로그인은 최근 90일 동안 쓰지 않은 환경에서 했습니다. 처음 보는 항목은 {(shell.dashboard.common.unusual ?? []).join(' · ')} 입니다.</p>
          <div className="rounded-control border border-warning/40 bg-warning/10 px-3 py-2 text-caption">
            <LoginWhen l={shell.dashboard.common.logins?.[1]} inline />
          </div>
          <p>본인이 로그인한 것이 아니면 owner 에게 알려주세요.</p>
        </div>
      </Popup>
      {/* 로그인 공지 — 비밀번호를 먼저 바꿔야 하는 동안에는 띄우지 않는다 */}
      {!me.mustChangePassword && overlay}
    </ShellContext.Provider>
  );
}

/** 팝업의 남은 시간 — 크게, 주의 색. 화면 낭독기에는 1초마다 읽히지 않게 한다 */
function Countdown({ seconds }: { seconds: number }) {
  return (
    <p className="flex items-baseline gap-2 text-warning" role="timer" aria-live="off">
      <span className="text-caption">남은 시간</span>
      <strong className="text-title font-semibold tabular-nums">{formatSeconds(seconds)}</strong>
    </p>
  );
}
