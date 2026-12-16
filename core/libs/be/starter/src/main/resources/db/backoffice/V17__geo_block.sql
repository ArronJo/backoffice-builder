-- 위치 차단 — IP 위치 DB 의 나라 또는 나라 + 지역을 골라 막는다 (docs/01. 접근 통제.md §1-10). 해외 IP 차단 스위치와 상관없이 항상 적용.
-- region 이 빈 문자열이면 그 나라 전체. primary-owner 가 설정 > 시스템 설정에서 더하고 뺀다 (감사 GEO_BLOCK_ADD · GEO_BLOCK_DELETE)
CREATE TABLE bo_geo_block (
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    country     TEXT    NOT NULL,                  -- ISO 나라 코드 (예: CN)
    region      TEXT    NOT NULL DEFAULT '',       -- 시 · 도 (IP 위치 DB 의 값 그대로). 빈 문자열이면 나라 전체
    memo        TEXT    NOT NULL,
    created_by  TEXT    NOT NULL,
    created_at  TEXT    NOT NULL,
    UNIQUE (country, region)
);
