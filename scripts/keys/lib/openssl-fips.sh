# shellcheck shell=bash
# 키 발급을 FIPS 140-3 검증 모듈 안에서만 하게 한다. gen-secret-key.sh · gen-keypair.sh 가 함께 쓴다.
# 근거 · 검증 판: docs/10. 암호화/06. 키 발급.md §1-4 · §1-5
#
#   - OpenSSL 의 FIPS provider 와 base provider(인코딩 · 파일 입출력만)만 켠다. default provider 는 켜지 않는다
#     → FIPS 에 없는 알고리즘은 실패한다. 검증되지 않은 구현으로 조용히 내려가는 길이 없다
#   - FIPS provider 의 판이 검증 판과 다르거나, 켜지지 않았거나(자체 시험 · 무결성 검사 실패 포함),
#     난수 생성기가 FIPS provider 것이 아니면 키를 만들지 않고 멈춘다
#
# 쓰는 법: work 폴더를 만든 뒤 `fips_setup "$work"` 를 부른다. 성공하면 OPENSSL · OPENSSL_CONF · FIPS_TOOL 이 정해진다.

# 인증서 #5586 이 검증한 판 (docs/10. 암호화/06. 키 발급.md §1-4)
FIPS_PROVIDER_VERSION=3.5.9
FIPS_CERT="FIPS 140-3 #5586"

fips_fail() {
  echo "오류: $1" >&2
  echo "      FIPS 검증 OpenSSL 을 만드는 법: scripts/00. README.md §1" >&2
  exit 1
}

fips_setup() { # $1 = 임시 폴더 (설정 파일을 둔다)
  OPENSSL=${OPENSSL:-openssl}
  command -v "$OPENSSL" >/dev/null 2>&1 || fips_fail "$OPENSSL 을 찾을 수 없다 (OPENSSL=<경로> 로 지정)"

  # "OPENSSLDIR: "<경로>"" — fipsinstall 이 만든 fipsmodule.cnf(무결성 기준값)가 여기 있다
  local dir mod
  dir=$("$OPENSSL" version -d 2>/dev/null | sed -n 's/^OPENSSLDIR: "\(.*\)"$/\1/p')
  mod="$dir/fipsmodule.cnf"
  [ -n "$dir" ] && [ -f "$mod" ] || fips_fail "FIPS 모듈 설정($mod)이 없다 — $("$OPENSSL" version 2>&1 | head -1) 은 FIPS provider 를 설치한 빌드가 아니다"

  cat >"$1/fips-only.cnf" <<EOF
config_diagnostics = 1
openssl_conf = openssl_init
.include $mod
[openssl_init]
providers = provider_sect
alg_section = algorithm_sect
[provider_sect]
fips = fips_sect
base = base_sect
[base_sect]
activate = 1
[algorithm_sect]
default_properties = fips=yes
EOF
  export OPENSSL_CONF="$1/fips-only.cnf"

  # FIPS provider 가 켜졌고(자체 시험 · 무결성 검사 통과) 판이 검증 판인지
  local list name ver status
  list=$("$OPENSSL" list -providers -verbose 2>&1) || fips_fail "FIPS provider 를 불러오지 못했다 — $(printf '%s' "$list" | head -2 | tr '\n' ' ')"
  name=$(printf '%s\n' "$list" | awk '/^  fips$/ {f = 1; next} /^  [^ ]/ {f = 0} f && /name:/ {sub(/^ *name: */, ""); print; exit}')
  ver=$(printf '%s\n' "$list" | awk '/^  fips$/ {f = 1; next} /^  [^ ]/ {f = 0} f && /version:/ {print $2; exit}')
  status=$(printf '%s\n' "$list" | awk '/^  fips$/ {f = 1; next} /^  [^ ]/ {f = 0} f && /status:/ {print $2; exit}')
  [ "$name" = "OpenSSL FIPS Provider" ] && [ "$status" = active ] || fips_fail "FIPS provider 가 켜지지 않았다 (이름 '${name:-없음}', 상태 '${status:-없음}')"
  [ "$ver" = "$FIPS_PROVIDER_VERSION" ] || fips_fail "FIPS provider 판이 $ver 이다 — 검증 판은 $FIPS_PROVIDER_VERSION ($FIPS_CERT)"
  printf '%s\n' "$list" | grep -q '^  default$' && fips_fail "default provider 가 켜져 있다 — FIPS 밖 알고리즘으로 내려갈 수 있다"

  # 키의 재료인 난수가 FIPS provider 의 DRBG 에서 나오는지
  "$OPENSSL" list -random-instances 2>/dev/null | awk '/^primary:/ {getline; print}' | grep -q '@ fips' ||
    fips_fail "난수 생성기가 FIPS provider 것이 아니다"

  FIPS_TOOL="$("$OPENSSL" version) · FIPS provider $ver ($FIPS_CERT)"
}
