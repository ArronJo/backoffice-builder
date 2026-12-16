-- 장기 미사용 기간을 다시 세기 시작한 시각 — 관리자 잠금 해제 · 비밀번호 초기화 · CLI 재설정 때 넣는다 (docs/06. 사용자 관리.md §2-1).
-- 미사용 기준 시각 = 마지막 로그인(없으면 만든 때)과 이 값 중 늦은 것. 비어 있으면 이 값은 보지 않는다
ALTER TABLE bo_account ADD COLUMN idle_reset_at TEXT;
