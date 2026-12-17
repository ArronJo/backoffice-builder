-- 감사 로그 키 번호 — 줄마다 hash · row_mac 을 계산한 키의 kid 를 적는다 (docs/09. 감사 로그/02. 레코드.md §4, 2026-12-17).
-- 더하기만 한다 (docs/25. 배포.md §4-3). 이미 있는 줄은 비워 둔다 — 남은 줄은 한 바이트도 바꾸지 않는다 (01. 요구사항.md §5-4).
-- 빈 칸은 서버가 길이로 정한다: 64자 = 옛 HMAC-SHA256 키, 96자 = 가장 작은 HMAC-SHA384 kid (AuditChainHasher.kidOf).
ALTER TABLE bo_audit_chain ADD COLUMN kid INTEGER;
ALTER TABLE bo_audit_outbox ADD COLUMN kid INTEGER;
