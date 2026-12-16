-- 고객 관리 표 — 빌더가 새 표일 때 한 번만 만든다. 칸을 바꾸면 사람이 새 마이그레이션을 쓴다
-- 정의: definitions/customer.yaml
CREATE TABLE customer (
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    number      TEXT    NOT NULL UNIQUE,
    -- 이름 — 개인정보(NAME_KO) 암호문. 평문은 DB 가 거절한다 (docs/07. 개인정보 처리.md §1-5)
    name BLOB CHECK (name IS NULL OR (typeof(name) = 'blob' AND length(name) >= 30)),
    -- 주민등록번호 — 개인정보(RRN) 암호문. 평문은 DB 가 거절한다 (docs/07. 개인정보 처리.md §1-5)
    rrn BLOB CHECK (rrn IS NULL OR (typeof(rrn) = 'blob' AND length(rrn) >= 30)),
    -- 휴대폰 — 개인정보(PHONE) 암호문. 평문은 DB 가 거절한다 (docs/07. 개인정보 처리.md §1-5)
    phone BLOB CHECK (phone IS NULL OR (typeof(phone) = 'blob' AND length(phone) >= 30)),
    grade TEXT,
    joined_on TEXT,
    vip INTEGER CHECK (vip IS NULL OR vip IN (0, 1)),
    limit_amount TEXT,
    created_at  TEXT    NOT NULL,
    created_by  TEXT    NOT NULL,
    updated_at  TEXT    NOT NULL,
    updated_by  TEXT    NOT NULL
);
