-- 전전 로그인 — 대시보드 "내 정보" 에 이번 · 전 · 전전 로그인을 보여 준다 (docs/16. 화면.md §2-9)
-- 로그인할 때마다 login → login2 → login3 으로 민다. 이미 있는 계정은 다음 로그인부터 채워진다
ALTER TABLE bo_account ADD COLUMN login3_at      TEXT;
ALTER TABLE bo_account ADD COLUMN login3_ip      TEXT;
ALTER TABLE bo_account ADD COLUMN login3_ua      TEXT;
ALTER TABLE bo_account ADD COLUMN login3_country TEXT;
