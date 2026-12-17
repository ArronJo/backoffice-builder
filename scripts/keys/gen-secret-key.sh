#!/usr/bin/env bash
# 비밀키(AES 키 · HMAC 키 · 비밀번호 페퍼)를 무작위로 만들어 파일에 쓰거나 표준출력으로 내보낸다.
#
# 사용법: gen-secret-key.sh <aes|backup|upload|hmac> --kid <1~65535> [출력 파일]
#         gen-secret-key.sh pepper [--kid <1~65535>] [출력 파일]
#         gen-secret-key.sh service [출력 파일]  — 서비스 서버 간 API 서명 키 (keys/service-api-hmac-sha384.key)
#   예) gen-secret-key.sh aes --kid 1 keys/personal-data-aes-256-kid1.key → 파일에 쓴다. 키 값은 화면에 찍지 않는다
#   예) gen-secret-key.sh hmac --kid 1 | <받을 프로그램> → 키 파일 내용을 표준출력으로, 요약은 표준에러로 낸다
#                                                 표준출력이 터미널 · 일반 파일이면 거부한다 (lib/stdout-guard.sh)
# 종료코드: 0 성공 · 1 오류 · 2 사용법 틀림
#
# 무작위 값은 직접 만들지 않고 openssl rand 를 쓴다 (docs/10. 암호화/06. 키 발급.md §1-1).
# openssl 은 FIPS provider 만 켜서 쓴다 — 난수도 FIPS provider 의 DRBG 에서 나온다 (lib/openssl-fips.sh).
#
# 파일 형식: JWK (RFC 7517 — JSON 으로 키를 적는 표준). docs/10. 암호화/06. 키 발급.md §3
#   kty     "oct" — 대칭키 (RFC 7518 §6.4)
#   alg     "A256GCM" · "HS384" (RFC 7518 §5.1 · §3.1)
#   key_ops 허용 연산 (RFC 7517 §4.3)
#   k       키 값, base64url (RFC 7518 §6.4.1)
#   kid     키 ID (RFC 7517 §4.5) — AES · 백업 · 감사 로그(hmac) 키는 필수, 페퍼는 선택(없으면 서버가 kid 1 로 본다)
#           AES 는 저장값 앞 2바이트에 (docs/10. 암호화/02. 개인키 암호.md §2-6), 페퍼는 해시 앞 {p<kid>} 에 들어간다 (04. 비밀번호 해시.md §4-3)
#   purpose · created · tool — 이 프로젝트가 붙인 멤버. 모르는 멤버는 무시해야 한다 (RFC 7517 §4)
if [ -z "${BASH_VERSION:-}" ]; then
  if command -v bash >/dev/null 2>&1; then exec bash "$0" "$@"; fi
  echo "bash 가 필요하다." >&2
  exit 1
fi
set +o posix 2>/dev/null || true
set -euo pipefail

usage() {
  echo "사용법: $0 <aes|backup|upload|hmac> --kid <1~65535> [출력 파일]" >&2
  echo "        $0 pepper [--kid <1~65535>] [출력 파일]" >&2
  echo "        $0 service [출력 파일]" >&2
  exit 2
}

[ $# -ge 1 ] || usage
type=$1
shift
kid=
if [ "${1:-}" = "--kid" ]; then
  [ $# -ge 2 ] || usage
  kid=$2
  shift 2
fi
[ $# -le 1 ] || usage
out=${1:-} # 비어 있으면 표준출력

# 키 ID — 바꾸는 키라 저장값이 어느 키로 만들어졌는지 알아야 한다.
#   aes · backup : 필수
#   pepper       : 선택. 없으면 서버가 kid 1 로 본다 — 페퍼를 바꿀 때 새 파일에 2 부터 붙인다 (docs/10. 암호화/04. 비밀번호 해시.md §4-3)
#   hmac         : 필수 — 감사 로그 줄마다 kid 를 적어 어느 키로 확인할지 정한다. 바꿀 때 새 번호 (docs/10. 암호화/03. 해시.md §3)
check_kid() {
  case "$kid" in
    '' | *[!0-9]* | 0*) usage ;; # 빈 값 · 숫자 아님 · 0 으로 시작
  esac
  [ "$kid" -le 65535 ] || usage
}
if [ "$type" = aes ] || [ "$type" = backup ] || [ "$type" = upload ] || [ "$type" = hmac ]; then
  check_kid
elif [ "$type" = pepper ]; then
  [ -z "$kid" ] || check_kid
elif [ -n "$kid" ]; then
  usage
fi

# shellcheck source=lib/stdout-guard.sh
. "$(dirname "$0")/lib/stdout-guard.sh"

# 키 길이(바이트)
#   aes  : AES-256 은 키가 256비트 = 32바이트
#   hmac · pepper · service : HMAC-SHA384 는 키를 해시 출력 길이(48바이트 = 384비트)로 둔다 (RFC 2104 §3, CNSA 2.0 — 2026-12-17 전: HMAC-SHA256 · 32바이트)
# purpose_id 는 파일에 들어가는 값이라 ASCII 로 둔다
case "$type" in
  aes)
    bytes=32
    alg=AES-256-GCM
    jwk_alg=A256GCM
    key_ops='["encrypt", "decrypt"]'
    purpose_id=personal-data-encryption
    purpose="개인정보 암호화 (docs/10. 암호화/02. 개인키 암호.md)"
    ;;
  backup)
    bytes=32
    alg=AES-256-GCM
    jwk_alg=A256GCM
    key_ops='["encrypt", "decrypt"]'
    purpose_id=db-backup
    purpose="DB 백업 암호화 (docs/12. 백업.md §1-4)"
    ;;
  upload)
    bytes=32
    alg=AES-256-GCM
    jwk_alg=A256GCM
    key_ops='["encrypt", "decrypt"]'
    purpose_id=upload-file-encryption
    purpose="업로드 파일 암호화 (docs/21. 파일 저장.md §3)"
    ;;
  hmac)
    bytes=48
    alg=HMAC-SHA384
    jwk_alg=HS384
    key_ops='["sign", "verify"]'
    purpose_id=audit-log-chain
    purpose="감사 로그 체인 (docs/10. 암호화/03. 해시.md)"
    ;;
  pepper)
    bytes=48
    alg=HMAC-SHA384
    jwk_alg=HS384
    key_ops='["sign", "verify"]'
    purpose_id=password-pepper
    purpose="비밀번호 페퍼 (docs/10. 암호화/04. 비밀번호 해시.md §4)"
    ;;
  service)
    # 서비스 서버와 나눠 갖는 키 — BO 서버 서명 확인 · 회원번호 조회값 (core/libs/be/starter/.../service/ServiceAuth.kt)
    bytes=48
    alg=HMAC-SHA384
    jwk_alg=HS384
    key_ops='["sign", "verify"]'
    purpose_id=service-api
    purpose="서비스 서버 간 API 서명 (개인정보 유출 공지 조회)"
    ;;
  *) usage ;;
