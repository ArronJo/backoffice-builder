#!/usr/bin/env bash
# 운영 배포 — 산출물을 만들고(build), 띄우고(deploy), 되돌린다(rollback). 설명: docs/25. 배포.md
#   releases/<x.y.z+빌드>/  be/(bin · lib)  fe/(standalone)  boms/  VERSION
#   releases/current        지금 쓰는 판을 가리키는 링크 — be-ctl.sh · fe-ctl.sh 가 이것을 띄운다
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
source "$HERE/lib/ports.sh"
SERVER="$(cd "$HERE/.." && pwd)"
ROOT="$(cd "$SERVER/.." && pwd)"
REL_DIR="$ROOT/releases"
KEEP=3
API="http://127.0.0.1:$BE_PORT"

usage() {
  cat <<EOF
사용법: $0 <명령>
  build            산출물을 만든다 — releases/<x.y.z+빌드>/
  deploy [판]      DB 를 백업하고 그 판(없으면 가장 최근 판)으로 바꿔 띄운다. 확인에 실패하면 앞 판으로 되돌린다
  rollback         지금 판의 바로 앞 판으로 되돌린다 (코드만 — DB 는 그대로)
  list             판 목록 (* 가 지금 판)
  help             이 안내
EOF
}

err() {
  echo "[release] 오류: $1" >&2
  shift
  for alt in "$@"; do echo "[release] 대안: $alt" >&2; done
  exit 1
}

say() { echo "[release] $*"; }

# 판 이름은 x.y.z+yyMMddHHmmss — 빌드 시각 순서가 곧 판 순서다
releases() { find "$REL_DIR" -mindepth 1 -maxdepth 1 -type d -name '*+*' -exec basename {} \; 2>/dev/null | sort -t+ -k2; }
current() { [ -L "$REL_DIR/current" ] && readlink "$REL_DIR/current" || true; }

do_build() {
  local ver stamp id tmp
  ver=$(sed -n 's/^version=//p' "$ROOT/core/gradle.properties")
  [ -n "$ver" ] || err "core/gradle.properties 에서 version 을 읽지 못했습니다" "grep version \"$ROOT/core/gradle.properties\" 로 version=x.y.z 줄이 있는지 확인하세요"
  stamp=$(TZ=Asia/Seoul date +%y%m%d%H%M%S)
  id="$ver+$stamp"
  tmp="$REL_DIR/.building-$id"
  mkdir -p "$REL_DIR"
  rm -rf "$REL_DIR"/.building-*

  say "1/5 SVG 검사 (화면 파일)"
  (cd "$SERVER" && java -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 ../core/cli/src/main/java/backoffice/cli/SvgCheck.java fe/src fe/public) ||
    err "화면 폴더에 허용 목록 밖의 SVG 가 있습니다" "위 출력의 파일을 고친 뒤 다시 실행하세요 — $0 build"

  say "2/5 BE 묶음 · SBOM · CBOM ($id)"
  (cd "$ROOT/core" && ./gradlew --no-daemon -q -PbuildStamp="$stamp" :server:installDist :cli:installDist cyclonedxBom cbom) ||
    err "BE 빌드에 실패했습니다" "(cd \"$ROOT/core\" && ./gradlew :server:installDist) 로 오류를 보고 고친 뒤 $0 build"

  say "3/5 화면 묶음 (공통 화면 라이브러리를 새로 설치하고 /api 를 $API 로)"
  (cd "$SERVER/fe" && rm -rf node_modules/@backoffice/fe .next && npm install --no-audit --no-fund >/dev/null && BACKOFFICE_API="$API" npm run build >/dev/null) ||
    err "화면 빌드에 실패했습니다" "(cd \"$SERVER/fe\" && BACKOFFICE_API=$API npm run build) 로 오류를 보고 고친 뒤 $0 build"
  (cd "$ROOT/core" && cli/build/install/cli/bin/cli oss ../server/fe/public/oss.json BE=build/reports/cyclonedx/bom.json FE=../server/fe/fe.cdx.json >/dev/null) ||
    err "오픈소스 고지 목록을 만들지 못했습니다" "(cd \"$ROOT/core\" && cli/build/install/cli/bin/cli oss ../server/fe/public/oss.json BE=build/reports/cyclonedx/bom.json FE=../server/fe/fe.cdx.json)"

  say "4/5 묶기 — $tmp"
  mkdir -p "$tmp/be" "$tmp/fe/.next" "$tmp/boms"
  cp -R "$SERVER/be/build/install/server/." "$tmp/be/"
  cp -R "$SERVER/fe/.next/standalone/." "$tmp/fe/"
  cp -R "$SERVER/fe/.next/static" "$tmp/fe/.next/static"
  cp -R "$SERVER/fe/public" "$tmp/fe/public"
  cp "$ROOT/core/build/reports/cyclonedx/bom.json" "$tmp/boms/be.cdx.json"
  cp "$ROOT/core/build/reports/cbom/cbom.json" "$tmp/boms/cbom.json"
  cp "$SERVER/fe/fe.cdx.json" "$tmp/boms/fe.cdx.json"
  echo "$id" >"$tmp/VERSION"

  say "5/5 확인"
  local f
  for f in be/bin/server fe/server.js fe/.next/routes-manifest.json fe/public/oss.json boms/be.cdx.json boms/cbom.json boms/fe.cdx.json; do
    [ -s "$tmp/$f" ] || err "묶음에 $f 가 없습니다" "$0 build 를 다시 실행하세요. 다시 실패하면 위 단계의 출력을 확인하세요"
  done
  grep -Eq "\"destination\": *\"$API/api/" "$tmp/fe/.next/routes-manifest.json" ||
    err "화면 묶음이 /api 를 $API 로 넘기지 않습니다" "$0 build 를 다시 실행하세요"
  unzip -p "$tmp/be/lib/server-$ver.jar" META-INF/MANIFEST.MF | grep -q "Implementation-Version: $id" ||
    err "BE jar 의 판이 $id 가 아닙니다" "$0 build 를 다시 실행하세요"
  mv "$tmp" "$REL_DIR/$id"
  say "만들었습니다 — releases/$id ($(du -sh "$REL_DIR/$id" | cut -f1))"
  prune
  say "띄우려면: $0 deploy"
}

