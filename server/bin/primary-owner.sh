#!/usr/bin/env bash
# primary-owner 비상 도구 — 잠긴 primary-owner 를 푼다. 서버 파일에 닿는 사람만 쓴다. 설명: ../00. README.md §3
#   reset  : 잠금을 풀고 비밀번호를 다시 정하게 한다 — 서버를 다시 띄워 재설정 임시번호를 화면에 보여 준다
#   unlock : 잠금만 푼다 — 비밀번호는 그대로다
# 근거: docs/05. 계정 그룹.md §3-2 · §3-2-1 · §3-2-2. 키를 읽지 않는다. 이 도구로 한 일은 감사 로그에 남지 않는다 (docs/09. 감사 로그/01. 요구사항.md §3-2)
# 종료코드: 0 성공 · 1 오류 · 2 사용법 틀림
set -u

HERE="$(cd "$(dirname "$0")" && pwd)"
SAMPLE="$(cd "$HERE/.." && pwd)"
BUILDER="$SAMPLE/../core"
# 아래 셋은 시험할 때만 바꾼다 — 다른 DB · 다른 서버로 돌려 볼 수 있게
DB="${PRIMARY_OWNER_DB:-}"
BE_CTL="${PRIMARY_OWNER_BE_CTL:-$HERE/be-ctl.sh}"
LOG="${PRIMARY_OWNER_BE_LOG:-$SAMPLE/logs/be-ctl.out}"

usage() {
  cat <<USAGE
사용법: $(basename "$0") <reset|unlock>
  reset   잠금을 풀고 비밀번호를 다시 정하게 한다 — 서버가 떠 있으면 다시 띄우고 재설정 임시번호를 보여 준다
  unlock  잠금만 푼다 — 비밀번호는 그대로다
USAGE
}

case "${1:-}" in
  "") usage; exit 2 ;;
  help | -h | --help) usage; exit 0 ;;
  reset) task=resetPrimaryOwner ;;
  unlock) task=unlockPrimaryOwner ;;
  *) echo "알 수 없는 명령: $1" >&2; usage; exit 2 ;;
esac

# DB 만 연다 — 서버가 떠 있어도 된다 (SQLite 가 쓰기 순서를 맞춘다)
if ! (cd "$BUILDER" && ./gradlew --no-daemon -q ":server:$task" ${DB:+"-Pdb=$DB"}); then
  echo "오류: $task 실패" >&2
  exit 1
fi

if [ "$1" = unlock ]; then
  echo "로그인 화면에서 원래 비밀번호로 로그인하면 됩니다."
  exit 0
fi

# reset — 임시번호는 서버가 기동할 때 낸다
if ! "$BE_CTL" status >/dev/null; then
  echo "서버가 떠 있지 않습니다. 'bin/be-ctl.sh start' 로 띄우면 로그에 재설정 임시번호가 나옵니다."
  exit 0
fi
from=$(wc -c <"$LOG" | tr -d ' ')
"$BE_CTL" restart --no-tail || exit 1
code_line=$(tail -c +"$((from + 1))" "$LOG" | grep "임시번호:" | tail -1)
if [ -z "$code_line" ]; then
  echo "오류: 이번 기동 로그에서 임시번호를 찾지 못했습니다 — $LOG 를 확인하세요" >&2
  exit 1
fi
echo "${code_line#*INFO*: }"
echo "로그인 화면을 열면 재설정 팝업이 뜹니다. 위 임시번호와 새 비밀번호를 넣으세요."
