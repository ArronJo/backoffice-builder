// 생성된 파일 — 고치지 말 것 (docs/14. 빌더 구조.md §3-3). 공통 화면은 @backoffice/fe 가 그린다
'use client';
import { AppShell, LoginNotices } from '@backoffice/fe';
import type { ReactNode } from 'react';

export default function Layout({ children }: { children: ReactNode }) {
  return <AppShell overlay={<LoginNotices base="/api/bo-notice" />}>{children}</AppShell>;
}
