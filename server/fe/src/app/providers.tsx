// 생성된 파일 — 고치지 말 것 (docs/14. 빌더 구조.md §3-3)
'use client';
// 화면 모드 감시(ThemeBridge — OS 설정이 바뀌면 따라간다)와 시스템명 · 로고를 모든 화면에 건넨다 (docs/16. 화면.md §1-37).
// 생김새는 UI Pattern Atlas 디자인(Tailwind CSS 4 + 토큰)이고 layout 이 '@backoffice/fe/styles.css' 를 싣는다
import { BrandingProvider, ThemeBridge, type Branding } from '@backoffice/fe';
import type { ReactNode } from 'react';

export function Providers({ branding, children }: { branding: Branding; children: ReactNode }) {
  return (
    <>
      <ThemeBridge />
      <BrandingProvider value={branding}>{children}</BrandingProvider>
    </>
  );
}
