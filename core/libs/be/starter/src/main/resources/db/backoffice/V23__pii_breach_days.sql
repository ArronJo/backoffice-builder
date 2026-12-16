-- 개인정보 유출 공지의 게시 일수 — 종료 일시는 시작 + 일수로 서버가 계산한다. 시행령 제39조③ "30일 이상" (사용자 요청 2026-12-07)
ALTER TABLE bo_pii_breach ADD COLUMN post_days INTEGER NOT NULL DEFAULT 30 CHECK (post_days >= 30);
