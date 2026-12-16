-- 화면 개인 설정 — 아바타 (docs/16. 화면.md §1-6). 계정 표가 없는 AD 계정도 쓰므로 ID 로 따로 둔다
CREATE TABLE bo_user_pref (
    login_id      TEXT    PRIMARY KEY,
    avatar        TEXT    NOT NULL,
    updated_at    TEXT    NOT NULL
);
