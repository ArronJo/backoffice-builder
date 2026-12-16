-- 공지사항 — 종류 · 로그인 팝업 · 채널, 계정별 팝업 상태 (docs/22. 공지사항.md)
ALTER TABLE notice ADD COLUMN kind TEXT;
ALTER TABLE notice ADD COLUMN popup TEXT;
ALTER TABLE notice ADD COLUMN channels TEXT;

CREATE TABLE notice_popup_state (
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    number     TEXT NOT NULL,
    login_id   TEXT NOT NULL,
    scope_key  TEXT NOT NULL,   -- S:<세션 해시> 이번 로그인에서 닫음 · D:<YYYY-MM-DD> 오늘 하루 보지 않기 (한국 시간)
    created_at TEXT NOT NULL,
    UNIQUE (number, login_id, scope_key)
);
CREATE INDEX notice_popup_state_login ON notice_popup_state (login_id, scope_key);
CREATE INDEX notice_popup_state_created ON notice_popup_state (created_at);
