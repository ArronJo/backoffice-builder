-- 개인정보 유출 공지 (개인정보 보호법 제34조 · 시행령 제39조 · 제39조의2 · 제39조의3). 사용자 결정 2026-12-07
-- 게시한 공지는 지우지 않는다 — 통지 · 게시 이행의 기록이다
CREATE TABLE bo_pii_breach (
    id              INTEGER PRIMARY KEY AUTOINCREMENT,
    number          TEXT NOT NULL UNIQUE,
    kind            TEXT NOT NULL CHECK (kind IN ('LEAK', 'POSSIBLE', 'CLEARED')),  -- 유출 · 유출 가능성 · 유출 아님 확인
    status          TEXT NOT NULL CHECK (status IN ('DRAFT', 'PUBLISHED', 'TAKEN_DOWN')),
    title           TEXT NOT NULL,
    items           TEXT NOT NULL,   -- 1호 유출 항목 — 쉼표로 잇는다
    occurred        TEXT NOT NULL,   -- 2호 시점과 경위 (에디터 문서 JSON — 이하 같다)
    self_help       TEXT NOT NULL,   -- 3호 정보주체가 할 수 있는 피해 최소화 방법
    response        TEXT NOT NULL,   -- 4호 대응조치 및 피해 구제절차
    contact         TEXT NOT NULL,   -- 5호 담당부서 및 연락처
    rights          TEXT NOT NULL,   -- 6호 손해배상 · 분쟁조정 등 법적 권리와 행사 방법
    extra           TEXT NOT NULL,   -- 그 밖의 안내 (유출 아님 확인은 이것이 본문)
    known_at        TEXT,            -- 유출(가능성)을 안 시각 — 한국 시간 YYYY-MM-DDTHH:mm. 통지 기한 72시간의 기준
    post_start      TEXT,            -- 게시 시작 — 한국 시간. 게시할 때 정한다
    post_end        TEXT,            -- 게시 종료 — 비우면 내릴 때까지. 시작 + 30일 이상
    published_at    TEXT,
    published_by    TEXT,
    taken_down_at   TEXT,
    taken_down_by   TEXT,
    created_at      TEXT NOT NULL,
    created_by      TEXT NOT NULL,
    updated_at      TEXT NOT NULL,
    updated_by      TEXT NOT NULL
);

-- 유출 대상자 — 개인정보는 모두 암호문(BLOB)으로 둔다 (docs/07. 개인정보 처리.md §1-1 · §1-5)
CREATE TABLE bo_pii_breach_subject (
    id              INTEGER PRIMARY KEY AUTOINCREMENT,
    breach_number   TEXT NOT NULL REFERENCES bo_pii_breach (number),
    member_no       BLOB NOT NULL CHECK (typeof(member_no) = 'blob' AND length(member_no) >= 30),
    member_index    TEXT,            -- 회원번호 조회값 (HMAC-SHA256 hex). 서비스 연동 키가 없을 때는 비어 있고 키를 둔 뒤 기동하면 채운다
    name            BLOB CHECK (name IS NULL OR (typeof(name) = 'blob' AND length(name) >= 30)),
    phone           BLOB CHECK (phone IS NULL OR (typeof(phone) = 'blob' AND length(phone) >= 30)),
    email           BLOB CHECK (email IS NULL OR (typeof(email) = 'blob' AND length(email) >= 30)),
    items           TEXT NOT NULL,   -- 이 사람의 유출 항목 — 공지 항목의 부분집합
    notify_method   TEXT CHECK (notify_method IS NULL OR notify_method IN ('SMS', 'EMAIL', 'POST', 'PHONE', 'POSTING')),
    notify_result   TEXT CHECK (notify_result IS NULL OR notify_result IN ('DONE', 'FAILED')),
    notified_at     TEXT,            -- 한국 시간 YYYY-MM-DDTHH:mm
    notify_memo     TEXT,
    notified_by     TEXT,
    created_at      TEXT NOT NULL,
    created_by      TEXT NOT NULL,
    updated_at      TEXT NOT NULL,
    updated_by      TEXT NOT NULL
);
CREATE INDEX bo_pii_breach_subject_breach ON bo_pii_breach_subject (breach_number, id);
CREATE UNIQUE INDEX bo_pii_breach_subject_member ON bo_pii_breach_subject (breach_number, member_index) WHERE member_index IS NOT NULL;
CREATE INDEX bo_pii_breach_subject_index ON bo_pii_breach_subject (member_index);
