#!/usr/bin/env python3
# 감사 로그 체인을 서버 코드 없이 다시 계산해 본다 — 설명: scripts/00. README.md, 계산식: docs/09. 감사 로그/02. 레코드.md §4-10
#   hash = HMAC(키, prevHash ‖ 레코드 UTF-8 바이트). 키는 줄의 kid 칸으로 고른다 (docs/10. 암호화/03. 해시.md §3)
#     HMAC-SHA384 키(384비트, kid 필수) — 16진수 96자 · 옛 HMAC-SHA256 키(256비트, kid 없으면 1) — 16진수 64자
#   kid 칸이 비었으면(V30 전 줄) 길이로 정한다: 64자 = HMAC-SHA256 키, 96자 = 가장 작은 HMAC-SHA384 kid — 서버(AuditChainHasher.kidOf)와 같다
#   kid 는 줄을 따라 커지기만 한다 — 앞 줄보다 작으면 어긋난 것으로 본다
#   줄 번호(seq)는 1씩 커져야 한다 — 첫 줄은 1, 정리 뒤면 가장 최근 정리 기록(AUDIT_PURGE)의 toSeq + 1
#   --kid-from <kid>:<첫 줄의 hash> — 서버 설정 backoffice.keys.hmac-kid-from 의 값마다 하나씩. 더 작은 kid 의 줄 다음에 그 줄이 오지 않으면 어긋난 것이다
#     (docs/10. 암호화/03. 해시.md §3-10). 키를 바꿨는데 지금 kid 의 값을 주지 않으면 경고한다
#   첫 줄 prevHash = "0" 64개 (docs/09. 감사 로그/01. 요구사항.md §1-6)
# 파이썬 표준 라이브러리만 쓴다 (hmac · hashlib · sqlite3). DB 는 읽기 전용으로 연다. 키 값은 화면에 찍지 않는다.
# 정리(5년)로 앞쪽 줄이 지워졌으면 첫 줄의 prevHash 는 0 64개가 아니라 가장 최근 정리 기록의 lastHash 다.
# 사용: python3 -I scripts/check/verify-audit-chain.py [--kid-from <kid>:<첫 줄의 hash> ...] <DB 파일> <감사 로그 키 파일(JWK)> [키 파일 ...]
# 종료코드: 0 모두 일치 · 1 어긋난 줄이 있다 · 2 사용법 틀림
import base64
import hashlib
import hmac
import json
import re
import sqlite3
import sys

USAGE = "사용: python3 -I scripts/check/verify-audit-chain.py [--kid-from <kid>:<첫 줄의 hash> ...] <DB 파일> <감사 로그 키 파일> [키 파일 ...]"
ALG = {48: ("HMAC-SHA384", hashlib.sha384), 32: ("HMAC-SHA256", hashlib.sha256)}


def fail(msg, alt):
    print(f"오류: {msg}", file=sys.stderr)
    print(f"대안: {alt}", file=sys.stderr)
    sys.exit(2)


def read_key(path):
    try:
        jwk = json.load(open(path, encoding="utf-8"))
    except (OSError, ValueError) as e:
        fail(f"키 파일을 읽지 못했다 — {path} ({type(e).__name__})", "서버 설정 backoffice.keys.hmac · backoffice.keys.hmac-legacy 의 파일 경로를 확인하세요")
    if jwk.get("purpose") != "audit-log-chain":
        fail(f"감사 로그 체인 키가 아니다 (purpose={jwk.get('purpose')}) — {path}", "서버 설정 backoffice.keys.hmac · backoffice.keys.hmac-legacy 의 파일을 주세요")
    key = base64.urlsafe_b64decode(jwk["k"] + "=" * (-len(jwk["k"]) % 4))
    if len(key) not in ALG:
        fail(f"키 길이가 {len(key) * 8}비트다 (384 또는 옛 256 이어야 한다) — {path}", "감사 로그 키 파일인지 확인하세요")
    kid = jwk.get("kid")
    if kid is None:
        if len(key) == 48:
            fail(f"HMAC-SHA384 키에 kid 가 없다 — {path}", "서버가 읽는 키 파일(backoffice.keys.hmac)을 주세요. kid 없는 파일로는 서버도 기동하지 않습니다")
        kid = "1"
    return int(kid), key


def parse_kid_from(values, keys):
    kid_from = {}
    for v in values:
        kid, _, first = v.partition(":")
        if not kid.isdigit() or not re.fullmatch(r"[0-9a-f]{64}|[0-9a-f]{96}", first):
            fail(f"--kid-from 값이 <kid>:<첫 줄의 hash> 가 아니다 — {v}", "서버 설정 backoffice.keys.hmac-kid-from 의 값을 그대로 주세요")
        kid = int(kid)
        if kid not in keys or kid in kid_from:
            fail(f"--kid-from {v} — 키를 받지 않은 kid 이거나 같은 kid 를 두 번 줬다", "서버 설정 backoffice.keys.hmac-kid-from 의 값과 그 kid 의 키 파일을 주세요")
        kid_from[kid] = first
    return kid_from


