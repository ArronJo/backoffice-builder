// 생성된 파일 — 고치지 말 것 (docs/14. 빌더 구조.md §3-3). 화면도 IP 허용 목록으로 막는다 (docs/01. 접근 통제.md §1-8)
// /api 는 백엔드가 직접 막으므로 빼고, 빌드된 JS · CSS 묶음(_next/static)만 뺀다. 화면 · public 파일은 모두 확인한다
// 개발 도구 연결(웹소켓 /_next/hmr)은 Next 가 proxy 보다 먼저 받으므로 여기서 빼지 않는다 — 운영에 없는 주소를 빼면 그 주소는 IP 확인 없이 404 화면을 낸다
export { ipGate as proxy } from '@backoffice/fe/ip-gate';

export const config = {
  matcher: ['/((?!api/|_next/static/).*)'],
};
