-- 디바이스 관리의 IP 차단 요청 (docs/01. 접근 통제.md §2-9). 요청하면 bo_ip_block 에 바로 넣어 막고(reason = USER_REQUEST),
-- owner 이상이 확인해 승인(그대로 둔다) · 반려(차단을 푼다)한다. 기록은 감사 로그(IP_BLOCK_REQUEST · IP_BLOCK_APPROVE · IP_BLOCK_REJECT)
CREATE TABLE bo_ip_block_request (
    id            INTEGER PRIMARY KEY AUTOINCREMENT,
    ip            TEXT    NOT NULL,                   -- 차단한 IP 하나 (bo_ip_block.entry)
    requester     TEXT    NOT NULL,                   -- 요청한 계정 ID
    reason        TEXT    NOT NULL,                   -- 요청자가 적은 사유
    requested_at  TEXT    NOT NULL,
    status        TEXT    NOT NULL,                   -- PENDING · APPROVED · REJECTED
    reviewer      TEXT,
    reviewed_at   TEXT
);
CREATE INDEX bo_ip_block_request_status ON bo_ip_block_request (status, requested_at);
