// 비밀번호 봉투 — 화면의 암호화 코드는 이 파일에만 둔다 (docs/03. 로그인.md §5-10, API.md §2-4).
// ML-KEM-1024 는 @noble/post-quantum 으로 한다. Web Crypto 의 ML-KEM 은 쓰지 않는다 (§5-9).
// AES-256-GCM 은 Web Crypto 로 한다 — 브라우저가 검증해 온 구현이다. Web Crypto 의 ML-KEM 이 정식 기능이 되면 이 파일만 바꾼다.
import { ml_kem1024 } from '@noble/post-quantum/ml-kem.js';

/** 봉투 — 모두 base64url(패딩 없음). kem = ML-KEM-1024 암호문(1568바이트), iv = 12바이트, data = 암호문 + 태그(128비트) */
export type Sealed = { kem: string; iv: string; data: string };

/** 서버가 내려준 캡슐화 키 길이 — ML-KEM-1024 (FIPS 203, 2026-12-17 768 에서 올림) */
const ENCAPSULATION_KEY_BYTES = 1568;
const IV_BYTES = 12;
const TAG_BITS = 128;

/** base64url 인코딩, 끝의 `=` 없음 (RFC 4648 §5) */
export function toBase64Url(bytes: Uint8Array): string {
  let s = '';
  for (const b of bytes) s += String.fromCharCode(b);
  return btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

/** base64url 디코딩 — 패딩이 없어도 읽는다 */
export function fromBase64Url(text: string): Uint8Array<ArrayBuffer> {
  const b64 = text.replace(/-/g, '+').replace(/_/g, '/');
  const bin = atob(b64 + '='.repeat((4 - (b64.length % 4)) % 4));
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out.set([bin.charCodeAt(i)], i);
  return out;
}

/**
 * 평문(JSON 문자열)을 봉투에 넣는다.
 * 1. 서버의 캡슐화 키로 새 비밀값(32바이트)을 감싼다 — 봉투마다 새로 (§5-11)
 * 2. 그 비밀값을 AES-256-GCM 키로 쓰고, iv 12바이트 난수, AAD = 부르는 API 경로의 UTF-8 (API.md §2-2)
 * @param encapsulationKey `/api/auth/nonce` 의 encapsulationKey
 * @param aad 부르는 API 경로 (예: `/api/auth/login`) — 다른 API 로 옮긴 봉투는 서버에서 열리지 않는다
 */
export async function seal(encapsulationKey: string, aad: string, plain: string): Promise<Sealed> {
  const ek = fromBase64Url(encapsulationKey);
  if (ek.length !== ENCAPSULATION_KEY_BYTES) throw new Error('캡슐화 키 길이가 맞지 않습니다.');
  const { cipherText, sharedSecret } = ml_kem1024.encapsulate(ek);
  const secret = new Uint8Array(sharedSecret);
  try {
    const key = await crypto.subtle.importKey('raw', secret, { name: 'AES-GCM' }, false, ['encrypt']);
    const iv = crypto.getRandomValues(new Uint8Array(IV_BYTES));
    const enc = new TextEncoder();
    const data = await crypto.subtle.encrypt({ name: 'AES-GCM', iv, additionalData: enc.encode(aad), tagLength: TAG_BITS }, key, enc.encode(plain));
    return { kem: toBase64Url(cipherText), iv: toBase64Url(iv), data: toBase64Url(new Uint8Array(data)) };
  } finally {
    // 비밀값을 메모리에 남겨 두지 않는다
    secret.fill(0);
    sharedSecret.fill(0);
  }
}
