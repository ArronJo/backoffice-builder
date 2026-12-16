#!/usr/bin/env bash
# 이 PC 에서 예시 화면을 앱(PWA)으로 설치한다 — localhost 의 HTTP 로만. 설명: ../00. README.md §5
#   check : 화면 서버가 떠 있고 매니페스트 · 아이콘이 나오는지 본다
#   open  : check 뒤 브라우저로 로그인 화면을 연다 — 주소창의 설치 아이콘을 클릭하면 앱으로 설치된다
# 다른 PC 에서 IP 로 들어오면(http://10.x.x.x) 브라우저가 설치를 막는다 — localhost 만 HTTP 를 안전한 출처로 본다.
# 오프라인 · 푸시 알림은 없다 (docs/16. 화면.md §1-27). 서버(fe-ctl.sh)는 띄우지 않는다 — 먼저 띄워 둔다.
# 종료코드: 0 성공 · 1 오류 · 2 사용법 틀림
set -u

HERE="$(cd "$(dirname "$0")" && pwd)"
source "$HERE/lib/ports.sh"
# 시험할 때만 바꾼다
URL="${PWA_URL:-http://localhost:$FE_PORT}"

usage() {
  cat <<USAGE
사용법: $(basename "$0") <check|open>
  check  화면 서버 · 매니페스트(/manifest.webmanifest) · 아이콘이 나오는지 본다
  open   check 뒤 브라우저로 $URL/login 을 연다 — 주소창 오른쪽의 설치 아이콘을 클릭하면 앱으로 설치된다
지우기: Chrome 에서 chrome://apps → backoffice 를 오른쪽 클릭 → Chrome 에서 삭제
USAGE
}

case "${1:-}" in
  "") usage; exit 2 ;;
  help | -h | --help) usage; exit 0 ;;
  check | open) ;;
  *) echo "알 수 없는 명령: $1" >&2; usage; exit 2 ;;
esac

case "$URL" in
  http://localhost:* | http://127.0.0.1:* | http://\[::1\]:* | https://*) ;;
  *) echo "오류: $URL — HTTP 는 localhost 에서만 설치된다. 다른 주소는 HTTPS 여야 한다" >&2; exit 1 ;;
esac

fail() { echo "오류: $1" >&2; exit 1; }

if ! "$HERE/fe-ctl.sh" status >/dev/null 2>&1; then
  fail "화면 서버가 떠 있지 않다 — 먼저 bin/be-ctl.sh start --no-tail · bin/fe-ctl.sh start --no-tail"
fi

manifest="$(curl -s -f "$URL/manifest.webmanifest")" || fail "$URL/manifest.webmanifest 를 받지 못했다 — 운영 판을 만들어 띄웠는지 본다 — bin/release.sh build && bin/release.sh deploy (docs/25. 배포.md)"
for key in '"name"' '"start_url"' '"display":"standalone"' '"icons"'; do
  case "$manifest" in *"$key"*) ;; *) fail "매니페스트에 $key 가 없다" ;; esac
done
icon="$(printf '%s' "$manifest" | sed -n 's/.*"icons":\[{"src":"\([^"]*\)".*/\1/p')"
[ -n "$icon" ] || fail "매니페스트에서 아이콘 주소를 읽지 못했다"
code="$(curl -s -o /dev/null -w '%{http_code}' "$URL$icon")"
[ "$code" = 200 ] || fail "아이콘 $URL$icon 이 $code 이다"

echo "매니페스트 확인 — $URL/manifest.webmanifest · 아이콘 $icon"
[ "$1" = check ] && exit 0

if [ -d "/Applications/Google Chrome.app" ]; then
  open -a "Google Chrome" "$URL/login"
else
  open "$URL/login"
fi
echo "브라우저를 열었다 — 주소창 오른쪽의 설치 아이콘(모니터에 화살표)을 클릭하면 앱으로 설치된다"
