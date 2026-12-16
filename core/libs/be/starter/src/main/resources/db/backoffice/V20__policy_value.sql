-- 계정 정책 값 — primary-owner 가 화면(설정 > 시스템 설정 > 계정 정책)에서 바꾼다 (docs/16. 화면.md §1-38).
-- 줄이 없으면 코드 기본값(AccountPolicy.Item.defaultValue)을 쓴다. 바꾼 기록은 감사 로그 SYSTEM_SETTING_CHANGE.
CREATE TABLE bo_policy_value (
    name        TEXT    PRIMARY KEY,               -- password-max-days · password-warn-days · dormant-warn-days · dormant-lock-days
    value       INTEGER NOT NULL,                  -- 일수
    updated_by  TEXT    NOT NULL,
    updated_at  TEXT    NOT NULL
);
