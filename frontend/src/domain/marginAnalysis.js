// 여유시간 분석 페이지(/margins, T3-107)의 순수 계산. 입력은 fetchLineMargins 결과
// [{at(ms), marginS, marginState, primaryCause}] (docs/api/line-margins.md). DOM 없이 시험한다.
// 기준은 "5초 샘플" 하나: 그래프 동그라미·원인 비율·표·요약이 모두 findStopRiskIntervals 결과를 쓴다.
// (경보 수 /api/line-stop-causes 와 다를 수 있다. 화면 ※ 정의에 적는다)

export const BUCKET_MS = 5000 // 서버 저장 칸(5초)
export const MAX_RANGE_MS = 24 * 3600_000 // GET /api/line-margins 기간 상한

const KST_MS = 9 * 3600_000

// 시각이 숫자인 행만, 시각순으로 (입력 배열은 바꾸지 않는다)
function sortedRows(items) {
  return (Array.isArray(items) ? items : [])
    .filter((r) => r && Number.isFinite(r.at))
    .sort((a, b) => a.at - b.at)
}

const isNumber = (r) => r.marginState === 'NUMBER' && Number.isFinite(r.marginS)
// 정지 위험 샘플 = 여유 < 0 또는 비움 불가 (0초는 아님, 11/21 결정)
const isRisk = (r) => (isNumber(r) && r.marginS < 0) || r.marginState === 'CANNOT_CLEAR'

// 모은 샘플들 → 구간 한 개
function toInterval(rows, no) {
  const first = rows[0]
  const last = rows.at(-1)
  // 비움 불가가 하나라도 있으면 그것이 가장 낮다: 첫 비움 불가 샘플의 원인
  const cannot = rows.find((r) => r.marginState === 'CANNOT_CLEAR')
  // 아니면 가장 낮은 숫자 여유(같으면 먼저 온 것)
  const lowest = cannot ?? rows.reduce((m, r) => (r.marginS < m.marginS ? r : m))
  return {
    no,
    startAt: first.at,
    endAt: last.at + BUCKET_MS,
    durationS: (last.at + BUCKET_MS - first.at) / 1000,
    minMarginS: cannot ? null : lowest.marginS,
    cannotClear: Boolean(cannot),
    lowestAt: lowest.at,
    primaryCause: lowest.primaryCause ?? 'UNKNOWN', // T_clear 0 등으로 원인이 없으면 판단 불가로 센다
  }
}

/**
 * 정지 위험 구간: 연속한 5초 샘플 중 여유 < 0 또는 비움 불가인 구간.
 * 사이에 빈칸(다음 샘플이 5초 뒤가 아님)이나 다른 상태 샘플이 끼면 끊는다. 번호는 오래된 것이 1.
 */
export function findStopRiskIntervals(items) {
  const out = []
  let run = []
  let prevAt = null
  for (const r of sortedRows(items)) {
    const next = prevAt != null && r.at - prevAt <= BUCKET_MS
    prevAt = r.at
    if (run.length && (!next || !isRisk(r))) {
      out.push(toInterval(run, out.length + 1))
      run = []
    }
    if (isRisk(r)) run.push(r)
  }
  if (run.length) out.push(toInterval(run, out.length + 1))
  return out
}

/** 결정 원인별 횟수·비율. 많은 순, 같으면 원인 코드 이름순(서버 집계 정렬과 같음). 0회 원인은 없다 */
export function causeShares(intervals) {
  const list = Array.isArray(intervals) ? intervals : []
  const counts = new Map()
  for (const iv of list) counts.set(iv.primaryCause, (counts.get(iv.primaryCause) ?? 0) + 1)
  return [...counts]
    .map(([cause, count]) => ({ cause, count, ratio: count / list.length }))
    .sort((a, b) => b.count - a.count || (a.cause < b.cause ? -1 : a.cause > b.cause ? 1 : 0))
}

/**
 * 맨 위 요약 카드 값.
 * - lowest: 기간 전체에서 가장 낮은 숫자 여유(같으면 먼저 온 것)와 그 시각이 든 구간 번호.
 *   숫자 여유가 없고 비움 불가만 있으면 첫 비움 불가. 기록이 없으면 null
 */
export function summarizeMargins(items, intervals, { fromMs, toMs }) {
  const ivs = Array.isArray(intervals) ? intervals : []
  const rows = sortedRows(items)
  const totalS = ivs.reduce((s, iv) => s + iv.durationS, 0)
  const spanS = (toMs - fromMs) / 1000

  let low = null
  for (const r of rows) if (isNumber(r) && (!low || r.marginS < low.marginS)) low = r
  const cannot = low ? null : rows.find((r) => r.marginState === 'CANNOT_CLEAR')
  const pick = low ?? cannot
  const lowest = pick
    ? {
        marginS: low ? low.marginS : null,
        cannotClear: !low,
        at: pick.at,
        intervalNo: ivs.find((iv) => pick.at >= iv.startAt && pick.at < iv.endAt)?.no ?? null,
      }
    : null

  return {
    count: ivs.length,
    noStopRisk: ivs.length === 0,
    topCause: causeShares(ivs)[0] ?? null,
    lowest,
    totalS,
    totalRatio: spanS > 0 ? totalS / spanS : 0,
  }
}

/** 요청 전 기간 검사. 이유: EMPTY(비었거나 잘못된 값) · ORDER(시작 ≥ 끝) · TOO_LONG(24시간 초과) */
export function checkRange(fromMs, toMs) {
  if (!Number.isFinite(fromMs) || !Number.isFinite(toMs)) return { ok: false, reason: 'EMPTY' }
  if (fromMs >= toMs) return { ok: false, reason: 'ORDER' }
  if (toMs - fromMs > MAX_RANGE_MS) return { ok: false, reason: 'TOO_LONG' }
  return { ok: true }
}

/** 기록 없는 시간 [start, end): 샘플 사이가 5초보다 벌어진 곳, 기간 앞뒤에 칸 하나(5초) 이상 빈 곳 */
export function findGaps(items, { fromMs, toMs }) {
  const rows = sortedRows(items).filter((r) => r.at >= fromMs && r.at < toMs)
  if (!rows.length) return [{ start: fromMs, end: toMs }]
  const gaps = []
  if (rows[0].at - fromMs >= BUCKET_MS) gaps.push({ start: fromMs, end: rows[0].at })
  for (let i = 1; i < rows.length; i++) {
    const end = rows[i - 1].at + BUCKET_MS
    if (rows[i].at > end) gaps.push({ start: end, end: rows[i].at })
  }
  const tail = rows.at(-1).at + BUCKET_MS
  if (toMs - tail >= BUCKET_MS) gaps.push({ start: tail, end: toMs })
  return gaps
}

/** 가로축 눈금(KST 정각 기준): 2시간 이하 10분, 8시간 이하 1시간, 그 위 3시간 */
export function timeTicks(fromMs, toMs) {
  const span = toMs - fromMs
  const step = span <= 2 * 3600_000 ? 600_000 : span <= 8 * 3600_000 ? 3600_000 : 3 * 3600_000
  const ticks = []
  for (let t = Math.ceil((fromMs + KST_MS) / step) * step - KST_MS; t <= toMs; t += step) {
    ticks.push(t)
  }
  return ticks
}
