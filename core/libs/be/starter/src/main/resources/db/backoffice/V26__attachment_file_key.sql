-- 첨부 파일마다 다른 키 (docs/21. 파일 저장.md §3-2). 파일 키(256비트 난수)를 공용 업로드 키로 감싼 값이다.
-- 행을 지우면 키가 사라져 디스크 · 스냅샷에 남은 본문 암호문을 풀 수 없다 (§6-5). 비어 있는 행은 옛 방식(공용 키로 본문 암호화) — 기동 · 매일 배치가 바꾼다
ALTER TABLE bo_attachment ADD COLUMN file_key BLOB CHECK (file_key IS NULL OR (typeof(file_key) = 'blob' AND length(file_key) >= 30));
