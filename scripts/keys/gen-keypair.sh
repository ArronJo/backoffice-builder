#!/usr/bin/env bash
# 양자내성 공개키 쌍(ML-KEM-1024 · ML-DSA-87)을 만들어 파일에 쓰거나 표준출력으로 내보낸다.
#
# 사용법: gen-keypair.sh <kem|dsa> [출력 경로 접두어]
#   예) gen-keypair.sh dsa keys/sign        → keys/sign.key (서명 키) · keys/sign.pub (검증 키)
#   예) gen-keypair.sh dsa | <받을 프로그램> → 비공개 키 · 공개 키 순서로 표준출력에, 요약은 표준에러로 낸다
#
# 키 이름 — "개인키" 는 쓰지 않는다. AES 키(docs/10. 암호화/02. 개인키 암호.md)와 헷갈린다
#   kem : 역캡슐화 키(.key, 비공개) · 캡슐화 키(.pub, 공개)   — FIPS 203 decapsulation / encapsulation key
#   dsa : 서명 키(.key, 비공개) · 검증 키(.pub, 공개)          — docs/10. 암호화/07. 전자서명.md §3
#                                            표준출력이 터미널 · 일반 파일이면 거부한다 (lib/stdout-guard.sh)
# 종료코드: 0 성공 · 1 오류 · 2 사용법 틀림
#
# 알고리즘: docs/10. 암호화/05. 공개키 암호.md §2-1 (KEM) · 07. 전자서명.md §2 (DSA)
# 키는 직접 만들지 않고 openssl genpkey 를 쓴다 — FIPS provider(검증 판)만 켜서 쓴다 (lib/openssl-fips.sh).
# 쓸 openssl 은 환경변수 OPENSSL 로 정한다 — FIPS provider 를 설치한 빌드여야 한다 (00. README.md §1).
#
# 파일 형식 (docs/10. 암호화/06. 키 발급.md §3)
#   Algorithm: ML-DSA-87              ← 메타데이터. BEGIN 줄 앞에 둔다 (RFC 7468 §2 가 허용)
#   ...
#   -----BEGIN PRIVATE KEY-----       ← 표준 PEM 그대로
set -euo pipefail

usage() {
  echo "사용법: $0 <kem|dsa> [출력 경로 접두어]" >&2
  exit 2
}

[ $# -eq 1 ] || [ $# -eq 2 ] || usage
type=$1
prefix=${2:-} # 비어 있으면 표준출력

# shellcheck source=lib/stdout-guard.sh
. "$(dirname "$0")/lib/stdout-guard.sh"

case "$type" in
  kem)
    alg=ML-KEM-1024
    std="FIPS 203"
    purpose_id=key-exchange
    purpose="키 교환"
    purpose_doc="docs/10. 암호화/05. 공개키 암호.md"
    priv_name="역캡슐화 키"
    pub_name="캡슐화 키"
    priv_type=decapsulation
    pub_type=encapsulation
    ;;
  dsa)
    alg=ML-DSA-87
    std="FIPS 204"
    purpose_id=digital-signature
    purpose="전자서명"
    purpose_doc="docs/10. 암호화/07. 전자서명.md"
    priv_name="서명 키"
    pub_name="검증 키"
    priv_type=signing
    pub_type=verification
    ;;
  *) usage ;;
esac

# 표준출력으로 낼 때는 받는 곳부터 확인한다 — 종류 검사(사용법 오류)가 먼저다
[ -n "$prefix" ] || guard_stdout


# 이미 있는 키를 덮어쓰면, 그 키로 감싼 키·서명한 데이터를 다시는 풀거나 검증할 수 없다
if [ -n "$prefix" ]; then
  priv="$prefix.key"
  pub="$prefix.pub"
  for f in "$priv" "$pub"; do
    if [ -e "$f" ]; then
      echo "오류: $f 이 이미 있다. 덮어쓰지 않는다" >&2
      exit 1
    fi
  done
fi

work=$(mktemp -d)
cleanup() { rm -rf "$work"; }
trap cleanup EXIT

# 키는 FIPS 140-3 검증 모듈 안에서만 만든다 — 아니면 멈춘다 (docs/10. 암호화/06. 키 발급.md §1-5)
# shellcheck source=lib/openssl-fips.sh
. "$(dirname "$0")/lib/openssl-fips.sh"
fips_setup "$work"

fail() {
  echo "오류: $1" >&2
  exit 1
}

umask 077 # 비공개 키는 소유자만 읽고 쓴다 (-rw-------)

# 키는 임시 폴더에서 만들고 검사한 뒤에 내보낸다 — 실패해도 반쯤 만든 파일이 남지 않는다
"$OPENSSL" genpkey -algorithm "$alg" >"$work/priv.pem" 2>"$work/err" ||
  fail "$alg 키 생성 실패 — $(head -1 "$work/err")"
