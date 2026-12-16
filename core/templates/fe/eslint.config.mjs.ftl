// 화면 린트 (docs/15. 품질 검사.md §1-1 · §1-2 · §5-1) — 빌더가 한 번만 만든다
import js from '@eslint/js';
import jsxA11y from 'eslint-plugin-jsx-a11y';
import security from 'eslint-plugin-security';
import tseslint from 'typescript-eslint';

export default tseslint.config(
  { ignores: ['.next/**', 'node_modules/**', 'next-env.d.ts'] },
  js.configs.recommended,
  ...tseslint.configs.recommended,
  jsxA11y.flatConfigs.recommended,
  security.configs.recommended,
);
