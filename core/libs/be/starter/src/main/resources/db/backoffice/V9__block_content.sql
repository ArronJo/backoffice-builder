-- 차단 안내문의 에디터 문서(JSON). message 는 이 문서의 글자만 뽑은 값이다 (docs/22. 공지사항.md §5)
ALTER TABLE bo_block ADD COLUMN content TEXT NOT NULL DEFAULT '';
