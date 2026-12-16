-- 서비스 차단을 건별로 남긴다 (docs/22. 공지사항.md §5-13). 삭제하지 않는다 — 어떤 차단을 했는지가 이력이다
CREATE TABLE bo_service_block (
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    number     TEXT NOT NULL UNIQUE,
    title      TEXT NOT NULL,
    message    TEXT NOT NULL,   -- content 의 글자만 뽑은 값
    content    TEXT NOT NULL,   -- 에디터 문서(JSON). 서버가 허용 목록으로 다시 만든 값만 저장한다
    start_at   TEXT,            -- 한국 시간 YYYY-MM-DDTHH:mm
    end_at     TEXT,            -- 비어 있으면 직접 종료할 때까지
    stopped_at TEXT,            -- 직접 종료한 시각
    stopped_by TEXT,
    created_at TEXT NOT NULL,
    created_by TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    updated_by TEXT NOT NULL
);
CREATE INDEX bo_service_block_open ON bo_service_block (stopped_at, end_at);

-- 지금까지의 서비스 차단 한 건을 첫 이력으로 옮긴다. 켜져 있던 차단은 그대로 이어진다
INSERT INTO bo_service_block (number, title, message, content, start_at, end_at, stopped_at, stopped_by, created_at, created_by, updated_at, updated_by)
SELECT 'SBK-U000000-N000001', title, message, content, start_at, end_at,
       CASE WHEN active = 0 THEN updated_at END, CASE WHEN active = 0 THEN updated_by END,
       updated_at, updated_by, updated_at, updated_by
FROM bo_block WHERE scope = 'SERVICE' AND title <> '' AND message <> '';
UPDATE bo_block SET active = 0 WHERE scope = 'SERVICE';
