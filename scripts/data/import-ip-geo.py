#!/usr/bin/env python3
# IP 위치 정보(나라 · 지역 · 도시)를 CSV 에서 읽어 IP 위치 DB(data/ip-geo.db)에 넣는다 — 설명: scripts/00. README.md 8번, 규칙: docs/06. 사용자 관리.md §4-7
# 받을 곳: DB-IP Lite (무료, CC BY 4.0) — https://db-ip.com/db/lite.php
#   도시 판 dbip-city-lite-YYYY-MM.csv.gz : 시작 IP, 끝 IP, 대륙, 나라, 지역, 도시, 위도, 경도
#   나라 판 dbip-country-lite-YYYY-MM.csv.gz : 시작 IP, 끝 IP, 나라
# 망분리 운영망은 인터넷이 막혀 있을 수 있다 — 인터넷이 되는 곳에서 받아 옮긴 뒤 이 스크립트에 파일을 준다.
#
# 넣는 방식은 실행할 때 묻는다 (DB 가 이미 있을 때만):
#   새로 만들기 : 표를 이 파일 내용으로 통째로 바꾼다. 새 표를 다 만든 뒤 한 번에 바꿔 끼워 서버 조회가 끊기지 않는다
#   UPDATE     : 파일에 있는 구간만 바꾼다. 겹치는 기존 구간은 겹친 부분만 잘라 내고, 파일에 없는 구간은 그대로 둔다
# 서버는 이 DB 를 읽기만 한다. 업무 DB(data/backoffice.db) · DB 백업과 따로다 — 공개 자료라 백업하지 않는다.
#
# 파이썬 표준 라이브러리만 쓴다 (csv · gzip · ipaddress · sqlite3).
# 사용: python3 -I scripts/data/import-ip-geo.py <CSV 파일(.csv 또는 .csv.gz)> [--db data/ip-geo.db] [--mode new|update]
# 종료코드: 0 성공 · 1 오류 · 2 사용법 틀림
import argparse
import csv
import datetime
import gzip
import hashlib
import io
import ipaddress
import os
import sqlite3
import sys
import zlib

BATCH = 50_000
INDEXES = (
    "CREATE INDEX IF NOT EXISTS ip_geo_country ON ip_geo (country)",
    "CREATE INDEX IF NOT EXISTS ip_geo_region ON ip_geo (country, region)",
)
SCHEMA = """
CREATE TABLE IF NOT EXISTS {t} (
    ip_start BLOB PRIMARY KEY,   -- 16바이트. IPv4 는 ::ffff:a.b.c.d 꼴로 바꿔 IPv6 와 한 줄로 정렬한다
    ip_end   BLOB NOT NULL,
    country  TEXT,               -- ISO 나라 코드 (예: KR)
    region   TEXT,               -- 지역 (시 · 도). 나라 판에는 없다
    city     TEXT
) WITHOUT ROWID
"""


def err(msg, hint):
    print(f"[ip-geo] 오류: {msg}", file=sys.stderr)
    print(f"[ip-geo] 대안: {hint}", file=sys.stderr)
    return 1


def key(text):
    """IP 문자열 → 16바이트 정렬 키"""
    ip = ipaddress.ip_address(text.strip())
    if ip.version == 4:
        return b"\x00" * 10 + b"\xff\xff" + ip.packed
    return ip.packed


def step(k, d):
    """16바이트 키에 d(±1)를 더한다"""
    return (int.from_bytes(k, "big") + d).to_bytes(16, "big")


def rows(path):
    """(시작, 끝, 나라, 지역, 도시). 형식은 첫 줄의 칸 수로 고른다 — 3칸 나라 판, 8칸 도시 판"""
    raw = gzip.open(path, "rb") if path.endswith(".gz") else open(path, "rb")
    with io.TextIOWrapper(raw, encoding="utf-8", newline="") as f:
        for n, r in enumerate(csv.reader(f), 1):
            if len(r) == 3:
                yield key(r[0]), key(r[1]), r[2] or None, None, None
            elif len(r) == 8:
                yield key(r[0]), key(r[1]), r[3] or None, r[4] or None, r[5] or None
            else:
                raise ValueError(f"{n}번째 줄의 칸이 {len(r)}개다 — DB-IP 나라 판(3칸) · 도시 판(8칸)이 아니다")


