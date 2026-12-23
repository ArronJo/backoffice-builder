// 서버 API 부르기 — 약속은 API.md. 모든 API 는 POST · 본문 JSON · 숫자는 문자열 (API.md §1-1)
import { seal, type Sealed } from './crypto';

/** 서버 오류 — 화면은 message 를 그대로 보여 준다 (API.md §1-2) */
export class ApiError extends Error {
  readonly status: number;
  readonly code: string;
  readonly body: Record<string, unknown>;

  constructor(status: number, code: string, message: string, body: Record<string, unknown>) {
    super(message);
    this.status = status;
    this.code = code;
    this.body = body;
  }

  /** 오류 본문의 문자열 칸 (예: target · reason) */
  text(name: string): string | undefined {
    const v = Object.entries(this.body).find(([k]) => k === name)?.[1];
    return typeof v === 'string' ? v : undefined;
  }
}

/** 화면이 알아서 다른 곳으로 보내는 오류 — 부른 쪽은 문구를 따로 띄우지 않아도 된다 */
export function isRedirected(e: unknown): boolean {
  return e instanceof ApiError && REDIRECT_CODES.has(e.code);
}

const REDIRECT_CODES = new Set(['SESSION_ENDED', 'LOGIN_REQUIRED', 'PASSWORD_CHANGE_REQUIRED', 'BO_BLOCKED']);

/** 오류를 화면 문구로 */
export function messageOf(e: unknown): string {
  if (e instanceof ApiError) return e.message;
  return '처리 중 오류가 발생했습니다. 잠시 뒤 다시 시도하세요.';
}

type SessionListener = (seconds: number) => void;
let sessionListener: SessionListener | null = null;

/** 응답 헤더 Session-Expires-In(남은 초)을 받을 곳 — 세션 시계가 등록한다 (docs/03. 로그인.md §6-7) */
export function onSessionExpiresIn(fn: SessionListener | null): void {
  sessionListener = fn;
}

/** 끊긴 사유 — 로그인 화면이 안내에 쓴다 */
export type Ended = { reason: string; at: string | null; ip: string | null };

/** 끊긴 사유를 넘기는 탭 저장소 키 — 주소(?ended=)에 싣지 않는다. 주소는 방문 기록 · 프록시 로그에 남는다 (docs/03. 로그인.md §6-29-1) */
const ENDED_KEY = 'backoffice.ended';

/** 이 탭에서 로그인이 살아 있는 것을 본 적이 있다는 표시 — 쓰던 중에 끊긴 것만 사유를 안내한다 (docs/03. 로그인.md §6-29-2) */
const ALIVE_KEY = 'backoffice.alive';

/** 로그인한 화면을 한 번이라도 불러오면 부른다 */
export function markAlive(): void {
  try {
    sessionStorage.setItem(ALIVE_KEY, '1');
  } catch {
    // 저장소를 못 쓰면 끊긴 사유 안내를 하지 않는다
  }
}

/** 방금 로그인했다는 표시 — 첫 화면이 "평소와 다른 로그인" 팝업을 로그인 때 한 번만 띄우는 데 쓴다 (docs/16. 화면.md §2-9) */
const JUST_LOGGED_IN_KEY = 'backoffice.justLoggedIn';

/** 로그인 화면이 로그인에 성공하면 부른다 */
export function markJustLoggedIn(): void {
  try {
    sessionStorage.setItem(JUST_LOGGED_IN_KEY, '1');
  } catch {
    // 저장소를 못 쓰면 팝업 없이 대시보드 내 정보의 안내만 남는다
  }
}

/** 방금 로그인했는지 한 번만 읽고 지운다 — 새로 고치거나 다른 화면으로 가면 다시 뜨지 않는다 */
export function takeJustLoggedIn(): boolean {
  try {
    const v = sessionStorage.getItem(JUST_LOGGED_IN_KEY) === '1';
    sessionStorage.removeItem(JUST_LOGGED_IN_KEY);
    return v;
  } catch {
    return false;
  }
}

/** 로그인 화면으로 — 끊긴 사유 · 새 로그인의 시각 · IP 는 이 탭의 sessionStorage 로 넘긴다 (docs/03. 로그인.md §6-20 · §6-29) */
let leaving = false;

