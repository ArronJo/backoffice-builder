// 화면 IP 확인 — 업무 저장소의 src/proxy.ts(생성 파일)가 이것을 proxy 로 쓴다 (docs/01. 접근 통제.md §1-8).
// 화면 · 정적 파일을 내주기 전에 백엔드 /ip-check 에 묻는다. 판정(허용 목록 · 접속 IP)은 백엔드 한 곳에만 있다 — 여기에 목록을 두지 않는다.
// 백엔드가 답하지 않으면 화면을 내주지 않는다(닫히는 쪽). 서버 전용 — React 를 쓰지 않는다
import { NextResponse, type NextRequest } from 'next/server';

const GATE = `${process.env.BACKOFFICE_API ?? 'http://127.0.0.1:8080'}/ip-check`;
/** 백엔드가 이 시간 안에 답하지 않으면 막는다 */
const TIMEOUT_MS = 3000;
const IS_PROD = process.env.NODE_ENV === 'production';

/**
 * CSP — 요청마다 새 nonce 를 넣는다. 인라인 스크립트는 nonce 가 붙은 것(Next 가 만든 것 · 화면 모드 스크립트)만 실행된다.
 * 폐쇄망 전제라 외부 자원은 없다. 스타일의 'unsafe-inline' 은 React style 속성 · 차트 때문에 둔다. 개발 서버만 eval · ws 를 허용한다
 */
export function contentSecurityPolicy(nonce: string): string {
  return [
    "default-src 'self'",
    "base-uri 'self'",
    "form-action 'self'",
    "frame-ancestors 'none'",
    "object-src 'none'",
    "img-src 'self' data:",
    "font-src 'self'",
    "style-src 'self' 'unsafe-inline'",
    `script-src 'self' 'nonce-${nonce}' 'strict-dynamic'${IS_PROD ? '' : " 'unsafe-eval'"}`,
    `connect-src 'self'${IS_PROD ? '' : ' ws:'}`,
  ].join('; ');
}

/** 스크립트가 없는 안내 화면(막힌 화면)의 CSP — 스크립트를 모두 막는다 */
const STATIC_PAGE_CSP = "default-src 'none'; img-src data:; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'";

/** 화면을 내준다 — nonce 를 요청 머리글(x-nonce · CSP)로 넘겨 Next 와 layout 이 스크립트에 붙이게 하고, 같은 CSP 를 응답에 건다 */
function pass(request: NextRequest): NextResponse {
  const nonce = btoa(String.fromCharCode(...crypto.getRandomValues(new Uint8Array(18))));
  const csp = contentSecurityPolicy(nonce);
  const headers = new Headers(request.headers);
  headers.set('x-nonce', nonce);
  headers.set('content-security-policy', csp);
  const res = NextResponse.next({ request: { headers } });
  res.headers.set('Content-Security-Policy', csp);
  return res;
}

/** API 가 `IP_BLOCKED` 를 받으면 화면이 이 주소로 간다 */
const BLOCKED_PATH = '/blocked';
/**
 * 파비콘 — 앱의 기본 파비콘 /icon.svg(템플릿 core/templates/fe/public/icon.svg.ftl)와 같은 모양을 HTML 안에 넣는다.
 * 막힌 IP 는 /icon.svg 도 받을 수 없고 외부 요청도 하지 않는다 (망분리)
 */
const ICON =
  'data:image/svg+xml,%3Csvg xmlns=%22http://www.w3.org/2000/svg%22 viewBox=%220 0 32 32%22 width=%2232%22 height=%2232%22%3E %3Crect width=%2232%22 height=%2232%22 rx=%227%22 fill=%22%231D1F23%22/%3E %3Cpath fill=%22%23FFFFFF%22 fill-rule=%22evenodd%22 d=%22M9 6.5H17.6C21 6.5 22.8 8.4 22.8 11C22.8 12.8 21.9 14.1 20.4 14.8C22.4 15.4 23.6 17 23.6 19.3C23.6 22.9 21.3 25.5 17.5 25.5H9Z M13 10V14.1H17C18.4 14.1 19.2 13.4 19.2 12.1C19.2 10.8 18.4 10 17 10Z M13 17.3V22H17.3C18.9 22 19.8 21.2 19.8 19.6C19.8 18.1 18.9 17.3 17.3 17.3Z%22/%3E %3C/svg%3E';

