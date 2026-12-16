#!/usr/bin/env bash
# 업무 서버(BE, Spring Boot) — 운영 판(releases/current)을 띄운다. 포트는 lib/ports.sh 의 BE_PORT. 설명: ../00. README.md · docs/25. 배포.md
HERE="$(cd "$(dirname "$0")" && pwd)"
source "$HERE/lib/ports.sh"
SAMPLE="$(cd "$HERE/.." && pwd)"
NAME="BE"
PORT=$BE_PORT
LOG="$SAMPLE/logs/be-ctl.out"
# 운영 판(releases/current)을 띄운다 — 개발 빌드가 떠 있는 서버를 건드리지 않는다 (docs/25. 배포.md). 작업 폴더는 server (../data · ../keys 를 이 기준으로 읽는다)
REL="$SAMPLE/../releases/current"
WORKDIR="$SAMPLE"
# 스프링은 환경변수 SERVER_PORT 를 server.port 로 받는다. 도움말의 SBOM · CBOM 은 그 판에 든 파일을 읽는다
START_CMD=(env SERVER_PORT="$PORT" JAVA_OPTS="-Dbackoffice.boms.be-sbom=$REL/boms/be.cdx.json -Dbackoffice.boms.fe-sbom=$REL/boms/fe.cdx.json -Dbackoffice.boms.cbom=$REL/boms/cbom.json" "$REL/be/bin/server")
WAIT_SEC=180
source "$HERE/lib/ctl-common.sh"
if [[ "${1:-}" == "start" || "${1:-}" == "restart" ]] && [[ ! -x "$REL/be/bin/server" ]]; then
  echo "[be-ctl] 오류: 운영 판이 없습니다 — $REL/be/bin/server" >&2
  echo "[be-ctl] 대안: \"$HERE/release.sh\" build && \"$HERE/release.sh\" deploy" >&2
  exit 1
fi

# 시스템명 · 로고 · 파비콘 · 이름 글꼴 — conf/branding.env 를 별도 bash 로 읽어 BACKOFFICE_BRANDING_* 다섯 값만 환경변수로 넘긴다.
# 스프링이 환경변수를 backoffice.branding.* 로 받는다(이름 · 값 검사는 Branding.kt). 그림의 상대 경로는 conf/ 기준 → 절대 경로로 바꾼다
BRAND_FILE="$SAMPLE/conf/branding.env"
BRAND_KEYS=(BACKOFFICE_BRANDING_NAME BACKOFFICE_BRANDING_LOGO BACKOFFICE_BRANDING_FAVICON BACKOFFICE_BRANDING_NAME_FONT BACKOFFICE_BRANDING_NAME_FONT_TEXT)
load_branding() {
  [ -f "$BRAND_FILE" ] || return 0
  local out
  set -o pipefail
  # 다른 변수를 바꾸지 못하게 깨끗한 bash 에서 읽고, 다섯 값만 NUL 로 나눠 돌려받는다
  if ! out=$(env -i bash -c 'set -e; source "$1"; shift; for k in "$@"; do printf "%s=%s\0" "$k" "${!k-}"; done' _ "$BRAND_FILE" "${BRAND_KEYS[@]}" 2>&1 | tr '\0' '\n'); then
    echo "[be-ctl] 오류: $BRAND_FILE 을 읽지 못했습니다 — $out" >&2
    echo "[be-ctl] 대안: 형식(conf/branding.env.example)대로 고치거나 파일을 치우고 다시 기동하세요 — mv \"$BRAND_FILE\" \"$BRAND_FILE.off\"" >&2
    exit 1
  fi
  local line k v
  while IFS= read -r line; do
    k=${line%%=*}
    v=${line#*=}
    case "$k" in
      BACKOFFICE_BRANDING_LOGO | BACKOFFICE_BRANDING_FAVICON)
        [ -n "$v" ] && [ "${v#/}" = "$v" ] && v="$SAMPLE/conf/$v"
        ;;
    esac
    export "$k=$v"
  done <<<"$out"
  echo "[be-ctl] 시스템명 · 로고 설정: $BRAND_FILE"
}
case "${1:-}" in
  start | restart) load_branding ;;
esac

ctl_main "$@"
