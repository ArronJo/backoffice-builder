-- 대시보드 꾸미기 — 카드 순서 · 보이기 (docs/16. 화면.md §2-8). 계정 표가 없는 AD 계정도 쓰므로 ID 로 둔다. 계정을 지우면 함께 지운다
CREATE TABLE bo_dashboard_layout (
    login_id    TEXT    PRIMARY KEY,
    cards       TEXT    NOT NULL CHECK (length(cards) <= 8000), -- [{"id":…,"visible":…}] JSON
    updated_at  TEXT    NOT NULL
);
