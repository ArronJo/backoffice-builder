#!/usr/bin/env bash
# DB-IP Lite(무료, CC BY 4.0) IP 위치 CSV 를 받는다 — 설명: scripts/00. README.md 9번, 규칙: docs/06. 사용자 관리.md §4-7 · §4-8
#   받는 곳: https://download.db-ip.com/free/dbip-<종류>-lite-<연-월>.csv.gz
#   받은 파일을 DB 에 넣는 것은 import-ip-geo.py 다 (--import 를 주면 이어서 부른다 — 새로 만들기 · UPDATE 는 그쪽이 묻는다)
# 인터넷이 되는 곳에서 돌린다. 망분리 운영망이면 받은 파일을 옮겨 import-ip-geo.py 만 돌린다.
# 사용: scripts/data/fetch-db-ip.sh [city|country] [YYYY-MM] [--out <폴더>] [--import]
#   종류 기본 city(나라 · 지역 · 도시), 연-월 기본 이번 달 — 이번 달 판이 아직 없으면 지난달 판을 받는다
# 종료코드: 0 성공 · 1 오류 · 2 사용법 틀림
set -u

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
BASE_URL="https://download.db-ip.com/free"

usage() {
  cat <<USAGE
사용법: $(basename "$0") [city|country] [YYYY-MM] [--out <폴더>] [--import]
  city      나라 · 지역 · 도시 (기본, 압축 약 86MB)
  country   나라만 (압축 약 5MB)
  YYYY-MM   받을 판. 비우면 이번 달 — 아직 안 나왔으면 지난달
  --out     받을 폴더 (기본: 저장소 vendor/)
  --import  받은 뒤 import-ip-geo.py 로 data/ip-geo.db 에 넣는다
USAGE
}

fail() {
  # 오류와 대안을 함께 낸다
  echo "[fetch-db-ip] 오류: $1" >&2
  echo "[fetch-db-ip] 대안: $2" >&2
  exit 1
}

kind=city
month=""
out="$ROOT/vendor"
do_import=0
while [ $# -gt 0 ]; do
  case "$1" in
    help | -h | --help) usage; exit 0 ;;
    city | country) kind="$1" ;;
    --out)
      [ $# -ge 2 ] || { echo "--out 뒤에 폴더가 없습니다" >&2; usage; exit 2; }
      out="$2"; shift ;;
    --import) do_import=1 ;;
    [0-9][0-9][0-9][0-9]-[0-9][0-9]) month="$1" ;;
    *) echo "알 수 없는 인자: $1" >&2; usage; exit 2 ;;
  esac
  shift
done

command -v curl >/dev/null || fail "curl 이 없습니다" "curl 을 설치하거나, 브라우저로 $BASE_URL/dbip-$kind-lite-<연-월>.csv.gz 를 받아 $out 에 두세요"
mkdir -p "$out" || fail "폴더를 만들 수 없습니다: $out" "쓰기 권한이 있는 폴더를 --out 으로 주세요"
# 출력에 다운로드 위치를 절대 경로로 보여 준다
out="$(cd "$out" && pwd)"

# 이번 달 판이 아직 없으면(매달 초에 나온다) 지난달 판으로 내려간다
if [ -z "$month" ]; then
  this=$(date +%Y-%m)
  prev=$(date -v-1m +%Y-%m 2>/dev/null || date -d "-1 month" +%Y-%m)
  candidates="$this $prev"
else
  candidates="$month"
fi

file=""
for m in $candidates; do
  name="dbip-$kind-lite-$m.csv.gz"
  code=$(curl -s -o /dev/null -w '%{http_code}' -I "$BASE_URL/$name")
  if [ "$code" = 200 ]; then
    file="$name"
    break
  fi
  echo "[fetch-db-ip] $name — 아직 없습니다 (HTTP $code)" >&2
done
[ -n "$file" ] || fail "받을 판을 찾지 못했습니다 ($candidates)" "https://db-ip.com/db/lite.php 에서 나온 판을 확인하고 '$(basename "$0") $kind <연-월>' 로 다시 실행하세요"

dest="$out/$file"
verb="받았습니다"
if [ -s "$dest" ] && gzip -t "$dest" 2>/dev/null; then
  echo "[fetch-db-ip] 이미 받아 둔 파일이 있습니다 — 다시 받지 않습니다: $dest"
  verb="있습니다"
else
  tmp="$dest.part"
  echo "[fetch-db-ip] 받는 중: $BASE_URL/$file"
  echo "[fetch-db-ip] 저장할 곳: $dest"
  if ! curl -f --retry 2 -o "$tmp" "$BASE_URL/$file"; then
    rm -f "$tmp"
    fail "내려받지 못했습니다: $BASE_URL/$file" "네트워크 · 프록시 설정을 확인하고 다시 실행하세요"
  fi
  # 압축이 온전한지, DB-IP 형식(나라 판 3칸 · 도시 판 8칸)인지 확인한 뒤에 이름을 바꾼다
  if ! gzip -t "$tmp" 2>/dev/null; then
    rm -f "$tmp"
    fail "받은 파일의 압축이 깨졌습니다: $file" "다시 실행하세요. 계속 깨지면 브라우저로 받아 $out 에 두세요"
  fi
  cols=$(gzip -dc "$tmp" | head -1 | awk -F, '{print NF}')
  want=8
  [ "$kind" = country ] && want=3
  if [ "$cols" != "$want" ]; then
    rm -f "$tmp"
    fail "형식이 다릅니다 — 첫 줄 칸 수 $cols (기대 $want)" "DB-IP 가 형식을 바꿨을 수 있습니다. https://db-ip.com/db/lite.php 를 확인하세요"
  fi
  mv "$tmp" "$dest"
fi

sha=$(shasum -a 256 "$dest" 2>/dev/null || sha256sum "$dest")
sha=${sha%% *}
size=$(wc -c <"$dest" | tr -d ' ')
echo "[fetch-db-ip] $verb: $dest ($size 바이트)"
echo "[fetch-db-ip] SHA-256: $sha"
echo "[fetch-db-ip] vendor/00. 목록.md 에 판 · SHA-256 을 적으세요 (docs/06. 사용자 관리.md §4-8)"

if [ "$do_import" = 1 ]; then
  echo "[fetch-db-ip] 다운로드 위치: $dest"
  exec python3 -I "$HERE/import-ip-geo.py" "$dest" --db "$ROOT/data/ip-geo.db"
fi
echo "[fetch-db-ip] DB 에 넣기: python3 -I scripts/data/import-ip-geo.py \"$dest\""
echo "[fetch-db-ip] 다운로드 위치: $dest"
