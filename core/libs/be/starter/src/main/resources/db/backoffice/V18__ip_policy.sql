-- IP 차단 묶음 (docs/01. 접근 통제.md §1-10) — 시스템 설정 > IP 차단에서 primary-owner 가 직접 등록하는 접속 위치 정책.
-- kind  BLOCK 차단 · ALLOW 허용(차단의 예외 — 해외 IP 차단 · 이 표의 차단만 푼다. 공격 대응 bo_ip_block 과 접근 IP 허용 목록은 그대로)
-- target IP(entry 에 IP 하나 또는 CIDR) · GEO(country, region — IP 위치 DB 의 값. region 이 빈 문자열이면 나라 전체). ALLOW 는 IP 만
-- bo_geo_block(V17)을 옮겨 담고 지운다 (사용자 결정, 2026-11-26)
CREATE TABLE bo_ip_policy (
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    kind        TEXT    NOT NULL CHECK (kind IN ('BLOCK', 'ALLOW')),
    target      TEXT    NOT NULL CHECK (target IN ('IP', 'GEO')),
    entry       TEXT    NOT NULL DEFAULT '',
    country     TEXT    NOT NULL DEFAULT '',
    region      TEXT    NOT NULL DEFAULT '',
    memo        TEXT    NOT NULL,
    created_by  TEXT    NOT NULL,
    created_at  TEXT    NOT NULL,
    UNIQUE (kind, target, entry, country, region)
);
INSERT INTO bo_ip_policy (kind, target, country, region, memo, created_by, created_at)
    SELECT 'BLOCK', 'GEO', country, region, memo, created_by, created_at FROM bo_geo_block;
DROP TABLE bo_geo_block;
