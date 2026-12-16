// 클래스 이름 잇기 — 빈 값(false · null · undefined · '')은 건너뛴다
export function cx(...parts: (string | false | null | undefined)[]): string {
  return parts.filter(Boolean).join(' ');
}

/** 화면 낭독기에만 읽히는 글자 — Tailwind sr-only 와 같다 */
export const srOnly = 'sr-only';
