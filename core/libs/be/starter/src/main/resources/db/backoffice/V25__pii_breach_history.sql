-- 게시한 개인정보 유출 공지의 고치기 전 내용 — 저장으로 내용이 바뀔 때마다 바뀌기 전 줄을 그대로 옮겨 둔다. 지우지 않는다
-- (법정 통지문이라 무엇을 언제 어떻게 알렸는지 되짚을 수 있어야 한다. 감사 로그에는 바뀐 칸 이름과 해시만 남는다)
CREATE TABLE bo_pii_breach_history (
    id              INTEGER PRIMARY KEY AUTOINCREMENT,
    breach_number   TEXT NOT NULL,
    kind            TEXT NOT NULL,
    title           TEXT NOT NULL,
    items           TEXT NOT NULL,
    occurred        TEXT NOT NULL,
    self_help       TEXT NOT NULL,
    response        TEXT NOT NULL,
    contact         TEXT NOT NULL,
    rights          TEXT NOT NULL,
    extra           TEXT NOT NULL,
    known_at        TEXT,
    post_start      TEXT,
    post_end        TEXT,
    post_days       INTEGER,
    lookup_on       INTEGER,
    lookup_label    TEXT,
    lookup_url      TEXT,
    updated_at      TEXT NOT NULL,   -- 이 내용을 저장한 때 · 사람
    updated_by      TEXT NOT NULL,
    replaced_at     TEXT NOT NULL,   -- 이 내용이 새 내용으로 바뀐 때 · 바꾼 사람
    replaced_by     TEXT NOT NULL
);
CREATE INDEX ix_pii_breach_history_number ON bo_pii_breach_history (breach_number, id);