export async function ipGate(request: NextRequest): Promise<NextResponse> {
  // 접속 IP 를 정하는 법은 API 와 같다 — 받은 X-Forwarded-For 를 그대로 넘기고, 백엔드가 신뢰 프록시 설정으로 읽는다 (§1-6)
  const headers = new Headers();
  const forwarded = request.headers.get('x-forwarded-for');
  if (forwarded) headers.set('x-forwarded-for', forwarded);
  let status = 0;
  let body = '';
  try {
    const res = await fetch(GATE, { method: 'GET', headers, cache: 'no-store', redirect: 'manual', signal: AbortSignal.timeout(TIMEOUT_MS) });
    status = res.status;
    body = status === 403 ? await res.text() : '';
  } catch {
    status = 0;
  }
  // 차단 안내 주소 — 막힌 IP 는 어느 주소로 와도 안내를 받는다. 막히지 않았으면 첫 화면으로 보낸다 (§2-5)
  if (status === 204) return request.nextUrl.pathname === BLOCKED_PATH ? NextResponse.redirect(new URL('/', request.url), 302) : pass(request);
  const block = status === 403 ? blockInfo(body) : null;
  if (block) return blockedPage(block);
  return status === 403
    ? blocked(403, '접속이 허용되지 않은 위치입니다', '지금 접속하신 위치(IP)에서는 백오피스를 쓰실 수 없습니다. 접속이 필요하시면 관리자에게 문의하세요.')
    : blocked(503, '서버에 연결할 수 없습니다', '접속 위치를 확인하지 못해 화면을 열지 않았습니다. 잠시 뒤 다시 시도하세요.');
}

type BlockInfo = { ip: string; blockedAt: string };

/** 백엔드의 차단 응답 `{"code":"BLOCKED","ip":…,"blockedAt":…}` — 아니면 null (§2-5) */
function blockInfo(body: string): BlockInfo | null {
  try {
    const j: unknown = JSON.parse(body);
    if (!j || typeof j !== 'object') return null;
    const o = j as Record<string, unknown>;
    if (o.code !== 'BLOCKED') return null;
    return { ip: typeof o.ip === 'string' ? o.ip : '', blockedAt: typeof o.blockedAt === 'string' ? o.blockedAt : '' };
  } catch {
    return null;
  }
}

