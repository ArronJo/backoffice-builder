-- 첨부 파일 (docs/21. 파일 저장.md §2-3). 본문은 uploads/<메뉴>/<업무 번호>/<id>.bin 에 암호문으로 둔다
CREATE TABLE bo_attachment (
    id          TEXT    PRIMARY KEY,                  -- 16바이트 난수의 16진수. 저장 이름과 같다
    menu        TEXT    NOT NULL,
    number      TEXT    NOT NULL,                     -- 연결된 업무 행의 번호
    stored_path TEXT    NOT NULL UNIQUE,              -- uploads 아래 상대 경로
    name        BLOB    NOT NULL CHECK (typeof(name) = 'blob' AND length(name) >= 30), -- 원본 파일 이름 암호문. 개인정보가 들어갈 수 있다
    mime        TEXT    NOT NULL,                     -- 내용으로 판별한 형식
    size        INTEGER NOT NULL CHECK (size > 0),    -- 평문 바이트
    sha256      TEXT    NOT NULL,                     -- 저장한 암호문의 해시
    scan        TEXT    NOT NULL CHECK (scan IN ('CLEAN', 'UNSCANNED')),
    created_at  TEXT    NOT NULL,
    created_by  TEXT    NOT NULL
);
CREATE INDEX bo_attachment_owner ON bo_attachment (menu, number);
