-- 업무 번호의 날짜별 마지막 일련번호 (docs/02. API 규칙.md §1-5-1). 글을 지워도 줄지 않아 지운 번호를 다시 쓰지 않는다
CREATE TABLE bo_number_seq (
    head TEXT PRIMARY KEY,      -- 접두어 + 날짜, 예: BNT-U261123-N
    last INTEGER NOT NULL
);
