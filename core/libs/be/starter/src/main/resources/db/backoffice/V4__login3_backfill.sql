-- 전전 로그인 채우기 — V3 로 칸을 더하기 전부터 있던 계정은 전전 로그인이 비어 있다 (docs/16. 화면.md §2-9).
-- 감사 로그의 로그인 성공 기록(action = LOGIN, result = SUCCESS)에서 전 로그인(login2_at)보다 1초 넘게 앞선 가장 최근 것을 쓴다.
--   1초: 계정 표의 시각과 감사 로그의 시각은 같은 로그인이어도 몇 ms 다르다 — 같은 로그인을 잡지 않게
-- 접속 IP 는 기록에 client.ip 가 있을 때만 (2026-11-18 전 기록에는 없다). 브라우저(login3_ua) · 나라는 감사 로그에 원본이 없어 비워 둔다.
-- 감사 로그는 읽기만 한다.
UPDATE bo_account
SET login3_at = (
        SELECT c.occurred_at FROM bo_audit_chain c
        WHERE c.action = 'LOGIN' AND c.result = 'SUCCESS' AND c.actor = bo_account.login_id
          AND c.occurred_at < strftime('%Y-%m-%dT%H:%M:%fZ', bo_account.login2_at, '-1 seconds')
        ORDER BY c.seq DESC LIMIT 1),
    login3_ip = (
        SELECT json_extract(c.record, '$.client.ip') FROM bo_audit_chain c
        WHERE c.action = 'LOGIN' AND c.result = 'SUCCESS' AND c.actor = bo_account.login_id
          AND c.occurred_at < strftime('%Y-%m-%dT%H:%M:%fZ', bo_account.login2_at, '-1 seconds')
        ORDER BY c.seq DESC LIMIT 1)
WHERE login2_at IS NOT NULL AND login3_at IS NULL;
