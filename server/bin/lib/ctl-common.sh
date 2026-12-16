#!/usr/bin/env bash
# 서버 ctl 공통 로직 — 각 *-ctl.sh 가 아래 변수를 정하고 source 한다. 설명: ../00. README.md
#   NAME      서버 이름 (화면 표시용)
#   PORT      리슨 포트 — 프로세스는 pid 파일이 아니라 이 포트로 찾는다
#   LOG       로그 파일
#   WORKDIR   실행 폴더
#   START_CMD 실행 명령 (배열)
#   WAIT_SEC  기동 확인을 기다리는 최대 초 (기본 120)
#   PRE_DIR · PRE_START (선택) 기동 전에 그 폴더에서 돌릴 검사 명령. 실패하면 기동하지 않는다
#   ACCESS    (선택) 기동 뒤 화면과 로그에 남길 접속 안내 줄 (배열)
set -u

usage() {
  cat <<USAGE
사용법: $(basename "$0") <명령>
  start [--no-tail]    기동 → 포트가 열렸는지 확인 → 로그 따라보기
  stop                 종료 (20초 안에 안 끝나면 강제 종료)
  restart [--no-tail]  stop 후 start
  status               실행 중이면 종료코드 0, 중지면 3
  tail [줄수]          로그 따라보기
USAGE
}

port_pid() { lsof -nP -iTCP:"$PORT" -sTCP:LISTEN -t 2>/dev/null | head -1; }

do_status() {
  local pid; pid=$(port_pid)
  if [ -n "$pid" ]; then
    echo "$NAME 실행 중 — 포트 $PORT, pid $pid"
    [ -n "${ACCESS+x}" ] && printf '  %s\n' "${ACCESS[@]}"
    return 0
  fi
  echo "$NAME 중지"; return 3
}

do_tail() {
  trap 'echo; echo "tail 종료. 서버는 계속 실행 중"; exit 0' INT
  tail -n "${1:-50}" -F "$LOG"
}

do_start() {
  local no_tail="${1:-}"
  if [ -n "$(port_pid)" ]; then echo "$NAME 이미 실행 중 — 포트 $PORT"; return 0; fi
  if [ -n "${PRE_START+x}" ]; then
    local pre_out
    if ! pre_out=$(cd "$PRE_DIR" && "${PRE_START[@]}" 2>&1); then
      echo "$NAME 기동 중단 — 기동 전 검사 실패:" >&2
      echo "$pre_out" | grep -E 'SVG 검사|\.svgz?:' | head -30 >&2
      return 1
    fi
  fi
  mkdir -p "$(dirname "$LOG")"
  local from=0; [ -f "$LOG" ] && from=$(wc -c <"$LOG" | tr -d ' ')
  # 별도 프로세스 그룹에서 띄운다 — tail 을 Ctrl+C 로 끊어도 서버에 SIGINT 가 가지 않는다
  # 로그는 본인만 읽게 만든다 — 기동 로그에 primary-owner 등록 · 재설정 임시번호가 찍힌다 (docs/05. 계정 그룹.md §2-3).
  # umask 는 서버 프로세스가 새로 만드는 로그 파일에도 이어진다. 이미 있는 파일은 chmod 로 맞춘다
  # 로그 폴더도 본인만 — 서버 로그(server.log)처럼 이미 있는 파일까지 다른 계정이 읽지 못한다
  chmod 700 "$(dirname "$LOG")"
  touch "$LOG" && chmod 600 "$LOG"
  # exec 를 빼지 않는다 — `&` 는 umask · cd · nohup 목록 전체에 걸려 그 목록을 돌릴 셸이 하나 더 뜬다.
  # exec 가 없으면 그 셸이 서버가 끝날 때까지 남아 호출한 쪽의 출력을 쥐고 있어, `start | tail` 이 돌아오지 않는다 (2026-11-30)
  set -m
  (umask 077 && cd "$WORKDIR" && exec nohup "${START_CMD[@]}" >>"$LOG" 2>&1 </dev/null &)
  set +m
  local waited=0 limit="${WAIT_SEC:-120}"
  while [ -z "$(port_pid)" ]; do
    if [ "$waited" -ge "$limit" ]; then
      echo "$NAME 기동 실패 — ${limit}초 안에 포트 $PORT 가 열리지 않았다. 이번 기동분 로그:" >&2
      tail -c +"$((from + 1))" "$LOG" | tail -n 40 >&2
      return 1
    fi
    sleep 1; waited=$((waited + 1))
  done
  echo "$NAME 기동 — 포트 $PORT (${waited}초)"
  show_access
  [ "$no_tail" = "--no-tail" ] || do_tail 50
}

# 접속 안내 — 화면에 찍고 로그에도 남긴다(로그를 따라보면 바로 보이게)
show_access() {
  [ -n "${ACCESS+x}" ] || return 0
  local line
  for line in "${ACCESS[@]}"; do
    echo "  $line"
    echo "[$NAME 접속 안내] $line" >>"$LOG"
  done
}

do_stop() {
  local pid; pid=$(port_pid)
  if [ -z "$pid" ]; then echo "$NAME 이미 중지"; return 0; fi
  kill "$pid"
  local i=0
  while [ -n "$(port_pid)" ] && [ "$i" -lt 20 ]; do sleep 1; i=$((i + 1)); done
  if [ -n "$(port_pid)" ]; then kill -9 "$(port_pid)"; echo "$NAME 강제 종료"; else echo "$NAME 종료"; fi
}

ctl_main() {
  case "${1:-}" in
    "") usage; exit 1 ;;
    help|-h|--help) usage; exit 0 ;;
    start) do_start "${2:-}"; exit $? ;;
    stop) do_stop; exit $? ;;
    restart) do_stop && do_start "${2:-}"; exit $? ;;
    status) do_status; exit $? ;;
    tail) do_tail "${2:-50}" ;;
    *) echo "알 수 없는 명령: $1" >&2; usage; exit 1 ;;
  esac
}
