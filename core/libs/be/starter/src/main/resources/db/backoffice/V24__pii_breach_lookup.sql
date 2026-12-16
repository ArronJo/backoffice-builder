-- 개인정보 유출 공지의 본인 조회 버튼 — 공지문 안의 버튼을 누르면 서비스의 본인 조회 화면으로 간다 (사용자 요청 2026-12-07)
ALTER TABLE bo_pii_breach ADD COLUMN lookup_on INTEGER NOT NULL DEFAULT 0 CHECK (lookup_on IN (0, 1));
ALTER TABLE bo_pii_breach ADD COLUMN lookup_label TEXT;
ALTER TABLE bo_pii_breach ADD COLUMN lookup_url TEXT;  -- https 주소 또는 / 로 시작하는 서비스 안 경로
