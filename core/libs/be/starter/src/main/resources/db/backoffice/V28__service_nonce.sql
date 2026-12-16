-- 서비스 서버 API 의 1회용 값 (docs/24. 개인정보 유출 공지/02. 서비스 서버 API.md §2-4) — 서버 메모리가 아니라 DB 에 둔다.
-- 서버가 여러 대여도 같은 값을 두 번 받지 않고, 재기동해도 기억이 남는다. 창이 지난 값은 받을 때마다 지운다
CREATE TABLE bo_service_nonce (
    nonce       TEXT    PRIMARY KEY CHECK (length(nonce) BETWEEN 16 AND 64),
    expires_at  INTEGER NOT NULL                     -- 유닉스 초. 이때까지 같은 값을 받지 않는다
);
CREATE INDEX bo_service_nonce_expires ON bo_service_nonce (expires_at);
