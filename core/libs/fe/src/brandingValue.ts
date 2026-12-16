// 시스템명 · 로고 · 파비콘 값 (docs/16. 화면.md §1-37) — 화면 서버(brandingServer.ts)와 브라우저(branding.tsx)가 함께 쓴다.
// 'use client' 파일에 두면 화면 서버 쪽에서는 값이 아니라 참조로 들어오므로 따로 둔다
export type Branding = {
  name: string;
  logo: string | null;
  favicon: string | null;
  /** 시스템명 글꼴 주소 — 화면 서버 public/ 아래 (예: /fonts/BrandB.ttf) */
  nameFont: string | null;
  /** 그 글꼴을 입힐 이름 안의 글자. null 이면 이름 전체 */
  nameFontText: string | null;
};

/** 설정이 없을 때 — 이름 backoffice · 기본 'B' 표시 · 기본 파비콘 /icon.svg · 기본 글꼴 */
export const DEFAULT_BRANDING: Branding = { name: 'backoffice', logo: null, favicon: null, nameFont: null, nameFontText: null };

/** 글꼴 주소 — 같은 서버 경로만. 업무 서버가 기동할 때 같은 규칙으로 검사한다(Branding.kt FONT_URL). CSS 안에 들어가므로 여기서 한 번 더 본다 */
export const FONT_URL = /^\/(?!.*\.\.)[A-Za-z0-9._/-]+\.(woff2|woff|ttf|otf)$/;
