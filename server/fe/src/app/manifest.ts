// 생성된 파일 — 고치지 말 것 (docs/14. 빌더 구조.md §3-3)
// 웹 앱 매니페스트 — 브라우저가 "앱으로 설치" 를 보여 준다 (docs/16. 화면.md §1-27). Next.js 가 /manifest.webmanifest 로 내준다.
// 설치는 HTTPS 또는 localhost 에서만 된다. 오프라인 · 푸시 알림은 넣지 않는다 — 응답을 기기에 남기지 않고(no-store) 외부 푸시 서버를 쓰지 않는다 (망분리)
// 이름 · 아이콘은 탭 제목 · 파비콘과 같다 — 업무 서버 설정(backoffice.branding.*), 없으면 backoffice · /icon.svg (docs/16. 화면.md §1-37). 설치한 앱 창의 맨 위 막대(theme_color)는 흰색 (사용자 요청, 2026-11-20)
import type { MetadataRoute } from 'next';
import { loadBranding } from '@backoffice/fe/branding-server';

export default async function manifest(): Promise<MetadataRoute.Manifest> {
  const b = await loadBranding();
  const icon = b.favicon ?? b.logo;
  return {
    name: b.name,
    short_name: b.name,
    start_url: '/',
    scope: '/',
    display: 'standalone',
    background_color: '#F1F3F5',
    theme_color: '#FFFFFF',
    icons: [icon ? { src: icon, sizes: 'any', purpose: 'any' } : { src: '/icon.svg', sizes: 'any', type: 'image/svg+xml', purpose: 'any' }],
  };
}
