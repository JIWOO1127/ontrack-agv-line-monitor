#!/usr/bin/env bash
# T3-11 투입 계획 통합 시험 — HTTP 단계 (docs/plan/T3-11-plan-it.md §3)
# 업로드 → 재업로드 → 실패 CSV → 목록 → 발행 → 재발행 순서로 호출하고, 상태 코드와 본문을 OUT 폴더에 저장한다.
#
# 사용 (저장소 루트, Git Bash):
#   export T3_IT_OPERATOR_NO=...        # OPERATOR 사번 (기록에 남기지 않는다)
#   export T3_IT_OPERATOR_PASSWORD=...  # 비밀번호 (기록에 남기지 않는다)
#   BASE_URL=http://localhost:8080 bash tools/plan-it/plan-it-http.sh
#
# 쿠키·CSRF 토큰은 임시 폴더에만 두고 끝나면 지운다. 결과 파일에는 토큰·비밀번호가 없다.
set -euo pipefail

BASE_URL="${BASE_URL:-http://localhost:8080}"
OK_CSV="${OK_CSV:-docs/design/fixtures/plan/plan-it-ok.csv}"
BAD_CSV="${BAD_CSV:-docs/design/fixtures/plan/plan-it-invalid.csv}"
PLAN_ID="${PLAN_ID:-PLAN-IT-261116-1730}"
OUT="${OUT:-build/plan-it-http/$(date +%Y%m%d-%H%M%S)}"
: "${T3_IT_OPERATOR_NO:?OPERATOR 사번을 T3_IT_OPERATOR_NO에 넣는다}"
: "${T3_IT_OPERATOR_PASSWORD:?비밀번호를 T3_IT_OPERATOR_PASSWORD에 넣는다}"

mkdir -p "$OUT"
JAR_DIR="$(mktemp -d)"
JAR="$JAR_DIR/cookies.txt"
trap 'rm -rf "$JAR_DIR"' EXIT

token() { awk '$6 == "XSRF-TOKEN" { t = $7 } END { print t }' "$JAR"; }

# call 이름 메서드 경로 [curl 추가 인자...]  → OUT/이름.json, 상태 코드는 OUT/status.txt에 한 줄
call() {
  local name="$1" method="$2" path="$3"
  shift 3
  local code
  code=$(curl -sS -o "$OUT/$name.json" -w '%{http_code}' -b "$JAR" -c "$JAR" -X "$method" \
    -H "X-XSRF-TOKEN: $(token)" "$@" "$BASE_URL$path")
  printf '%-22s %s %s %s\n' "$name" "$method" "$path" "$code" | tee -a "$OUT/status.txt"
}

curl -sS -o /dev/null -b "$JAR" -c "$JAR" "$BASE_URL/api/auth/csrf"
login_body=$(printf '{"employee_no":"%s","password":"%s"}' "$T3_IT_OPERATOR_NO" "$T3_IT_OPERATOR_PASSWORD")
code=$(curl -sS -o /dev/null -w '%{http_code}' -b "$JAR" -c "$JAR" -X POST -H 'Content-Type: application/json' \
  -H "X-XSRF-TOKEN: $(token)" --data "$login_body" "$BASE_URL/api/auth/login")
echo "login                  POST /api/auth/login $code" | tee -a "$OUT/status.txt"
[ "$code" = 200 ] || { echo "로그인 실패"; exit 1; }

call 1-upload           POST "/api/plans" -F "file=@$OK_CSV;type=text/csv"
call 2-upload-again     POST "/api/plans" -F "file=@$OK_CSV;type=text/csv"
call 3-upload-invalid   POST "/api/plans" -F "file=@$BAD_CSV;type=text/csv"
call 4-list             GET  "/api/plans"
call 5-release          POST "/api/plans/$PLAN_ID/releases"
call 6-release-again    POST "/api/plans/$PLAN_ID/releases"
call 7-list-after       GET  "/api/plans"
call 8-release-missing  POST "/api/plans/PLAN-IT-NO-SUCH/releases"
call 9-logout           POST "/api/auth/logout"

echo "결과: $OUT"
