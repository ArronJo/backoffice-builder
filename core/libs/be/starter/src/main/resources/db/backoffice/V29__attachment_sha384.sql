-- 첨부 암호문의 SHA-384 (CNSA 2.0, 2026-12-17) — 더하기만 한다 (docs/25. 배포.md §4-3).
-- 새 줄은 sha384 를 채우고 옛 칸 sha256 은 빈 글자로 둔다. 그 전 줄은 기동할 때 sha384 를 채운다 (Attachments.fillSha384).
ALTER TABLE bo_attachment ADD COLUMN sha384 TEXT;