const esc = (s: string) => s.replace(/[&<>"']/g, (c) => `&#${c.charCodeAt(0)};`);

/** 한국 시각 `2026-11-20 10:02:27` — 읽지 못하면 받은 값 그대로 */
function kst(iso: string): string {
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso;
  return new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Seoul', dateStyle: 'short', timeStyle: 'medium' }).format(d);
}

/** 차단 안내 — 접속 IP · 차단 시각을 보이고 관리자에게 문의하게 한다. 사유는 보이지 않는다 */
function blockedPage(b: BlockInfo): NextResponse {
  const row = (k: string, v: string) =>
    `<div style="display:flex;justify-content:space-between;gap:16px;padding:10px 14px"><span style="color:#868E96">${k}</span><span style="font-family:ui-monospace,SFMono-Regular,Menlo,Consolas,monospace;font-weight:600;color:#C92A2A">${esc(v)}</span></div>`;
  const text = `<p style="margin:0 0 20px;line-height:1.65;color:#495057">이 위치(IP)에서 공격으로 보이는 요청이 감지되어 접속이 차단되었습니다.</p>
<div style="background:#FFF5F5;border:1px solid #FFE3E3;border-radius:10px;margin:0 0 20px;text-align:left;font-size:14px">${row('접속 IP', b.ip)}<div style="height:1px;background:#FFE3E3"></div>${row('차단 시각', kst(b.blockedAt))}</div>
<p style="margin:0;line-height:1.65;color:#495057;font-size:14px"><b>관리자에게 문의하세요.</b> 위의 접속 IP 와 차단 시각을 알려 주시면 관리자가 차단 IP 관리 화면에서 확인하고 풀 수 있습니다.</p>`;
  return page(403, '접속이 차단되었습니다', text, 'blocked');
}

/** 막힌 화면 — 외부 자원 없이 글자 · 그림만 (망분리). 서버 무응답이면 다시 시도 버튼을 둔다 — 스크립트 없이 같은 주소를 다시 연다 */
function blocked(status: number, title: string, text: string): NextResponse {
  const retry =
    status === 503
      ? `<a href="" style="display:inline-block;margin-top:24px;padding:10px 20px;border-radius:8px;background:#1C3A6B;color:#fff;font-weight:600;font-size:14px;text-decoration:none">다시 시도</a>`
      : '';
  return page(status, title, `<p style="margin:0;line-height:1.65;color:#495057">${text}</p>${retry}`, status === 503 ? 'down' : 'denied');
}

type Kind = 'down' | 'denied' | 'blocked';

/** 상태 그림 — 글꼴 없이 경로로 그린다 (망분리). 색은 [Kind] 마다: 서버 무응답 주황 · 허용 밖 파랑 · 차단 빨강 */
const KIND: Record<Kind, { fg: string; bg: string; icon: string }> = {
  // 오류 — 원 안의 느낌표
  down: {
    fg: '#E8590C',
    bg: '#FFF4E6',
    icon: '<circle cx="12" cy="12" r="9"/><path d="M12 7.5v5.5"/><circle cx="12" cy="16.5" r="0.6" fill="currentColor"/>',
  },
  // 자물쇠
  denied: {
    fg: '#1C7ED6',
    bg: '#E7F5FF',
    icon: '<rect x="5" y="10.5" width="14" height="10" rx="2"/><path d="M8 10.5V7.5a4 4 0 0 1 8 0v3"/><path d="M12 14.5v2.5"/>',
  },
  // 금지 표시
  blocked: { fg: '#E03131', bg: '#FFF5F5', icon: '<circle cx="12" cy="12" r="9"/><path d="M5.6 5.6l12.8 12.8"/>' },
};

/** 화면 틀 — [inner] 는 이미 HTML 이다. 오류 코드 · 시각을 맨 아래에 작게 둔다 (문의할 때 쓴다) */
function page(status: number, title: string, inner: string, kind: Kind): NextResponse {
  const k = kind === 'down' ? KIND.down : kind === 'denied' ? KIND.denied : KIND.blocked;
  const now = kst(new Date().toISOString());
  const html = `<!doctype html><html lang="ko"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><title>${title}</title><link rel="icon" type="image/svg+xml" href="${ICON}"></head>
<body style="margin:0;min-height:100vh;display:grid;place-items:center;background:#F1F3F5;font-family:'Pretendard Variable',Pretendard,-apple-system,BlinkMacSystemFont,system-ui,'Apple SD Gothic Neo','Noto Sans KR','Malgun Gothic',sans-serif;color:#212529;font-size:15px;word-break:keep-all">
<main style="box-sizing:border-box;width:min(440px,calc(100vw - 32px));padding:40px 32px 28px;background:#fff;border:1px solid #E9ECEF;border-top:4px solid ${k.fg};border-radius:14px;box-shadow:0 8px 24px rgba(33,37,41,.06);text-align:center">
<div style="width:64px;height:64px;margin:0 auto 20px;border-radius:50%;display:grid;place-items:center;background:${k.bg};color:${k.fg}"><svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" width="32" height="32" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" role="img" aria-label="오류">${k.icon}</svg></div>
<h1 style="margin:0 0 12px;font-size:22px;font-weight:700;letter-spacing:-0.01em">${title}</h1>${inner}
<p style="margin:28px 0 0;padding-top:16px;border-top:1px solid #F1F3F5;font-size:12px;color:#ADB5BD;font-family:ui-monospace,SFMono-Regular,Menlo,Consolas,monospace">오류 코드 ${status} · ${now}</p></main></body></html>`;
  return new NextResponse(html, { status, headers: { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store', 'Content-Security-Policy': STATIC_PAGE_CSP } });
}
