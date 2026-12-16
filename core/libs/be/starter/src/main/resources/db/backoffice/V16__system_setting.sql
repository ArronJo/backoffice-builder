-- 시스템 설정 — primary-owner 가 화면(설정 > 시스템 설정)에서 켜고 끈다 (docs/16. 화면.md §1-38). 바꾼 기록은 감사 로그 SYSTEM_SETTING_CHANGE.
-- 처음 값은 모두 꺼짐 (사용자 결정, 2026-11-26)
CREATE TABLE bo_system_setting (
    name        TEXT PRIMARY KEY,                  -- signup · foreign-block
    enabled     INTEGER NOT NULL,                  -- 1 켜짐 · 0 꺼짐
    updated_by  TEXT    NOT NULL,
    updated_at  TEXT    NOT NULL
);
INSERT INTO bo_system_setting (name, enabled, updated_by, updated_at) VALUES
    ('signup', 0, 'system', strftime('%Y-%m-%dT%H:%M:%fZ', 'now')),
    ('foreign-block', 0, 'system', strftime('%Y-%m-%dT%H:%M:%fZ', 'now'));
