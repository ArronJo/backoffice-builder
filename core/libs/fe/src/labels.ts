// 등급 · 상태 · 문구 — 화면에 보이는 이름. 권한 판정은 서버가 한다 (docs/14. 빌더 구조.md §6-9)

export type Role = 'PRIMARY_OWNER' | 'OWNER' | 'APPROVER' | 'USER' | 'AUDITOR';

export const ROLES: readonly Role[] = ['PRIMARY_OWNER', 'OWNER', 'APPROVER', 'USER', 'AUDITOR'];

/** 등급 이름 (docs/05. 계정 그룹.md §1) */
export function roleLabel(role: string | null | undefined): string {
  switch (role) {
    case 'PRIMARY_OWNER':
      return 'primary-owner';
    case 'OWNER':
      return 'owner';
    case 'APPROVER':
      return '결재자';
    case 'USER':
      return '사용자';
    case 'AUDITOR':
      return '감사인';
    default:
      return '권한 없음';
  }
}

/** owner 이상 */
export function isOwner(role: string | null | undefined): boolean {
  return role === 'OWNER' || role === 'PRIMARY_OWNER';
}

/** 자기보다 낮은 등급 — 만들고 바꿀 수 있는 등급 (docs/05. 계정 그룹.md §3-6 · §3-8) */
export function lowerRoles(me: string | null | undefined): Role[] {
  if (me === 'PRIMARY_OWNER') return ['OWNER', 'APPROVER', 'USER', 'AUDITOR'];
  if (me === 'OWNER') return ['APPROVER', 'USER', 'AUDITOR'];
  return [];
}

/** 메뉴 보이기 — 숨기기만 한다. 판정은 서버 (API.md §5 ~ §7) */
export const canSee = {
  users: (role: string | null | undefined) => isOwner(role),
  audit: (role: string | null | undefined) => role === 'AUDITOR' || isOwner(role),
  piiAccess: (role: string | null | undefined) => role === 'USER' || role === 'APPROVER' || isOwner(role),
  /** 원문 보기 — 사용자 · owner 이상. 결재자 · 감사인은 버튼도 보이지 않는다 (docs/07. 개인정보 처리.md §4-10 · §6) */
  reveal: (role: string | null | undefined) => role === 'USER' || isOwner(role),
  approve: (role: string | null | undefined) => role === 'APPROVER' || isOwner(role),
  /** 접근 IP 관리 — owner 이상이 본다. 바꾸기는 primary-owner 만 (docs/01. 접근 통제.md §1-5) */
  ipAllow: (role: string | null | undefined) => isOwner(role),
  /** 차단 IP 관리 — owner 이상이 본다. 차단 · 풀기는 primary-owner 만 (docs/01. 접근 통제.md §2-4) */
  ipBlock: (role: string | null | undefined) => isOwner(role),
  ipGeo: (role: string | null | undefined) => isOwner(role),
  /** 시스템 설정 — primary-owner 만 (docs/16. 화면.md §1-38) */
  systemSettings: (role: string | null | undefined) => role === 'PRIMARY_OWNER',
  /** 설정 > 업로드 파일 관리 — owner 이상 (docs/21. 파일 저장.md §11) */
  attachments: (role: string | null | undefined) => isOwner(role),
};

/** 세션 종료 문구 (docs/03. 로그인.md §7) */
export function endedMessage(reason: string): string {
  switch (reason) {
    case 'OTHER_LOGIN':
      return '다른 곳에서 로그인되어 종료되었습니다.';
    case 'IDLE':
      return '30분 동안 사용하지 않아 종료되었습니다.';
    case 'ABSOLUTE':
      return '로그인한 지 6시간이 지나 종료되었습니다.';
    case 'LOCKED':
      return '계정이 잠겨 종료되었습니다.';
    case 'DELETED':
      return '계정이 삭제되어 종료되었습니다.';
    case 'ROLE_CHANGED':
      return '권한이 바뀌어 종료되었습니다. 다시 로그인하세요.';
    case 'PASSWORD_RESET':
      return '비밀번호가 초기화되어 종료되었습니다.';
    case 'AD_DISABLED':
      return '그룹웨어 계정이 사용 중지되어 종료되었습니다.';
    case 'ADMIN':
      return '관리자가 접속을 종료했습니다.';
    default:
      return '세션이 종료되었습니다. 다시 로그인하세요.';
  }
}

/** 결재 상태 */
export function approvalStatusLabel(status: string): string {
  switch (status) {
    case 'PENDING':
      return '결재 중';
    case 'APPROVED':
      return '승인';
    case 'REJECTED':
      return '반려';
    case 'EXPIRED':
      return '만료';
    default:
      return status;
  }
}

/** 업무 기능 이름 (docs/14. 빌더 구조.md §6-3) */
export function featureLabel(feature: string): string {
  switch (feature) {
    case 'list':
      return '목록';
    case 'detail':
      return '상세';
    case 'create':
      return '등록';
    case 'update':
      return '수정';
    case 'delete':
      return '삭제';
    case 'download':
      return '다운로드';
    default:
      return feature;
  }
}

/** 결재 대상 이름 — PII_VIEW 는 화면(메뉴 id), FEATURE 는 `<메뉴 id>.<기능>` (API.md §7 · §8) */
export function targetLabel(kind: string, target: string, menus: { id: string; name: string }[]): string {
  const id = kind === 'FEATURE' ? target.split('.')[0] : target;
  const name = menus.find((m) => m.id === id)?.name ?? id;
  if (kind === 'FEATURE') return `${name} · ${featureLabel(target.split('.')[1] ?? '')}`;
  return `${name} · 개인정보 보기`;
}

/** 시각 — 한국 시간으로 */
export function formatTime(iso: string | null | undefined): string {
  if (!iso) return '-';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso;
  // 2026-11-18 13:03:26 — 연도 네 자리, 날짜는 하이픈 · 시각은 콜론 (docs/16. 화면.md §1-15, 사용자 요청 2026-11-18)
  const parts = TIME_FORMAT.formatToParts(d);
  const v = (t: Intl.DateTimeFormatPartTypes) => parts.find((p) => p.type === t)?.value ?? '00';
  return `${v('year')}-${v('month')}-${v('day')} ${v('hour')}:${v('minute')}:${v('second')}`;
}

const TIME_FORMAT = new Intl.DateTimeFormat('ko-KR', {
  timeZone: 'Asia/Seoul',
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
  hourCycle: 'h23',
});

/** 남은 초 — "1시간 2분" · "9분 30초" */
export function formatSeconds(total: number): string {
  const s = Math.max(0, Math.floor(total));
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const sec = s % 60;
  if (h > 0) return `${h}시간 ${m}분`;
  return `${m}분 ${sec}초`;
}

/** 오늘 — 한국 날짜 YYYY-MM-DD */
export function todayKst(): string {
  return new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Seoul', year: 'numeric', month: '2-digit', day: '2-digit' }).format(new Date());
}
