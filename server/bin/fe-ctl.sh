#!/usr/bin/env bash
# 업무 화면(FE, Next.js standalone) — 운영 판(releases/current/fe)을 띄운다. 포트 FE_PORT, /api 는 BE(BE_PORT)로 넘긴다. 값: lib/ports.sh. 설명: ../00. README.md · docs/25. 배포.md
HERE="$(cd "$(dirname "$0")" && pwd)"
source "$HERE/lib/ports.sh"
SAMPLE="$(cd "$HERE/.." && pwd)"
NAME="FE"
PORT=$FE_PORT
LOG="$SAMPLE/logs/fe-ctl.out"
# 운영 판(releases/current/fe — Next.js standalone 묶음)을 띄운다. 화면 코드를 빌드해도 떠 있는 화면 서버를 건드리지 않는다 (docs/25. 배포.md)
REL="$SAMPLE/../releases/current"
WORKDIR="$REL/fe"
API="http://127.0.0.1:$BE_PORT"
# BACKOFFICE_API — 공통 라이브러리(ipGate · brandingServer)가 읽는다. /api 넘김 주소는 빌드 때 묶음에 박힌다(release.sh build 가 같은 값으로 만든다)
START_CMD=(env PORT="$PORT" HOSTNAME=127.0.0.1 BACKOFFICE_API="$API" NODE_ENV=production node server.js)
WAIT_SEC=60
# 접속 주소 — 이 PC 에서만 열린다(127.0.0.1). PWA 설치는 localhost 로 연다 (../00. README.md §5 · docs/16. 화면.md §1-27)
ACCESS=(
  "웹  : http://127.0.0.1:$PORT/login"
  "PWA : http://localhost:$PORT/login — 설치: bin/pwa-local.sh open"
)
source "$HERE/lib/ctl-common.sh"
BUILD_FIX="\"$HERE/release.sh\" build && \"$HERE/release.sh\" deploy"
if [[ "${1:-}" == "start" || "${1:-}" == "restart" ]]; then
  if [[ ! -f "$WORKDIR/server.js" ]]; then
    echo "[fe-ctl] 오류: 운영 판의 화면 묶음이 없습니다 — $WORKDIR/server.js" >&2
    echo "[fe-ctl] 대안: $BUILD_FIX" >&2
    exit 1
  fi
  if ! grep -Eq "\"destination\": *\"$API/api/" "$WORKDIR/.next/routes-manifest.json" 2>/dev/null; then
    echo "[fe-ctl] 오류: 화면 묶음이 /api 를 BE($API)가 아닌 다른 주소로 넘기게 만들어져 있습니다" >&2
    echo "[fe-ctl] 대안: $BUILD_FIX" >&2
    exit 1
  fi
fi
ctl_main "$@"
