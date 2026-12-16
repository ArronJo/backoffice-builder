-- 공통 라이브러리 표 — 이력 표 bo_flyway_history (docs/13. 기술 스택.md §1-14). 업무 표는 db/migration 에 둔다
-- 시각 칸은 모두 ISO 8601 UTC 문자열(밀리초까지)이다 — 계산 SQL 은 DbTime 한 곳 (docs/13. 기술 스택.md §2-7)

CREATE TABLE bo_account (
    id                        INTEGER PRIMARY KEY AUTOINCREMENT,
    login_id                  TEXT    NOT NULL UNIQUE,                 -- 소문자 (05 §4-3), 유니크 (06 §3-7)
    password_hash             TEXT    NOT NULL,
    previous_hash_1           TEXT,                                    -- 직전 (04 §2-1)
    previous_hash_2           TEXT,                                    -- 그 전 (04 §2-2)
    role                      TEXT    NOT NULL CHECK (role IN ('PRIMARY_OWNER', 'OWNER', 'APPROVER', 'USER', 'AUDITOR')),
    role_employee_no          TEXT    NOT NULL,                        -- 등급을 줄 때의 사번 · 부서 (05 §3-15)
    role_dept_code            TEXT    NOT NULL,
    employee_no               TEXT    NOT NULL,                        -- 개인정보 아님 (07 §1-3)
    name                      TEXT    NOT NULL,                        -- 암호화하지 않는다 (07 §1-4). @Pii(NAME_KO)
    dept_code                 TEXT    NOT NULL,
    status                    TEXT    NOT NULL CHECK (status IN ('ISSUED', 'CHANGED')),  -- 발급 · 초기 비밀번호 변경 완료 (06 §4-2)
    temp_password_expires_at  TEXT,                                    -- 04 §5-8
    password_changed_at       TEXT    NOT NULL,
    failed_count              INTEGER NOT NULL DEFAULT 0,              -- 모든 비밀번호 입력창 합산 (04 §4-3)
    failures_since_login      INTEGER NOT NULL DEFAULT 0,              -- 지금 로그인 뒤로 쌓이는 실패
    failures_before_login     INTEGER NOT NULL DEFAULT 0,              -- 지난 로그인 뒤 실패 횟수 — 대시보드 공통 정보 (16 §2-9)
    locked_reason             TEXT    CHECK (locked_reason IN ('FAILED', 'DORMANT', 'ADMIN')),
    locked_at                 TEXT,
    reset_pending             INTEGER NOT NULL DEFAULT 0,              -- CLI 가 표시한 primary-owner 재설정 대기 (05 §3-2)
    created_at                TEXT    NOT NULL,
    created_by                TEXT    NOT NULL,
    login_at                  TEXT,  login_ip  TEXT,  login_ua  TEXT,  login_country  TEXT,   -- 전 로그인 (06 §4-3 · §4-5)
    login2_at                 TEXT,  login2_ip TEXT,  login2_ua TEXT,  login2_country TEXT    -- 전전 로그인
);

CREATE TABLE bo_unknown_login (
    login_id      TEXT    PRIMARY KEY,
    failed_count  INTEGER NOT NULL,
    blocked_at    TEXT,
    updated_at    TEXT    NOT NULL
);

CREATE TABLE bo_session (
    id_hash        BLOB    PRIMARY KEY,
    login_id       TEXT    NOT NULL UNIQUE,
    kind           TEXT    NOT NULL CHECK (kind IN ('LOCAL', 'AD')),
    role           TEXT    NOT NULL,
    employee_no    TEXT    NOT NULL,
    dept_code      TEXT    NOT NULL,
    dept_name      TEXT,
    name_enc       BLOB    CHECK (name_enc IS NULL OR (typeof(name_enc) = 'blob' AND length(name_enc) >= 30)),  -- AD 이름은 암호화 (03 §2-6)
    created_at     TEXT    NOT NULL,
    last_used_at   TEXT    NOT NULL,
    expires_at     TEXT    NOT NULL,   -- 마지막 사용 + 30분 과 로그인 + 6시간 중 먼저 오는 쪽 (§6-17)
    absolute_at    TEXT    NOT NULL,   -- 로그인 + 6시간 (§6-16)
    ip             TEXT    NOT NULL
);

CREATE TABLE bo_session_end (
    id_hash     BLOB PRIMARY KEY,
    reason      TEXT NOT NULL,
    new_at      TEXT,
    new_ip      TEXT,
    ended_at    TEXT NOT NULL
);

