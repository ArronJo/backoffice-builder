CREATE TABLE thing (
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    number      TEXT    NOT NULL UNIQUE,
    rrn BLOB CHECK (rrn IS NULL OR (typeof(rrn) = 'blob' AND length(rrn) >= 30)),
    memo TEXT
);
