-- 로그인 화면의 잠금 해제 요청 (docs/03. 로그인.md §2-8-1). 잠긴 계정의 주인이 비밀번호를 넣어 요청하고, owner 이상이 결재 메뉴에서 승인 · 반려한다.
-- 비밀번호가 맞고 잠긴 계정일 때만 줄이 생긴다 — 응답은 언제나 같다. 계정마다 대기는 한 줄. 7일 안에 처리되지 않거나 다른 길(사용자 관리의 해제 · 초기화 · 삭제)로
-- 풀리면 EXPIRED. 기록은 감사 로그(UNLOCK_REQUEST · ACCOUNT_UNLOCK · UNLOCK_REJECT)와 이 표에 남는다. 더하기만 한다 (docs/25. 배포.md §4-3)
CREATE TABLE bo_unlock_request (
    id              INTEGER PRIMARY KEY AUTOINCREMENT,
    login_id        TEXT    NOT NULL,                   -- 잠긴 계정 ID (소문자)
    requested_ip    TEXT    NOT NULL,                   -- 요청한 접속 IP
    requested_at    TEXT    NOT NULL,
    status          TEXT    NOT NULL,                   -- PENDING · APPROVED · REJECTED · EXPIRED
    reviewer        TEXT,
    reviewed_at     TEXT,
    reject_reason   TEXT
);
CREATE INDEX bo_unlock_request_status ON bo_unlock_request (status, requested_at);
-- 계정마다 대기 한 줄 — 동시에 온 요청도 한 줄만 남는다
CREATE UNIQUE INDEX bo_unlock_request_pending ON bo_unlock_request (login_id) WHERE status = 'PENDING';
