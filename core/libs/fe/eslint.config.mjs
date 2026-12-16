// 라이브러리 린트 — 업무 화면과 같은 규칙 (docs/15. 품질 검사.md §1-1 · §1-2 · §5-1)
import js from '@eslint/js';
import jsxA11y from 'eslint-plugin-jsx-a11y';
import security from 'eslint-plugin-security';
import tseslint from 'typescript-eslint';

export default tseslint.config(
  { ignores: ['node_modules/**'] },
  js.configs.recommended,
  ...tseslint.configs.recommended,
  jsxA11y.flatConfigs.recommended,
  security.configs.recommended,
);