def first_allowed(con):
    """첫 줄의 prevHash → 첫 줄 번호"""
    allowed = {"0" * 64: 1}
    row = con.execute("SELECT record FROM bo_audit_chain WHERE action = 'AUDIT_PURGE' ORDER BY seq DESC LIMIT 1").fetchone()
    if row:
        request = json.loads(row[0])["request"]
        allowed[request["lastHash"]] = int(request["toSeq"]) + 1
    return allowed


def main(db, *key_files, kid_from_args=()):
    keys = {}
    for f in key_files:
        kid, key = read_key(f)
        if kid in keys:
            fail(f"kid {kid} 의 키를 두 번 받았다 — {f}", "kid 마다 키 파일 하나씩 주세요")
        keys[kid] = key
    kid_from = parse_kid_from(kid_from_args, keys)
    sha384 = sorted(k for k, v in keys.items() if len(v) == 48)
    legacy = [k for k, v in keys.items() if len(v) == 32]
    con = sqlite3.connect(f"file:{db}?mode=ro", uri=True)
    has_kid = any(c[1] == "kid" for c in con.execute("PRAGMA table_info(bo_audit_chain)"))
    rows = con.execute(f"SELECT seq, prev_hash, hash, record, {'kid' if has_kid else 'NULL'} FROM bo_audit_chain ORDER BY seq").fetchall()
    if not rows:
        print("체인에 줄이 없다")
        return 0
    bad = []
    if first_allowed(con).get(rows[0][1]) != rows[0][0]:
        bad.append(f"{rows[0][0]}: 첫 줄의 prevHash · 번호가 체인 시작(0 64개 · 1번)도 가장 최근 정리 기록 다음도 아니다")
    prev = rows[0][1]
    prev_seq = rows[0][0] - 1
    last_kid = 0
    counts = {}
    for seq, prev_hash, stored, record, row_kid in rows:
        if prev_hash != prev:
            bad.append(f"{seq}: prevHash 가 앞 줄 hash 와 다르다")
        if seq != prev_seq + 1:
            bad.append(f"{seq}: 줄 번호가 앞 줄 {prev_seq} 다음이 아니다")
        kid = row_kid
        if kid is None:
            if len(stored) == 96 and sha384:
                kid = sha384[0]
            elif len(stored) == 64 and legacy:
                kid = legacy[0]
        key = keys.get(kid)
        if key is None or len(key) * 2 != len(stored):
            bad.append(f"{seq}: 확인할 키가 없다 (kid={kid}, hash {len(stored)}자) — 그 kid 의 키 파일을 인자로 주세요")
        else:
            name, fn = ALG[len(key)]
            counts[(kid, name)] = counts.get((kid, name), 0) + 1
            if kid < last_kid:
                bad.append(f"{seq}: kid {kid} 가 앞 줄의 kid {last_kid} 보다 작다 — 옛 키로 되돌린 줄")
            if last_kid and any(last_kid < k <= kid and stored != first for k, first in kid_from.items()):
                bad.append(f"{seq}: kid {kid} 의 첫 줄이 교체 시점(--kid-from)에 적은 줄이 아니다 — 물러난 키로 다시 쓴 것")
            if hmac.new(key, (prev_hash + record).encode("utf-8"), fn).hexdigest() != stored:
                bad.append(f"{seq}: 다시 계산한 hash 가 저장값과 다르다")
            last_kid = max(last_kid, kid)
        prev, prev_seq = stored, seq
    for k in sorted(k for k in kid_from if k > last_kid):
        bad.append(f"{prev_seq}: kid {k} 의 첫 줄(--kid-from)이 없는데 더 작은 kid 의 줄로 끝난다 — 물러난 키로 다시 썼거나 끝쪽을 지운 것")
    print(f"첫 줄 seq {rows[0][0]} — prevHash 가 0 64개: {rows[0][1] == '0' * 64}")
    print(" · ".join(f"kid {k} {n} 줄 {c}개" for (k, n), c in sorted(counts.items())))
    newest = max(sha384, default=0)
    if newest and any(k < newest for k in keys) and newest not in kid_from:
        print(f"경고: kid {newest} 의 교체 시점(--kid-from {newest}:<줄 번호>)을 주지 않았다 — 물러난 키로 끝쪽을 다시 쓴 것을 잡지 못한다", file=sys.stderr)
    print(f"줄 {len(rows)}개 중 어긋난 것 {len(bad)}개")
    for b in bad[:20]:
        print("  " + b)
    return 1 if bad else 0


if __name__ == "__main__":
    args, kid_from_args = [], []
    it = iter(sys.argv[1:])
    for a in it:
        if a == "--kid-from":
            kid_from_args.append(next(it, ""))
        else:
            args.append(a)
    if len(args) < 2:
        print(USAGE, file=sys.stderr)
        print("대안: 서버 설정 backoffice.keys.hmac · backoffice.keys.hmac-legacy 의 키 파일을 모두 주세요", file=sys.stderr)
        sys.exit(2)
    sys.exit(main(*args, kid_from_args=kid_from_args))