export function goLogin(ended?: { reason?: string | null; at?: string | null; ip?: string | null } | null): void {
  // 동시에 끊긴 요청 여럿이 부르면 첫 번째만 따른다 — 뒤 호출이 앞에서 남긴 사유를 지우지 않게
  if (leaving) return;
  leaving = true;
  try {
    // 처음 들어왔는데 브라우저에 남은 옛 세션이 이미 끊겨 있던 것이면 안내하지 않는다 (§6-29-2)
    const wasUsing = sessionStorage.getItem(ALIVE_KEY) === '1';
    sessionStorage.removeItem(ALIVE_KEY);
    if (ended?.reason && wasUsing) sessionStorage.setItem(ENDED_KEY, JSON.stringify({ reason: ended.reason, at: ended.at ?? null, ip: ended.ip ?? null }));
    else sessionStorage.removeItem(ENDED_KEY);
  } catch {
    // 저장소를 못 쓰면 안내 없이 로그인 화면으로만 간다
  }
  // 새로 읽어 화면 상태(원문 등)를 모두 버린다
  window.location.assign('/login');
}

/** 넘겨받은 끊긴 사유를 한 번만 읽고 지운다 — 새로 고치면 다시 보이지 않는다 */
export function takeEnded(): Ended | null {
  try {
    const raw = sessionStorage.getItem(ENDED_KEY);
    sessionStorage.removeItem(ENDED_KEY);
    if (!raw) return null;
    const v = JSON.parse(raw) as Partial<Ended>;
    if (typeof v.reason !== 'string') return null;
    return { reason: v.reason, at: typeof v.at === 'string' ? v.at : null, ip: typeof v.ip === 'string' ? v.ip : null };
  } catch {
    return null;
  }
}

/** 숫자는 문자열로 보낸다 — 따옴표 없는 숫자는 서버가 400 으로 거절한다 (API.md §1-1) */
export function toJson(body: unknown): string {
  return JSON.stringify(body ?? {}, (_k, v: unknown) => (typeof v === 'number' || typeof v === 'bigint' ? String(v) : v));
}

type Options = {
  /** 본문을 이 문자열 그대로 보낸다 — 원문 보기는 받은 query 바이트 그대로 다시 불러야 한다 (API.md §7) */
  raw?: string;
  headers?: Record<string, string>;
};

async function call(path: string, body: unknown, opts: Options): Promise<Response> {
  const res = await fetch(path, {
    method: 'POST',
    credentials: 'same-origin',
    cache: 'no-store',
    headers: { 'Content-Type': 'application/json', ...opts.headers },
    body: opts.raw ?? toJson(body),
  });
  return checked(path, res);
}

async function checked(path: string, res: Response): Promise<Response> {
  const left = res.headers.get('Session-Expires-In');
  if (left !== null && sessionListener) {
    const n = Number(left);
    if (Number.isFinite(n)) sessionListener(n);
  }
  if (!res.ok) throw await errorOf(path, res);
  return res;
}

/** 같은 API 로 파일을 이어 올리는 간격 — 서버는 1초에 10번이면 연타로 보고 IP 를 막는다 (docs/01. 접근 통제.md §2-3-1) */
const UPLOAD_GAP_MS = 150;
const nextUpload = new Map<string, number>();

/** 파일을 올린다 — multipart 경계값은 브라우저가 정하므로 Content-Type 을 적지 않는다 (docs/21. 파일 저장.md) */
export async function postForm<T>(path: string, form: FormData): Promise<T> {
  const now = Date.now();
  const at = Math.max(now, nextUpload.get(path) ?? 0);
  nextUpload.set(path, at + UPLOAD_GAP_MS);
  if (at > now) await new Promise((r) => setTimeout(r, at - now));
  const res = await checked(path, await fetch(path, { method: 'POST', credentials: 'same-origin', cache: 'no-store', body: form }));
  return (await res.json()) as T;
}

