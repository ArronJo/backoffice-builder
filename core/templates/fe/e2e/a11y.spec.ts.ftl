<#noparse>// 웹 접근성 화면 검사 — 색 대비 · 이름 없는 버튼 등 (docs/15. 품질 검사.md §1-3 · §1-5). 빌더가 한 번만 만든다
import AxeBuilder from '@axe-core/playwright';
import { expect, test } from '@playwright/test';

// 로그인하지 않아도 보이는 화면. 로그인 뒤 화면은 업무 프로젝트가 시험 계정으로 더한다
for (const path of ['/login', '/oss']) {
  test(`접근성 위반이 없다 — ${path}`, async ({ page }) => {
    await page.goto(path);
    await page.waitForLoadState('networkidle');
    const result = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']).analyze();
    expect(result.violations.map((v) => `${v.id}: ${v.help} (${v.nodes.length})`)).toEqual([]);
  });
}
</#noparse>