def sha384(path):
    h = hashlib.sha384()
    with open(path, "rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
    return h.hexdigest()


def ask(db):
    if not sys.stdin.isatty():
        return None
    print(f"IP 위치 DB 가 이미 있습니다: {db}")
    print("  1) 새로 만들기 — 표를 이 파일 내용으로 통째로 바꿉니다")
    print("  2) UPDATE     — 파일에 있는 구간만 바꾸고 나머지는 둡니다")
    print("  q) 그만두기")
    a = input("고르세요 [1/2/q]: ").strip().lower()
    return {"1": "new", "2": "update"}.get(a, "quit")


def load_new(con, path):
    con.execute("DROP TABLE IF EXISTS ip_geo_new")
    con.execute(SCHEMA.format(t="ip_geo_new"))
    n = 0
    batch = []
    for r in rows(path):
        batch.append(r)
        if len(batch) >= BATCH:
            con.executemany("INSERT OR REPLACE INTO ip_geo_new VALUES (?, ?, ?, ?, ?)", batch)
            n += len(batch)
            batch.clear()
    con.executemany("INSERT OR REPLACE INTO ip_geo_new VALUES (?, ?, ?, ?, ?)", batch)
    n += len(batch)
    # 다 만든 뒤 한 번에 바꿔 끼운다
    con.execute("DROP TABLE IF EXISTS ip_geo")
    con.execute("ALTER TABLE ip_geo_new RENAME TO ip_geo")
    return n


def load_update(con, path):
    con.execute(SCHEMA.format(t="ip_geo"))
    n = 0
    for s, e, country, region, city in rows(path):
        # 앞 구간이 새 구간 안으로 들어오면 앞부분만 남긴다
        prev = con.execute("SELECT ip_start, ip_end FROM ip_geo WHERE ip_start < ? ORDER BY ip_start DESC LIMIT 1", (s,)).fetchone()
        if prev and prev[1] >= s:
            con.execute("UPDATE ip_geo SET ip_end = ? WHERE ip_start = ?", (step(s, -1), prev[0]))
            if prev[1] > e:
                tail = con.execute("SELECT country, region, city FROM ip_geo WHERE ip_start = ?", (prev[0],)).fetchone()
                con.execute("INSERT OR REPLACE INTO ip_geo VALUES (?, ?, ?, ?, ?)", (step(e, 1), prev[1], *tail))
        # 새 구간 안에서 시작하는 구간은 지우고, 새 구간 밖으로 삐져나온 뒷부분만 남긴다
        inside = con.execute("SELECT ip_start, ip_end, country, region, city FROM ip_geo WHERE ip_start BETWEEN ? AND ?", (s, e)).fetchall()
        con.execute("DELETE FROM ip_geo WHERE ip_start BETWEEN ? AND ?", (s, e))
        for _, old_end, c, r, ci in inside:
            if old_end > e:
                con.execute("INSERT OR REPLACE INTO ip_geo VALUES (?, ?, ?, ?, ?)", (step(e, 1), old_end, c, r, ci))
        con.execute("INSERT OR REPLACE INTO ip_geo VALUES (?, ?, ?, ?, ?)", (s, e, country, region, city))
        n += 1
    return n


def main():
    p = argparse.ArgumentParser(description="IP 위치 CSV 를 IP 위치 DB 에 넣는다")
    p.add_argument("csv")
    p.add_argument("--db", default="data/ip-geo.db")
    p.add_argument("--mode", choices=["new", "update"], help="묻지 않고 이 방식으로 넣는다")
    a = p.parse_args()
    if not os.path.isfile(a.csv):
        return err(f"CSV 파일이 없습니다: {a.csv}", "https://db-ip.com/db/lite.php 에서 dbip-city-lite-<연-월>.csv.gz 를 받아 경로를 주세요")
    exists = os.path.isfile(a.db) and os.path.getsize(a.db) > 0
    mode = a.mode or ("new" if not exists else ask(a.db))
    if mode is None:
        return err("DB 가 이미 있는데 넣는 방식을 물을 수 없습니다(터미널이 아님)", f"python3 -I scripts/data/import-ip-geo.py {a.csv} --db {a.db} --mode new  (또는 --mode update)")
    if mode == "quit":
        print("그만뒀습니다. DB 는 그대로입니다.")
        return 0
    os.makedirs(os.path.dirname(os.path.abspath(a.db)), mode=0o700, exist_ok=True)
    started = datetime.datetime.now()
    con = sqlite3.connect(a.db, isolation_level=None)
    os.chmod(a.db, 0o600)
    try:
        con.execute("PRAGMA journal_mode = WAL")
        con.execute("BEGIN IMMEDIATE")
        n = load_new(con, a.csv) if mode == "new" else load_update(con, a.csv)
        if n == 0:  # 빈 파일로 새로 만들면 있던 위치가 모두 사라진다 (서버의 IpGeoLoader 와 같은 규칙)
            raise ValueError("파일에 줄이 하나도 없다")
        # 나라 · 지역 검색용 색인 (docs/16. 화면.md §1-30). 새로 만들기면 바꿔 끼운 표에 새로 만든다
        for sql in INDEXES:
            con.execute(sql)
        con.execute("CREATE TABLE IF NOT EXISTS ip_geo_meta (k TEXT PRIMARY KEY, v TEXT NOT NULL)")
        meta = {
            "source": os.path.basename(a.csv),
            "sha384": sha384(a.csv),
            "mode": mode,
            "rows_in_file": str(n),
            "imported_at": datetime.datetime.now().astimezone().isoformat(timespec="seconds"),
        }
        con.executemany("INSERT OR REPLACE INTO ip_geo_meta VALUES (?, ?)", meta.items())
        con.execute("COMMIT")
    except (ValueError, OSError, EOFError, zlib.error, csv.Error, sqlite3.Error) as e:  # 잘린 .gz 는 EOFError · 깨진 .gz 는 zlib.error
        con.execute("ROLLBACK")
        return err(f"넣지 못했습니다 — {e}. DB 는 그대로입니다", "파일이 DB-IP Lite CSV(나라 판 3칸 · 도시 판 8칸)인지, 압축이 깨지지 않았는지 확인하세요")
    total = con.execute("SELECT COUNT(*) FROM ip_geo").fetchone()[0]
    con.close()
    secs = (datetime.datetime.now() - started).seconds
    print(f"IP 위치 DB 를 {'새로 만들었습니다' if mode == 'new' else 'UPDATE 했습니다'} — 파일 {n:,}줄 · DB {total:,}줄 · {secs}초 · {a.db}")
    print("서버는 다음 조회부터 새 값을 씁니다 (다시 기동할 필요 없음).")
    return 0


if __name__ == "__main__":
    sys.exit(main())
