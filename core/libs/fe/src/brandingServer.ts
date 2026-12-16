// 시스템명 · 로고 · 파비콘을 업무 서버에서 받는다 — 화면 서버 전용 (docs/16. 화면.md §1-37).
// 업무 저장소의 생성 파일 app/layout.tsx · app/manifest.ts 가 부른다. 값은 업무 서버 application.properties 의 backoffice.branding.*
// 공개 API /api/health 응답의 brand 를 쓴다 — 인증 예외 API 를 늘리지 않는다 (docs/22. 공지사항.md §5-5)
import { headers } from 'next/headers';
import { DEFAULT_BRANDING, FONT_URL, type Branding } from './brandingValue';

const HEALTH = `${process.env.BACKOFFICE_API ?? 'http://127.0.0.1:8080'}/api/health`;
/** 업무 서버가 이 시간 안에 답하지 않으면 기본값으로 그린다 — 화면이 멈추지 않게 */
const TIMEOUT_MS = 1500;
/** 받은 값을 다시 쓰는 시간 — 값은 업무 서버를 다시 기동해야 바뀐다. 화면마다 묻지 않아 감사 로그 · 요청 횟수 제한을 아낀다 */
const KEEP_MS = 5 * 60 * 1000;

let kept: { at: number; value: Branding } | null = null;

type Health = {
  brand?: { name?: string | null; logo?: string | null; favicon?: string | null; nameFont?: string | null; nameFontText?: string | null } | null;
};

/** 지금 묻고 있는 요청 — 동시에 온 화면 요청은 이것 하나를 함께 기다린다 */
let inFlight: Promise<Branding> | null = null;

/**
 * 받지 못하면 기본값. 받지 못한 결과는 기억하지 않는다 — 다음 화면에서 다시 묻는다.
 * 화면 서버를 막 띄워 기억한 값이 없을 때 페이지 · 매니페스트 · 아이콘 요청이 한꺼번에 오면 요청마다 /api/health 를 부르게 된다.
 * 1초 안 10회를 넘으면 업무 서버가 이 서버의 IP(127.0.0.1)를 공격으로 보고 자동 차단한다(2026-12-07 실제로 겪음,
 * docs/01. 접근 통제.md §2-3) — 그래서 묻는 중이면 그 결과를 함께 쓴다
 */
export async function loadBranding(): Promise<Branding> {
  if (kept && Date.now() - kept.at < KEEP_MS) return kept.value;
  if (inFlight) return inFlight;
  inFlight = fetchBranding().finally(() => {
    inFlight = null;
  });
  return inFlight;
}

async function fetchBranding(): Promise<Branding> {
  // 접속 IP 를 정하는 법은 화면 IP 확인과 같다 — 받은 X-Forwarded-For 를 그대로 넘긴다 (docs/01. 접근 통제.md §1-6)
  const h = new Headers({ 'Content-Type': 'application/json' });
  const forwarded = (await headers()).get('x-forwarded-for');
  if (forwarded) h.set('x-forwarded-for', forwarded);
  try {
    const res = await fetch(HEALTH, { method: 'POST', headers: h, body: '{}', cache: 'no-store', signal: AbortSignal.timeout(TIMEOUT_MS) });
    if (!res.ok) return DEFAULT_BRANDING;
    const b = ((await res.json()) as Health).brand;
    const name = b?.name || DEFAULT_BRANDING.name;
    const nameFont = b?.nameFont && FONT_URL.test(b.nameFont) ? b.nameFont : null;
    const value: Branding = {
      name,
      logo: dataUri(b?.logo),
      favicon: dataUri(b?.favicon),
      nameFont,
      nameFontText: nameFont && b?.nameFontText && name.includes(b.nameFontText) ? b.nameFontText : null,
    };
    kept = { at: Date.now(), value };
    return value;
  } catch {
    return DEFAULT_BRANDING;
  }
}

/** 그림은 data URI 만 받는다 — 화면의 CSP 가 img-src 'self' data: 이다 */
const dataUri = (v: string | null | undefined): string | null => (v && /^data:image\/[a-z+.-]+;base64,/.test(v) ? v : null);
