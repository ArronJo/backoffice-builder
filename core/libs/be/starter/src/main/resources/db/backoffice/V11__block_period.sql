-- 차단 기간 (docs/22. 공지사항.md §5-13) — 한국 시간 YYYY-MM-DDTHH:mm. 비우면 그쪽 제한이 없다. 지금은 서비스 차단만 쓴다
ALTER TABLE bo_block ADD COLUMN start_at TEXT;
ALTER TABLE bo_block ADD COLUMN end_at TEXT;
