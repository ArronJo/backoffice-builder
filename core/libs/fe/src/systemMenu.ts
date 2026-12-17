// 설정 > 시스템 설정의 왼쪽 메뉴 — 시스템 설정 화면에서는 업무 메뉴 대신 이 메뉴가 나온다 (docs/16. 화면.md §1-38-2).
// 주소는 /system-settings/<key>, /system-settings 는 첫 메뉴. 카테고리 사이는 32px 띄운다 (전역 지침).
// 메뉴를 더하면 SystemSettingsPage 의 SECTIONS 에도 화면을 더한다.

export type SystemMenuItem = { key: string; label: string; category: string };

export const SYSTEM_BASE = '/system-settings';

export const SYSTEM_MENU: SystemMenuItem[] = [
  { key: 'account-policy', label: '계정 정책', category: '계정' },
  { key: 'signup', label: '회원 가입', category: '계정' },
  { key: 'ip-block', label: 'IP 차단', category: '접근' },
  { key: 'upload-types', label: '업로드 파일 형식', category: '파일' },
];

export const systemHref = (key: string) => `${SYSTEM_BASE}/${key}`;

/** 주소에서 지금 메뉴 — /system-settings 는 첫 메뉴, 모르는 이름은 null */
export function systemMenuOf(pathname: string): SystemMenuItem | null {
  if (pathname === SYSTEM_BASE || pathname === `${SYSTEM_BASE}/`) return SYSTEM_MENU[0];
  const key = pathname.startsWith(`${SYSTEM_BASE}/`) ? pathname.slice(SYSTEM_BASE.length + 1).split('/')[0] : '';
  return SYSTEM_MENU.find((m) => m.key === key) ?? null;
}

export const isSystemPath = (pathname: string) => pathname === SYSTEM_BASE || pathname.startsWith(`${SYSTEM_BASE}/`);