CREATE INDEX bo_session_end_at ON bo_session_end (ended_at);

CREATE TABLE bo_login_nonce (
    nonce       BLOB PRIMARY KEY,
    expires_at  TEXT NOT NULL
);

CREATE INDEX bo_login_nonce_expires ON bo_login_nonce (expires_at);

CREATE TABLE bo_registration_code (
    id          INTEGER PRIMARY KEY CHECK (id = 1),
    code_hash   BLOB    NOT NULL,
    expires_at  TEXT    NOT NULL,
    failures    INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE bo_pii_reveal (
    token         BLOB PRIMARY KEY,
    session_hash  BLOB NOT NULL,
    api           TEXT NOT NULL,
    query_hash    BLOB NOT NULL,
    expires_at    TEXT NOT NULL
);

CREATE TABLE bo_access_request (
    id                     INTEGER PRIMARY KEY AUTOINCREMENT,
    kind                   TEXT NOT NULL CHECK (kind IN ('PII_VIEW', 'FEATURE')),   -- 원문 보기 · approval: true 기능 (14 §6-6)
    target                 TEXT NOT NULL,                                           -- 화면 · 기능 이름
    requester              TEXT NOT NULL,
    requester_employee_no  TEXT NOT NULL,
    requester_dept_code    TEXT NOT NULL,
    approver               TEXT NOT NULL,
    status                 TEXT NOT NULL CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED')),
    requested_at           TEXT NOT NULL,
    decided_at             TEXT,
    expires_at             TEXT          -- 승인 + 90일 (§4-14)
);

CREATE INDEX bo_access_request_requester ON bo_access_request (requester, kind, target);

CREATE INDEX bo_access_request_approver ON bo_access_request (approver, status);

CREATE TABLE bo_access_history (
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    request_id  INTEGER,
    event       TEXT NOT NULL CHECK (event IN ('REQUEST', 'APPROVE', 'REJECT', 'VIEW')),
    actor       TEXT NOT NULL,
    target      TEXT NOT NULL,
    detail      TEXT NOT NULL,     -- JSON 문자열 — 노출 항목별 건수 등
    at          TEXT NOT NULL
);

CREATE INDEX bo_access_history_actor ON bo_access_history (actor, at);

CREATE TABLE bo_audit_outbox (
    seq         INTEGER PRIMARY KEY AUTOINCREMENT,
    record      TEXT    NOT NULL,          -- 레코드 문자열 (02. 레코드.md §4-9). JSON 전용 칸이 아니다 (§4-12)
    row_mac     TEXT    NOT NULL,
    created_at  TEXT    NOT NULL
);

CREATE TABLE bo_audit_chain (
    seq          INTEGER PRIMARY KEY,      -- 체인에 넣은 순서 (§4-18)
    record       TEXT    NOT NULL,
    prev_hash    TEXT    NOT NULL UNIQUE,  -- 체인은 하나 (§1-4)
    hash         TEXT    NOT NULL,
    -- 조회 화면 검색용 사본 (§5-8). 검증 배치가 record 와 같은지 함께 본다
    occurred_at  TEXT    NOT NULL,
    actor        TEXT    NOT NULL,
    action       TEXT    NOT NULL,
    result       TEXT    NOT NULL,
    chained_at   TEXT    NOT NULL
);

CREATE INDEX bo_audit_chain_occurred ON bo_audit_chain (occurred_at);

CREATE INDEX bo_audit_chain_actor ON bo_audit_chain (actor, occurred_at);

CREATE INDEX bo_audit_chain_action ON bo_audit_chain (action, occurred_at);

CREATE TABLE bo_chain_lock (
    id          INTEGER PRIMARY KEY CHECK (id = 1),
    owner       TEXT    NOT NULL,
    expires_at  TEXT    NOT NULL
);

CREATE TABLE bo_key_usage (
    kid    INTEGER PRIMARY KEY,
    count  INTEGER NOT NULL
);

CREATE TABLE bo_alert (
    code       TEXT PRIMARY KEY,   -- AUDIT_CHAIN_STOPPED · AUDIT_CHAIN_DELAYED · AUDIT_CHAIN_BROKEN
    message    TEXT NOT NULL,
    raised_at  TEXT NOT NULL
);

CREATE TABLE bo_chain_verify (
    id           INTEGER PRIMARY KEY CHECK (id = 1),
    verified_at  TEXT    NOT NULL,
    ok           INTEGER NOT NULL,
    first_bad    INTEGER
);

