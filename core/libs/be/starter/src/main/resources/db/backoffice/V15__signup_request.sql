-- 로그인 화면의 가입 요청 (docs/06. 사용자 관리.md §5). 로그인 없이 요청을 남기고, primary-owner 가 결재 메뉴에서 승인 · 반려한다.
-- 승인하면 그때 계정을 만들고 임시 비밀번호를 발급한다 — 요청에는 비밀번호가 없다. 7일 안에 처리되지 않으면 EXPIRED.
-- 기록은 감사 로그(SIGNUP_REQUEST · SIGNUP_APPROVE · SIGNUP_REJECT)와 이 표에 남는다
CREATE TABLE bo_signup_request (
    id              INTEGER PRIMARY KEY AUTOINCREMENT,
    login_id        TEXT    NOT NULL,                   -- 요청한 ID (소문자)
    employee_no     TEXT    NOT NULL,
    name            TEXT    NOT NULL,
    dept_code       TEXT    NOT NULL,
    reason          TEXT    NOT NULL,                   -- 요청 사유
    requested_ip    TEXT    NOT NULL,                   -- 요청한 접속 IP
    requested_at    TEXT    NOT NULL,
    status          TEXT    NOT NULL,                   -- PENDING · APPROVED · REJECTED · EXPIRED
    role            TEXT,                               -- 승인할 때 준 등급
    reviewer        TEXT,
    reviewed_at     TEXT,
    reject_reason   TEXT
);
CREATE INDEX bo_signup_request_status ON bo_signup_request (status, requested_at);
CREATE INDEX bo_signup_request_login ON bo_signup_request (login_id, status);
