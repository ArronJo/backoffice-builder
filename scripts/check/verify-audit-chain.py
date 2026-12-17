#!/usr/bin/env python3
# 감사 로그 체인을 서버 코드 없이 다시 계산해 본다 — 설명: scripts/00. README.md, 계산식: docs/09. 감사 로그/02. 레코드.md §4-10
#   hash = HMAC-SHA384(키, prevHash ‖ 레코드 UTF-8 바이트) — 16진수 96자 (CNSA 2.0, 2026-12-17)
#   2026-12-17 전의 줄은 HMAC-SHA256 — 16진수 64자. 옛 키를 셋째 인자로 주면 함께 확인한다
#   첫 줄 prevHash = "0" 64개 (docs/09. 감사 로그/01. 요구사항.md §1-6). 384 줄이 나온 뒤의 256 줄은 어긋난 것으로 본다
# 파이썬 표준 라이브러리만 쓴다 (hmac · hashlib · sqlite3). DB 는 읽기 전용으로 연다. 키 값은 화면에 찍지 않는다.
# 정리(5년)로 앞쪽 줄이 지워졌으면 첫 줄의 prevHash 는 0 64개가 아니다 — 그때는 이어짐만 본다.
# 사용: python3 -I scripts/check/verify-audit-chain.py <DB 파일> <HMAC-SHA384 키 파일(JWK)> [옛 HMAC-SHA256 키 파일(JWK)]
# 종료코드: 0 모두 일치 · 1 어긋난 줄이 있다 · 2 사용법 틀림
import base64
import hashlib
import hmac
import json
import sqlite3
import sys

USAGE = "사용: python3 -I scripts/check/verify-audit-chain.py <DB 파일> <HMAC-SHA384 키 파일> [옛 HMAC-SHA256 키 파일]"


def read_key(path, want_bytes, label):
    jwk = json.load(open(path, encoding="utf-8"))
    if jwk.get("purpose") != "audit-log-chain":
        print(f"오류: {label} 가 감사 로그 체인 키가 아니다 (purpose={jwk.get('purpose')}) — {path}", file=sys.stderr)
        print("대안: 서버 설정 backoffice.keys.hmac(새 키) · backoffice.keys.hmac-legacy(옛 키)의 파일을 주세요", file=sys.stderr)
        sys.exit(2)
    key = base64.urlsafe_b64decode(jwk["k"] + "=" * (-len(jwk["k"]) % 4))
    if len(key) != want_bytes:
        print(f"오류: {label} 의 길이가 {len(key) * 8}비트다 (기대 {want_bytes * 8}비트) — {path}", file=sys.stderr)
        print("대안: 둘째 인자는 HMAC-SHA384 키(384비트), 셋째 인자는 옛 HMAC-SHA256 키(256비트)입니다", file=sys.stderr)
        sys.exit(2)
    return key


def main(db, key_file, legacy_file=None):
    keys = {96: (read_key(key_file, 48, "새 키"), hashlib.sha384)}
    if legacy_file:
        keys[64] = (read_key(legacy_file, 32, "옛 키"), hashlib.sha256)
    con = sqlite3.connect(f"file:{db}?mode=ro", uri=True)
    rows = con.execute("SELECT seq, prev_hash, hash, record FROM bo_audit_chain ORDER BY seq").fetchall()
    if not rows:
        print("체인에 줄이 없다")
        return 0
    bad = []
    prev = rows[0][1]
    upgraded = False
    counts = {96: 0, 64: 0}
    for seq, prev_hash, stored, record in rows:
        if prev_hash != prev:
            bad.append(f"{seq}: prevHash 가 앞 줄 hash 와 다르다")
        k = keys.get(len(stored))
        if k is None:
            bad.append(f"{seq}: hash 가 {len(stored)}자다 — 확인할 키가 없다" + (" (옛 HMAC-SHA256 키를 셋째 인자로 주세요)" if len(stored) == 64 else ""))
        else:
            counts[len(stored)] += 1
            if len(stored) == 96:
                upgraded = True
            elif upgraded:
                bad.append(f"{seq}: HMAC-SHA384 줄 뒤의 HMAC-SHA256 줄이다 — 옛 방식으로 되돌린 줄")
            mac = hmac.new(k[0], (prev_hash + record).encode("utf-8"), k[1]).hexdigest()
            if mac != stored:
                bad.append(f"{seq}: 다시 계산한 hash 가 저장값과 다르다")
        prev = stored
    print(f"첫 줄 seq {rows[0][0]} — prevHash 가 0 64개: {rows[0][1] == '0' * 64}")
    print(f"HMAC-SHA384 줄 {counts[96]}개 · HMAC-SHA256(옛) 줄 {counts[64]}개")
    print(f"줄 {len(rows)}개 중 어긋난 것 {len(bad)}개")
    for b in bad[:20]:
        print("  " + b)
    return 1 if bad else 0


if __name__ == "__main__":
    if len(sys.argv) not in (3, 4):
        print(USAGE, file=sys.stderr)
        sys.exit(2)
    sys.exit(main(*sys.argv[1:]))
