#!/usr/bin/env bash
# 알려진 취약점 검사 (docs/15. 품질 검사.md §3). CI 가 리뷰 전에 돌린다. 설명: scripts/00. README.md §7
#
# 사용법: check-vulns.sh <OSV DB 폴더> <KEV JSON> <bom.json> [bom.json ...]
#   OSV DB 폴더 — 그 아래 osv-scalibr/{Maven,npm}/all.zip 을 미리 반입해 둔다 (§3-10 — v2.7.0 의 폴더 이름)
#   예외 목록 — 환경변수 OSV_EXCEPTIONS 로 파일을 주면 "ID 만료일(YYYY-MM-DD) 사유" 한 줄씩. 만료일이 지나면 효력이 없다 (§3-2). KEV 는 예외가 안 된다 (§3-6)
#   DB 기한 — 환경변수 OSV_MAX_AGE_DAYS (기본 7일). DB 가 그보다 낡으면 실패한다 (§3-3)
# 종료코드: 0 통과 · 1 실패(취약점 · 낡은 DB · 도구 오류) · 2 사용법 틀림
set -euo pipefail

[ $# -ge 3 ] || { echo "사용법: $0 <OSV DB 폴더> <KEV JSON> <bom.json> [bom.json ...]" >&2; exit 2; }
db=$1; kev=$2; shift 2
max_age=${OSV_MAX_AGE_DAYS:-7}
command -v osv-scanner >/dev/null || { echo "오류: osv-scanner 가 없다 (v2.7.0, docs/15. 품질 검사.md §6-12)" >&2; exit 1; }
command -v jq >/dev/null || { echo "오류: jq 가 없다 (docs/15. 품질 검사.md §6-13-1)" >&2; exit 1; }

# 1. DB 기한 — OSV-Scanner 는 낡은 DB 를 막지 않으므로 따로 본다 (§3-11).
#    zip 의 파일 날짜는 비어 있어(1980) 쓰지 못한다 — 취약점 항목의 modified 중 가장 새 날짜로 본다
for eco in Maven npm; do
  zip="$db/osv-scalibr/$eco/all.zip"
  [ -f "$zip" ] || { echo "오류: $zip 이 없다 — 반입하지 않았다" >&2; exit 1; }
  newest=$(unzip -p "$zip" | jq -r '.modified // empty' | cut -c1-10 | tr -d '-' | sort | tail -1)
  limit=$(date -u -v-"${max_age}"d +%Y%m%d 2>/dev/null || date -u -d "-${max_age} days" +%Y%m%d)
  if [ "$newest" \< "$limit" ]; then
    echo "오류: $eco 취약점 DB 가 ${max_age}일보다 낡았다 — 가장 새 항목 $newest" >&2
    exit 1
  fi
  echo "취약점 DB $eco — 가장 새 항목 $newest (기한 ${max_age}일)"
done

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
args=()
for b in "$@"; do args+=(-L "$b"); done

# 2. 오프라인으로만 검사한다 — 다른 기능이 밖에 접속하지 않게 --offline (§3-10). 판정은 종료 코드 (§3-11)
set +e
OSV_SCANNER_LOCAL_DB_CACHE_DIRECTORY="$db" osv-scanner scan source --offline --format json "${args[@]}" >"$work/osv.json" 2>"$work/osv.err"
rc=$?
set -e
case $rc in
  0 | 1) ;;
  *) echo "오류: osv-scanner 가 끝나지 못했다 (종료코드 $rc)" >&2; cat "$work/osv.err" >&2; exit 1 ;;
esac

# 예외 목록 — 만료일 안의 ID 만
allowed="$work/allowed"
: >"$allowed"
if [ -n "${OSV_EXCEPTIONS:-}" ]; then
  today=$(date -u +%Y-%m-%d)
  awk -v t="$today" 'NF>=3 && $1 !~ /^#/ && $2 >= t {print $1}' "$OSV_EXCEPTIONS" >"$allowed"
fi

# 3. CVSS 7.0 이상 (§3-2) — 그룹마다 가장 높은 점수. 점수가 없는 것(악성 패키지 MAL- 등)은 높은지 알 수 없으므로 함께 막는다
#    예외는 그룹의 ID · 별칭과 글자 그대로 같을 때만 — 부분 일치로 보면 CVE-2026-123 예외가 CVE-2026-1234 까지 넘긴다
high='def score: (.max_severity // "") | if . == "" then null else tonumber end;
  ($allowed | split("\n") | map(select(. != ""))) as $ok
  | .results[]?.packages[]? | .package as $p | .groups[]?
  | select(score == null or score >= 7.0)
  | ((.ids // []) + (.aliases // []) | unique) as $ids
  | select($all or ($ids | any(. as $id | $ok | index($id)) | not))
  | "\(.ids[0]) \(score // "점수 없음") \($p.ecosystem)/\($p.name)@\($p.version) \($ids | join(","))"'
jq -r --arg allowed "$(cat "$allowed")" --argjson all true "$high" "$work/osv.json" >"$work/high"
jq -r --arg allowed "$(cat "$allowed")" --argjson all false "$high" "$work/osv.json" >"$work/high.left"

# 4. KEV — 점수와 상관없이 실패, 예외 없음 (§3-6 · §3-12)
jq -r '[.results[]?.packages[]?.vulnerabilities[]? | (.aliases // [])[], .id] | map(select(startswith("CVE-"))) | unique | .[]' "$work/osv.json" | sort -u >"$work/cves"
jq -r '.vulnerabilities[].cveID' "$kev" | sort -u >"$work/kev"
comm -12 "$work/cves" "$work/kev" >"$work/in-kev"

total=$(jq '[.results[]?.packages[]?.vulnerabilities[]?] | length' "$work/osv.json")
echo "검사한 SBOM $#개 — 알려진 취약점 ${total}건, CVSS 7.0 이상 · 점수 없음 $(wc -l <"$work/high" | tr -d ' ')건(예외 뺀 뒤 $(wc -l <"$work/high.left" | tr -d ' ')건), KEV $(wc -l <"$work/in-kev" | tr -d ' ')건"
fail=0
if [ -s "$work/high.left" ]; then echo "실패: CVSS 7.0 이상 또는 점수 없음" >&2; cat "$work/high.left" >&2; fail=1; fi
if [ -s "$work/in-kev" ]; then echo "실패: 실제 공격에 쓰이는 취약점(KEV)" >&2; cat "$work/in-kev" >&2; fail=1; fi
[ $fail -eq 0 ] && echo "취약점 검사 통과"
exit $fail
