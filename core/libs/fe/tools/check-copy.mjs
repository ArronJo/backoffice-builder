// 화면 문구 검사 — 사용자에게 보이는 한글 문구가 존댓말(~합니다 · ~하세요)인지 본다 (docs/16. 화면.md §5).
// 문서체("~한다") · "누르면" 이 남아 있으면 실패한다. 주석은 보지 않는다. npm run lint 가 부른다.
import { readdirSync, readFileSync } from 'node:fs';
import { basename, join } from 'node:path';
import { fileURLToPath } from 'node:url';

// .pathname 은 Windows 에서 `/C:/…` 이고 한글 · 빈칸이 %XX 로 남아 폴더를 찾지 못한다
const SRC = fileURLToPath(new URL('../src/', import.meta.url));
const SKIP = new Set(['avatarImages.ts']);
// 따옴표 · 백틱 안의 글자, JSX 태그 사이의 글자 중 한글이 있는 것
const TEXT = /'([^']*[가-힣][^']*)'|"([^"]*[가-힣][^"]*)"|`([^`]*[가-힣][^`]*)`|>([^<>{}]*[가-힣][^<>{}]*)</g;
const PLAIN = /(?<!니)다[.)]?$|(?<!니)다 —|(?<!니)다\s*\(|한다|된다|있다|없다|쓴다|둔다|본다|않는다|준다/;
const POLITE = /니다|세요|습니까/;
const WORDS = [[/누르면|눌러|누를|누른/, '"클릭" 으로 씁니다 (클릭하시면 · 클릭할 때)']];

const problems = [];
// 하위 폴더(ui/ 등)까지 본다
for (const name of readdirSync(SRC, { recursive: true })) {
  if (!/\.(ts|tsx)$/.test(name) || SKIP.has(basename(name))) continue;
  readFileSync(join(SRC, name), 'utf8')
    .split('\n')
    .forEach((line, i) => {
      const s = line.trim();
      if (s.startsWith('//') || s.startsWith('*') || s.startsWith('/*') || s.startsWith('{/*')) return;
      const texts = [...line.matchAll(TEXT)].map((m) => (m[1] ?? m[2] ?? m[3] ?? m[4]).trim());
      // 여러 줄 JSX 의 글자 줄 — 태그 · 따옴표 없이 한글만 있는 줄
      if (texts.length === 0 && /[가-힣]/.test(s) && !/['"`<>{}=;]/.test(s)) texts.push(s);
      for (const t of texts) {
        if (PLAIN.test(t) && !POLITE.test(t)) problems.push(`${name}:${i + 1}: 존댓말이 아닙니다 — ${t}`);
        for (const [re, hint] of WORDS) if (re.test(t)) problems.push(`${name}:${i + 1}: ${hint} — ${t}`);
      }
    });
}
if (problems.length > 0) {
  console.error(`화면 문구 검사 실패 — ${problems.length}건 (docs/16. 화면.md §5)`);
  for (const p of problems) console.error('  ' + p);
  process.exit(1);
}
console.log('화면 문구 검사 통과');