async function errorOf(path: string, res: Response): Promise<ApiError> {
  let body: Record<string, unknown> = {};
  try {
    const j: unknown = await res.json();
    if (j && typeof j === 'object') body = j as Record<string, unknown>;
  } catch {
    // JSON 이 아닌 오류(프록시 등)
  }
  const code = typeof body.code === 'string' ? body.code : 'ERROR';
  const message = typeof body.message === 'string' ? body.message : '처리 중 오류가 발생했습니다. 잠시 뒤 다시 시도하세요.';
  const e = new ApiError(res.status, code, message, body);
  if (typeof window !== 'undefined') {
    if (code === 'SESSION_ENDED') goLogin({ reason: e.text('reason'), at: e.text('at'), ip: e.text('ip') });
    else if (code === 'LOGIN_REQUIRED') goLogin();
    else if (code === 'PASSWORD_CHANGE_REQUIRED' && window.location.pathname !== '/password') window.location.assign('/password');
    // 로그인한 뒤 비밀번호를 틀려 잠기면 세션이 끊긴다 (docs/04. 비밀번호.md §4-4 · docs/07. 개인정보 처리.md §6-5)
    else if (code === 'ACCOUNT_LOCKED' && path !== '/api/auth/login') goLogin({ reason: 'LOCKED' });
    // BO 차단 — primary-owner 밖은 안내 화면으로. 로그인 화면은 그 자리에 문구를 보여 준다 (docs/22. 공지사항.md §5)
    else if (code === 'BO_BLOCKED' && path !== '/api/auth/login') window.location.assign('/maintenance');
    // 차단 IP — 화면 서버가 차단 안내 화면을 낸다 (docs/01. 접근 통제.md §2-5)
    else if (code === 'IP_BLOCKED') window.location.assign('/blocked');
  }
  return e;
}

/**
 * 같은 요청 합치기 (docs/02. API 규칙.md §4-4) — 같은 API · 같은 본문이 처리 중이거나 끝난 지 100ms 안이면
 * 새로 보내지 않고 앞 요청의 결과를 같이 받는다. 서버도 같은 요청을 거절하지만, 화면이 먼저 막아 오류가 보이지 않게 한다.
 * - 본문의 `sealed`(비밀번호 봉투)는 비교에서 뺀다 — 봉투는 보낼 때마다 암호문이 달라 같은 요청도 달라 보인다
 * - 1회용 번호 · 서버 상태는 합치지 않는다 — 부를 때마다 새 값이어야 한다
 */
export const DEDUPE_MS = 100;
const DEDUPE_EXEMPT = new Set(['/api/auth/nonce', '/api/health']);
const recent = new Map<string, { promise: Promise<unknown>; settledAt: number | null }>();

function dedupe<T>(kind: string, path: string, body: unknown, opts: Options, run: () => Promise<T>): Promise<T> {
  if (DEDUPE_EXEMPT.has(path)) return run();
  const compared = body && typeof body === 'object' && !Array.isArray(body) && 'sealed' in body ? { ...body, sealed: undefined } : body;
  // 머리글도 키에 넣는다 — 본문이 같아도 원문 보기(Pii-Reveal)와 가린 조회는 다른 요청이다
  const key = `${kind} ${path} ${toJson(opts.headers ?? {})} ${opts.raw ?? toJson(compared)}`;
  const hit = recent.get(key);
  if (hit && (hit.settledAt === null || Date.now() - hit.settledAt < DEDUPE_MS)) return hit.promise as Promise<T>;
  const entry: { promise: Promise<unknown>; settledAt: number | null } = { promise: run(), settledAt: null };
  recent.set(key, entry);
  const done = () => {
    entry.settledAt = Date.now();
    setTimeout(() => {
      if (recent.get(key) === entry) recent.delete(key);
    }, DEDUPE_MS);
  };
  entry.promise.then(done, done);
  return entry.promise as Promise<T>;
}

/** JSON 을 보내고 JSON 을 받는다 */
export function post<T>(path: string, body?: unknown, opts: Options = {}): Promise<T> {
  return dedupe('json', path, body, opts, async () => {
    const res = await call(path, body, opts);
    const text = await res.text();
    return (text ? JSON.parse(text) : {}) as T;
  });
}

/** 받는 중 — [total] 은 서버가 크기(Content-Length)를 알려 줄 때만 */
export type Progress = { received: number; total: number | null };

/** Content-Disposition 의 파일 이름 — RFC 6266 의 `filename*=UTF-8''…`(한글 이름)을 먼저 본다 */
function fileNameOf(cd: string): string {
  const star = /filename\*=UTF-8''([^;]+)/i.exec(cd);
  if (star?.[1]) {
    try {
      return decodeURIComponent(star[1]);
    } catch {
      // 잘못 인코딩된 값이면 아래 filename 을 쓴다
    }
  }
  return /filename="?([^";]+)"?/.exec(cd)?.[1] ?? 'download';
}

