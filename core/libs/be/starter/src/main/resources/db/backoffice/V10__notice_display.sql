-- 공지 노출 설정 (docs/22. 공지사항.md §2)
-- listed: 목록 노출. HIDE 면 작성 권한자 밖에는 목록 · 상세 · 팝업 모두 보이지 않는다 (삭제가 아니다)
ALTER TABLE bo_notice ADD COLUMN listed TEXT NOT NULL DEFAULT 'SHOW' CHECK (listed IN ('SHOW', 'HIDE'));
-- 팝업 노출 기간 — 한국 시간 YYYY-MM-DDTHH:mm. 비우면 그쪽 제한이 없다. 종료 시각이 되면 내려간다
ALTER TABLE bo_notice ADD COLUMN popup_start TEXT;
ALTER TABLE bo_notice ADD COLUMN popup_end TEXT;
-- 지금까지 긴급공지는 팝업 값과 상관없이 떴다. 이제 값을 따르므로 기존 긴급공지가 내려가지 않게 맞춘다
UPDATE bo_notice SET popup = 'SHOW' WHERE kind = 'URGENT';
