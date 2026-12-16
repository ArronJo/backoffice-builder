#!/usr/bin/env python3
# 감사 로그 체인을 서버 코드 없이 다시 계산해 본다 — 설명: scripts/00. README.md, 계산식: docs/09. 감사 로그/02. 레코드.md §4-10
#   hash = HMAC-SHA256(키, prevHash 64자 ‖ 레코드 UTF-8 바이트), 첫 줄 prevHash = "0" 64개 (docs/09. 감사 로그/01. 요구사항.md §1-6)
# 파이썬 표준 라이브러리만 쓴다 (hmac · hashlib · sqlite3). DB 는 읽기 전용으로 연다. 키 값은 화면에 찍지 않는다.
# 정리(5년)로 앞쪽 줄이 지워졌으면 첫 줄의 prevHash 는 0 64개가 아니다 — 그때는 이어짐만 본다.
# 사용: python3 -I scripts/check/verify-audit-chain.py <DB 파일> <HMAC 키 파일(JWK)>
# 종료코드: 0 모두 일치 · 1 어긋난 줄이 있다 · 2 사용법 틀림
import base64
import hashlib
import hmac
import json
import sqlite3
import sys


def main(db, key_file):
    jwk = json.load(open(key_file, encoding="utf-8"))
    if jwk.get("purpose") != "audit-log-chain":
        sys.exit(f"감사 로그 체인 키가 아니다 (purpose={jwk.get('purpose')})")
    key = base64.urlsafe_b64decode(jwk["k"] + "=" * (-len(jwk["k"]) % 4))
    con = sqlite3.connect(f"file:{db}?mode=ro", uri=True)
    rows = con.execute("SELECT seq, prev_hash, hash, record FROM bo_audit_chain ORDER BY seq").fetchall()
    if not rows:
        print("체인에 줄이 없다")
        return 0
    bad = []
    prev = rows[0][1]
    for seq, prev_hash, stored, record in rows:
        if prev_hash != prev:
            bad.append(f"{seq}: prevHash 가 앞 줄 hash 와 다르다")
        mac = hmac.new(key, (prev_hash + record).encode("utf-8"), hashlib.sha256).hexdigest()
        if mac != stored:
            bad.append(f"{seq}: 다시 계산한 hash 가 저장값과 다르다")
        prev = stored
    print(f"첫 줄 seq {rows[0][0]} — prevHash 가 0 64개: {rows[0][1] == '0' * 64}")
    print(f"줄 {len(rows)}개 중 어긋난 것 {len(bad)}개")
    for b in bad[:20]:
        print("  " + b)
    return 1 if bad else 0


if __name__ == "__main__":
    if len(sys.argv) != 3:
        print("사용: python3 -I scripts/check/verify-audit-chain.py <DB 파일> <HMAC 키 파일>", file=sys.stderr)
        sys.exit(2)
    sys.exit(main(sys.argv[1], sys.argv[2]))
