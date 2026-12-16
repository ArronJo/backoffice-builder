// 생성된 파일 — 고치지 말 것 (docs/14. 빌더 구조.md §3-3)
// 화면 생김새 — UI Pattern Atlas 디자인(Tailwind CSS 4 + 토큰 + Pretendard 웹폰트). 글꼴 파일도 이 앱이 함께 내보낸다 (postcss.config.mjs)
import '@backoffice/fe/styles.css';
import type { Metadata } from 'next';
import { headers } from 'next/headers';
import Script from 'next/script';
import type { ReactNode } from 'react';
import { loadBranding } from '@backoffice/fe/branding-server';
import { themeInitScript } from '@backoffice/fe/theme-script';
import { Providers } from './providers';

// 탭 제목 · 파비콘은 업무 서버 설정(backoffice.branding.*)을 따른다. 없으면 backoffice · 기본 파비콘 /icon.svg (docs/16. 화면.md §1-37)
export async function generateMetadata(): Promise<Metadata> {
  const b = await loadBranding();
  return { title: b.name, icons: { icon: b.favicon ?? b.logo ?? '/icon.svg' } };
}

export default async function RootLayout({ children }: { children: ReactNode }) {
  const branding = await loadBranding();
  // CSP nonce — 화면 IP 확인(src/proxy.ts)이 요청마다 만들어 x-nonce 로 넘긴다. nonce 가 없는 인라인 스크립트는 브라우저가 실행하지 않는다
  const nonce = (await headers()).get('x-nonce') ?? undefined;
  return (
    // 화면 모드 — 첫 그림 전에 저장된 선택 · OS 설정으로 html 에 data-theme 를 붙인다(인라인 스크립트, 라이브러리의 고정 문자열). 안 그러면 다크에서 흰 화면이 번쩍인다
    // suppressHydrationWarning — 스크립트가 바꾼 data-theme 의 서버 · 브라우저 차이를 넘긴다.
    // 스크립트는 next/script beforeInteractive 로 싣는다 — 화면 코드에 HTML 주입 속성을 쓰지 않는다 (docs/22. 공지사항.md §4-3)
    <html lang="ko" suppressHydrationWarning>
      <head>
        <Script id="theme-init" strategy="beforeInteractive" nonce={nonce}>
          {themeInitScript}
        </Script>
      </head>
      <body style={{ margin: 0 }}>
        <Providers branding={branding}>{children}</Providers>
      </body>
    </html>
  );
}