/**
 * 파일을 받는다 — 다운로드 (API.md §8). 요청은 한 번이고, 응답 본문을 조각(chunk) 단위로 읽으며 [onProgress] 로 받은 양을 알린다.
 * 서버는 파일 전체의 위·변조 검사를 마친 뒤에만 보낸다(docs/21. 파일 저장.md §3-6) — 조각을 나눠 요청하지 않는다
 */
export function postFile(path: string, body: unknown, onProgress?: (p: Progress) => void): Promise<{ blob: Blob; filename: string }> {
  return dedupe('file', path, body, {}, async () => {
    const res = await call(path, body, {});
    const filename = fileNameOf(res.headers.get('Content-Disposition') ?? '');
    const length = Number(res.headers.get('Content-Length'));
    const total = Number.isFinite(length) && length > 0 ? length : null;
    const type = res.headers.get('Content-Type') ?? 'application/octet-stream';
    if (!res.body) return { blob: await res.blob(), filename };
    const reader = res.body.getReader();
    const parts: Uint8Array[] = [];
    let received = 0;
    onProgress?.({ received, total });
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      parts.push(value);
      received += value.byteLength;
      onProgress?.({ received, total });
    }
    return { blob: new Blob(parts as BlobPart[], { type }), filename };
  });
}

/**
 * 연속 클릭 막기 (docs/16. 화면.md §1-22) — 같은 버튼 · 링크를 500ms 안에 다시 클릭하시거나,
 * 같은 양식을 500ms 안에 다시 제출하면 두 번째부터는 버린다. 업무 화면까지 한 곳에서 막으려고 창(window)의 캡처 단계에서 거른다.
 * 글 입력칸 · 체크박스 · 선택 상자는 거르지 않는다 — 두 번 클릭이 단어 선택 · 두 번 바꾸기라는 뜻이다.
 */
export const CLICK_GUARD_MS = 500;
const CLICKABLE = 'button, a[href], [role="button"], [role="menuitem"], [role="tab"], [role="link"], [role="row"][tabindex], input[type="submit"], input[type="button"]';
let guardInstalled = false;

export function installClickGuard(): void {
  if (guardInstalled || typeof window === 'undefined') return;
  guardInstalled = true;
  const last = new WeakMap<EventTarget, number>();
  const tooSoon = (target: EventTarget, e: Event) => {
    const now = e.timeStamp;
    const prev = last.get(target);
    if (prev !== undefined && now - prev >= 0 && now - prev < CLICK_GUARD_MS) {
      e.stopImmediatePropagation();
      e.preventDefault();
      return true;
    }
    last.set(target, now);
    return false;
  };
  window.addEventListener(
    'click',
    (e) => {
      const el = e.target instanceof Element ? e.target.closest(CLICKABLE) : null;
      if (el) tooSoon(el, e);
    },
    true,
  );
  window.addEventListener(
    'submit',
    (e) => {
      if (e.target) tooSoon(e.target, e);
    },
    true,
  );
}

/** 받은 파일을 브라우저 내려받기로 넘긴다 */
export function saveFile(blob: Blob, filename: string): void {
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  a.remove();
  URL.revokeObjectURL(url);
}

type Nonce = { nonce: string; encapsulationKey: string; expiresIn: string | number };

/**
 * 비밀번호를 봉투에 넣는다 — 봉투마다 1회용 번호를 새로 받는다 (API.md §2-3).
 * @param path 봉투를 보낼 API 경로 — AAD 가 된다
 * @param values 봉투 안 값들 (예: `{ password }`)
 */
export async function sealFor(path: string, values: Record<string, string>): Promise<Sealed> {
  const n = await post<Nonce>('/api/auth/nonce');
  return seal(n.encapsulationKey, path, JSON.stringify({ ...values, nonce: n.nonce }));
}

/** 목록 응답 (API.md §1-7) */
export type PageOf<T> = { items: T[]; page: number | string; size: number | string; total: number | string };

/** 한 페이지 건수 — 10 · 25 · 50, 기본 10 (docs/16. 화면.md §3-1) */
export const PAGE_SIZES = ['10', '25', '50'] as const;
export type PageSize = (typeof PAGE_SIZES)[number];
