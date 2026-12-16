-- 공지 (BO · 서비스) · 계정별 팝업 상태 · 차단 (docs/22. 공지사항.md)
CREATE TABLE bo_notice (
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    number     TEXT NOT NULL UNIQUE,
    audience   TEXT NOT NULL CHECK (audience IN ('BO', 'SERVICE')),
    kind       TEXT NOT NULL CHECK (kind IN ('URGENT', 'NORMAL')),
    status     TEXT NOT NULL CHECK (status IN ('DRAFT', 'PUBLISHED')),
    title      TEXT NOT NULL,
    content    TEXT NOT NULL,   -- 에디터 문서(JSON). 서버가 허용 목록으로 다시 만든 값만 저장한다. HTML 이 아니다
    popup      TEXT NOT NULL CHECK (popup IN ('SHOW', 'HIDE')),
    channels   TEXT NOT NULL,
    created_at TEXT NOT NULL,
    created_by TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    updated_by TEXT NOT NULL
);
CREATE INDEX bo_notice_list ON bo_notice (audience, status, id);

CREATE TABLE bo_notice_popup_state (
    number     TEXT NOT NULL,
    login_id   TEXT NOT NULL,
    scope_key  TEXT NOT NULL,   -- S:<세션 해시> 이번 로그인에서 닫음 · D:<YYYY-MM-DD> 오늘 하루 보지 않기 (한국 시간)
    created_at TEXT NOT NULL,
    PRIMARY KEY (number, login_id, scope_key)
);
CREATE INDEX bo_notice_popup_state_created ON bo_notice_popup_state (created_at);

CREATE TABLE bo_block (
    scope      TEXT PRIMARY KEY CHECK (scope IN ('BO', 'SERVICE')),
    active     INTEGER NOT NULL CHECK (active IN (0, 1)),
    title      TEXT NOT NULL,
    message    TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    updated_by TEXT NOT NULL
);
