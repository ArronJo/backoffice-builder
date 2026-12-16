-- 공지사항 표 — 빌더가 새 표일 때 한 번만 만든다. 칸을 바꾸면 사람이 새 마이그레이션을 쓴다
-- 정의: definitions/notice.yaml
CREATE TABLE notice (
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    number      TEXT    NOT NULL UNIQUE,
    title TEXT,
    content TEXT,
    created_at  TEXT    NOT NULL,
    created_by  TEXT    NOT NULL,
    updated_at  TEXT    NOT NULL,
    updated_by  TEXT    NOT NULL
);
