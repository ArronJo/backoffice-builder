-- ${d.menuName} 표 — 빌더가 새 표일 때 한 번만 만든다. 칸을 바꾸면 사람이 새 마이그레이션을 쓴다
-- 정의: ${d.file}
CREATE TABLE ${d.table} (
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    number      TEXT    NOT NULL UNIQUE,
<#list d.fields as f>
<#if f.pii??>
    -- ${f.label} — 개인정보(${f.pii}) 암호문. 평문은 DB 가 거절한다 (docs/07. 개인정보 처리.md §1-5)
    ${f.column} BLOB CHECK (${f.column} IS NULL OR (typeof(${f.column}) = 'blob' AND length(${f.column}) >= 30)),
<#elseif f.type == "boolean">
    ${f.column} INTEGER CHECK (${f.column} IS NULL OR ${f.column} IN (0, 1)),
<#else>
    ${f.column} TEXT,
</#if>
</#list>
    created_at  TEXT    NOT NULL,
    created_by  TEXT    NOT NULL,
    updated_at  TEXT    NOT NULL,
    updated_by  TEXT    NOT NULL
);