"$OPENSSL" pkey -in "$work/priv.pem" -pubout >"$work/pub.pem" || fail "$pub_name 추출 실패"

# 공개 키 원본 길이 — PEM 안의 BIT STRING 길이에서 앞의 1바이트(남는 비트 수 표시)를 뺀 값
pub_len=$("$OPENSSL" pkey -pubin -in "$work/pub.pem" -outform DER | "$OPENSSL" asn1parse -inform DER |
  awk '/BIT STRING/ { sub(/.*l= */, ""); sub(/ .*/, ""); print $0 - 1 }')

created=$(date -u +%Y-%m-%dT%H:%M:%SZ)
tool=$FIPS_TOOL

# 메타데이터를 BEGIN 줄 앞에 붙인다. RFC 7468 §2 는 경계 밖 데이터를 허용하고
# 파서가 그 때문에 오동작하면 안 된다고 정한다. 아래 쌍 확인이 이 파일을 그대로 읽어 실제로 확인한다.
header() { # $1 = Key-Type 값 ($priv_type | $pub_type)
  echo "Algorithm: $alg"
  echo "Standard: $std"
  echo "Purpose: $purpose_id"
  echo "Key-Type: $1"
  [ "$1" = "$pub_type" ] && echo "Public-Key-Length: $pub_len bytes"
  echo "Created: $created"
  echo "Tool: $tool"
}
{ header "$priv_type" && cat "$work/priv.pem"; } >"$work/priv"
{ header "$pub_type" && cat "$work/pub.pem"; } >"$work/pub"

# 메타데이터를 붙인 최종 내용으로, 두 키가 정말 한 쌍인지 실제로 써 보고 확인한다
case "$type" in
  kem)
    # 캡슐화 키로 비밀값을 감싸고(encap) 역캡슐화 키로 풀어(decap) 같은 값이 나오는지 본다
    "$OPENSSL" pkeyutl -encap -pubin -inkey "$work/pub" -out "$work/ct" -secret "$work/s1" >/dev/null 2>&1 &&
      "$OPENSSL" pkeyutl -decap -inkey "$work/priv" -in "$work/ct" -out "$work/s2" >/dev/null 2>&1 &&
      cmp -s "$work/s1" "$work/s2" ||
      fail "자체 확인 실패 — encap/decap 결과가 다르다"
    check="통과 — 캡슐화 키로 감싼 비밀값($(wc -c <"$work/s1" | tr -d ' ')바이트)을 역캡슐화 키로 풀어 같은 값을 얻었다"
    ;;
  dsa)
    # 서명 키로 서명하고 검증 키로 검증되는지 본다
    printf 'keypair self-check' >"$work/msg"
    "$OPENSSL" pkeyutl -sign -inkey "$work/priv" -in "$work/msg" -out "$work/sig" >/dev/null 2>&1 &&
      "$OPENSSL" pkeyutl -verify -pubin -inkey "$work/pub" -in "$work/msg" -sigfile "$work/sig" >/dev/null 2>&1 ||
      fail "자체 확인 실패 — 서명 검증이 안 된다"
    check="통과 — 서명 키로 만든 서명($(wc -c <"$work/sig" | tr -d ' ')바이트)이 검증 키로 검증됐다"
    ;;
esac

perm() { ls -l "$1" | awk '{sub(/[@+.]$/, "", $1); print $1}'; }

if [ -n "$prefix" ]; then
  set -o noclobber # 검사와 쓰기 사이에 파일이 생겨도 덮어쓰지 않는다
  cat "$work/priv" >"$priv" || fail "$priv 쓰기 실패"
  cat "$work/pub" >"$pub" || {
    rm -f "$priv"
    fail "$pub 쓰기 실패"
  }
  chmod 644 "$pub" # 공개 키는 나눠 주는 것이라 누구나 읽어도 된다
  priv_where="$priv
             권한 $(perm "$priv")"
  pub_where="$pub
             권한 $(perm "$pub")"
  exec 3>&1 # 요약은 표준출력으로
else
  cat "$work/priv" "$work/pub"
  priv_where="표준출력 (첫 번째 블록)"
  pub_where="표준출력 (두 번째 블록)"
  exec 3>&2 # 표준출력에는 키만 나가게 요약은 표준에러로
fi

# 아래 값은 길이·권한처럼 잴 수 있는 것은 실제로 잰 값이다
cat >&3 <<EOF
키 쌍 생성 완료
  알고리즘 : $alg ($std)
  용도     : $purpose ($purpose_doc)
  쌍 확인  : $check
  비공개 키: $priv_name — 형식 메타데이터 머리글 + PEM (PKCS#8)
             $priv_where
  공개 키  : $pub_name — 형식 메타데이터 머리글 + PEM (SubjectPublicKeyInfo), 원본 ${pub_len}바이트
             $pub_where
  생성시각 : $created
  도구     : $tool
EOF