esac

# 표준출력으로 낼 때는 받는 곳부터 확인한다 — 종류 검사(사용법 오류)가 먼저다
[ -n "$out" ] || guard_stdout

# 이미 있는 키를 덮어쓰면, 그 키로 암호화한 데이터·HMAC 을 단 로그를 다시는 검증·복호화할 수 없다
if [ -n "$out" ] && [ -e "$out" ]; then
  echo "오류: $out 이 이미 있다. 덮어쓰지 않는다" >&2
  exit 1
fi

umask 077 # 만든 파일은 소유자만 읽고 쓴다 (-rw-------)
work=$(mktemp -d)
cleanup() { rm -rf "$work"; }
trap cleanup EXIT

# 키는 FIPS 140-3 검증 모듈 안에서만 만든다 — 아니면 멈춘다 (docs/10. 암호화/06. 키 발급.md §1-5)
# shellcheck source=lib/openssl-fips.sh
. "$(dirname "$0")/lib/openssl-fips.sh"
fips_setup "$work"

# 키는 임시 폴더에서 만들고 검사한 뒤에 내보낸다
if ! "$OPENSSL" rand -out "$work/raw" "$bytes"; then
  echo "오류: 키 생성 실패" >&2
  exit 1
fi

# base64url — base64 에서 + → -, / → _ 로 바꾸고 끝의 = 를 뗀다 (RFC 7515 §2 의 Base64url Encoding)
k=$("$OPENSSL" base64 -A -in "$work/raw" | tr '+/' '-_' | tr -d '=')

# 만든 값을 거꾸로 풀어 원래 키와 같은지 다시 확인한다
pad=$(((4 - ${#k} % 4) % 4))
{
  printf '%s' "$k" | tr -- '-_' '+/'
  [ "$pad" -gt 0 ] && printf '=%.0s' $(seq "$pad")
  echo
} | "$OPENSSL" base64 -d -A >"$work/back"
actual=$(wc -c <"$work/back" | tr -d ' ')
if [ "$actual" -ne "$bytes" ] || ! cmp -s "$work/raw" "$work/back"; then
  echo "오류: 키 인코딩 확인 실패 (${actual}바이트, 기대 ${bytes}바이트)" >&2
  exit 1
fi

created=$(date -u +%Y-%m-%dT%H:%M:%SZ)
tool=$FIPS_TOOL

# kid 는 문자열로 적는다 (RFC 7517 §4.5 "The "kid" value is a case-sensitive string")
kid_line=
[ -z "$kid" ] || kid_line=$(printf '\n  "kid": "%s",' "$kid")

key_file() {
  cat <<EOF
{
  "kty": "oct",
  "alg": "$jwk_alg",
  "key_ops": $key_ops,
  "k": "$k",$kid_line
  "purpose": "$purpose_id",
  "created": "$created",
  "tool": "$tool"
}
EOF
}

if [ -n "$out" ]; then
  set -o noclobber # 검사와 쓰기 사이에 파일이 생겨도 덮어쓰지 않는다
  key_file >"$out"
  where="파일     : $out
  권한     : $(ls -l "$out" | awk '{sub(/[@+.]$/, "", $1); print $1}')"
  exec 3>&1 # 요약은 표준출력으로
else
  key_file
  where="출력     : 표준출력 (파일로 쓰지 않았다)"
  exec 3>&2 # 표준출력에는 키만 나가게 요약은 표준에러로
fi

# 아래 값은 길이·권한처럼 잴 수 있는 것은 실제로 잰 값이다
cat >&3 <<EOF
비밀키 생성 완료
  $where
  알고리즘 : $alg (JWK alg "$jwk_alg")${kid:+
  키 ID    : $kid}
  용도     : $purpose
  길이     : ${actual}바이트 ($((actual * 8))비트)
  형식     : JWK (RFC 7517), kty "oct"
  생성시각 : $created
  도구     : $tool
EOF
