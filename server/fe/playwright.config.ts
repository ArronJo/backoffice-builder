// 화면 시험 설정 — 빌더가 한 번만 만든다. 받은 브라우저 대신 설치된 Chrome 을 쓴다 (docs/13. 기술 스택.md §1-9, 망분리)
import { defineConfig } from '@playwright/test';

export default defineConfig({
  testDir: 'e2e',
  use: { baseURL: process.env.BACKOFFICE_FE ?? 'http://localhost:13000', channel: 'chrome' },
});