# 최근 KEEP 판만 남긴다 — 지금 판은 지우지 않는다
prune() {
  local cur all n
  cur=$(current)
  all=$(releases)
  n=$(printf '%s\n' "$all" | grep -c . || true)
  [ "$n" -gt "$KEEP" ] || return 0
  printf '%s\n' "$all" | head -n $((n - KEEP)) | while read -r old; do
    [ "$old" = "$cur" ] && continue
    rm -rf "${REL_DIR:?}/$old"
    say "오래된 판을 지웠습니다 — $old"
  done
}

restart_all() {
  "$HERE/be-ctl.sh" restart --no-tail && "$HERE/fe-ctl.sh" restart --no-tail
}

healthy() {
  local login health
  login=$(curl -s -o /dev/null -w '%{http_code}' "http://127.0.0.1:$FE_PORT/login")
  health=$(curl -s -X POST "http://127.0.0.1:$FE_PORT/api/health")
  [ "$login" = "200" ] && printf '%s' "$health" | grep -q '"status":"UP"'
}

switch_to() {
  ln -sfn "$1" "$REL_DIR/current"
  say "지금 판 → $1"
}

do_deploy() {
  local id="${1:-}" prev backup
  [ -n "$id" ] || id=$(releases | tail -1)
  [ -n "$id" ] || err "만든 판이 없습니다" "$0 build"
  [ -f "$REL_DIR/$id/VERSION" ] || err "판 $id 가 없습니다" "$0 list 로 판 이름을 확인하세요"
  prev=$(current)
  [ "$prev" = "$id" ] && say "이미 지금 판입니다 — $id. 다시 띄웁니다"

  say "1/3 DB 백업 (배포 직전)"
  # 처음 배포는 DB 가 아직 없다 — 백업할 것이 없으므로 건너뛰고, 서버가 기동하며 DB 를 만든다
  if [ ! -e "$ROOT/data/backoffice.db" ] && [ -z "$prev" ]; then
    say "DB 가 아직 없어 백업을 건너뜁니다 (처음 배포)"
  else
    backup=$(java --enable-native-access=ALL-UNNAMED -cp "$REL_DIR/$id/be/lib/*" backoffice.server.cli.CreateBackup "$ROOT/data/backoffice.db" "$ROOT/keys/db-backup-aes-256-kid1.key" "$ROOT/backups") ||
      err "DB 백업에 실패해 배포하지 않았습니다" "키 파일($ROOT/keys/db-backup-aes-256-kid1.key)과 DB($ROOT/data/backoffice.db)가 있는지 확인한 뒤 $0 deploy $id"
    say "백업 — $backup"
  fi

  say "2/3 바꿔 띄우기"
  switch_to "$id"
  if restart_all && healthy; then
    say "3/3 확인 — /login 200 · /api/health UP"
    say "배포했습니다 — $id"
    return 0
  fi
  if [ -n "$prev" ] && [ "$prev" != "$id" ]; then
    say "확인에 실패해 앞 판으로 되돌립니다 — $prev"
    switch_to "$prev"
    restart_all
    err "판 $id 가 정상으로 뜨지 않아 앞 판 $prev 로 되돌렸습니다 (DB 는 그대로)" "\"$HERE/be-ctl.sh\" tail 200 과 \"$HERE/fe-ctl.sh\" tail 200 으로 원인을 본 뒤 고쳐서 $0 build"
  fi
  err "판 $id 가 정상으로 뜨지 않았습니다" "\"$HERE/be-ctl.sh\" tail 200 과 \"$HERE/fe-ctl.sh\" tail 200 으로 원인을 확인하세요"
}

do_rollback() {
  local cur prev
  cur=$(current)
  [ -n "$cur" ] || err "지금 판이 없습니다" "$0 deploy"
  prev=$(releases | awk -v c="$cur" '$0 == c { print last; exit } { last = $0 }')
  [ -n "$prev" ] || err "$cur 앞의 판이 없습니다 (최근 $KEEP 판만 남긴다)" "$0 list 로 남은 판을 확인하세요"
  switch_to "$prev"
  if restart_all && healthy; then
    say "되돌렸습니다 — $cur → $prev (DB 는 그대로)"
    return 0
  fi
  err "앞 판 $prev 도 정상으로 뜨지 않습니다" "\"$HERE/be-ctl.sh\" tail 200 으로 원인을 확인하세요. DB 가 깨졌다면 docs/12. 백업.md §2-5 로 배포 직전 백업을 풉니다"
}

do_list() {
  local cur
  cur=$(current)
  releases | while read -r r; do
    if [ "$r" = "$cur" ]; then echo "* $r"; else echo "  $r"; fi
  done
}

case "${1:-}" in
  build) do_build ;;
  deploy) do_deploy "${2:-}" ;;
  rollback) do_rollback ;;
  list) do_list ;;
  help | -h | --help) usage ;;
  "")
    usage
    exit 1
    ;;
  *)
    echo "[release] 오류: 알 수 없는 명령 — $1" >&2
    usage
    exit 1
    ;;
esac
