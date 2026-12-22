import type { NextConfig } from 'next';

const isProd = process.env.NODE_ENV === 'production';

// 보안 응답 헤더 — 클릭재킹 · MIME 스니핑 · 리퍼러 유출 · 브라우저 권한 API 차단.
// 폐쇄망 전제: 외부 자원을 쓰지 않으므로 기본값은 'self'. HSTS 는 운영(https)에서만 건다 — 개발 http 에 큰 값을 박지 않는다.
// CSP 는 여기서 걸지 않는다 — 화면 IP 확인(src/proxy.ts → @backoffice/fe/ip-gate)이 요청마다 nonce 를 만들어 건다. 인라인 스크립트는 nonce 가 있어야 실행된다.
const securityHeaders = [
  { key: 'X-Frame-Options', value: 'DENY' },
  { key: 'X-Content-Type-Options', value: 'nosniff' },
  { key: 'Referrer-Policy', value: 'same-origin' },
  { key: 'Permissions-Policy', value: 'camera=(), microphone=(), geolocation=(), payment=()' },
  // 감사 로그의 OS · 브라우저 판 — Chrome 은 User-Agent 의 OS 판을 고정해 보내므로(예: Mac OS 10.15), 실제 판을 Client Hints 로 달라고 한다 (docs/09. 감사 로그/02. 레코드.md §1-13)
  { key: 'Accept-CH', value: 'Sec-CH-UA-Platform-Version, Sec-CH-UA-Full-Version-List' },
  { key: 'Cross-Origin-Opener-Policy', value: 'same-origin' },
  // 운영(https)에서만. 개발 http 에서는 브라우저가 무시하지만, 큰 값을 박지 않도록 아예 걸지 않는다.
  ...(isProd ? [{ key: 'Strict-Transport-Security', value: 'max-age=31536000; includeSubDomains' }] : []),
];

// 업무 화면 설정 — 빌더가 한 번만 만든다
const config: NextConfig = {
  // 운영 묶음 — 실행에 필요한 파일만 .next/standalone 에 모은다. 배포 스크립트가 releases/ 로 옮긴다 (docs/25. 배포.md §2)
  output: 'standalone',
  // 공통 라이브러리는 TypeScript 원본으로 들어온다
  transpilePackages: ['@backoffice/fe'],
  // 개발 중에는 BE(Spring Boot)로 /api 를 넘긴다. 운영은 같은 주소 아래 프록시가 나눈다
  async rewrites() {
    return [{ source: '/api/:path*', destination: `${process.env.BACKOFFICE_API ?? 'http://127.0.0.1:8080'}/api/:path*` }];
  },
  // 모든 응답에 보안 헤더를 붙인다 (docs/01. 접근 통제.md)
  async headers() {
    return [{ source: '/:path*', headers: securityHeaders }];
  },
  // 화면 서버가 /api 로 넘기는 본문 상한(기본 10MB) — 넘으면 조용히 잘린다. 업로드 상한 30MB + multipart 머리글 (docs/21. 파일 저장.md §5)
  // 전달을 기다리는 시간(기본 30초) — 내려받기 · 첨부 검사는 차례를 30초까지 기다리므로 그보다 길게 둔다 (docs/21. 파일 저장.md §5-3)
  experimental: { proxyClientMaxBodySize: '32mb', proxyTimeout: 60_000 },
  // 이미지 최적화 주소(/_next/image)를 쓰지 않는다 — 앱이 next/image 를 쓰지 않고, 남의 요청으로 서버가 이미지를 가공하지 않게 한다
  images: { unoptimized: true },
  poweredByHeader: false,
  // next dev 가 AI 도구를 알아보면 AGENTS.md 를 저절로 만든다 — 업무 저장소에 만들지 않는다
  agentRules: false,
};

export default config;
