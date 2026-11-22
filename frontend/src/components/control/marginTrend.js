// 정지 위험 결정 원인·여유시간 추이·원인별 집계의 순수 계산 (T3-101, docs/api/line-margins.md · alerts.md "결정 원인")
// 화면(LineStopRiskCard·LineMarginTrend·LineStopCauseBars)은 여기 결과만 그린다. 시각은 ms 숫자.

// 결정 원인 이름: 기준정보 운영 기준 "정지 권고 원인 후보" 문구와 같게. AGV 쪽 세 가지는 서로 다르게 보인다
// (관제 요원이 멈춤·끊김·부족을 구분해야 함). 화면 글자는 uiText 로 번역한다
export const PRIMARY_CAUSE_LABEL = {
  CELL_FULL: '목적 셀 만차',
  CELL_FAULT: '셀 고장',
  KIT_SHORTAGE: '셀 키트 결품',
  AGV_SHORTAGE: '차체 AGV 부족',
  AGV_STALLED: 'AGV 진행 없음',
  AGV_COMM_LOST: 'AGV 통신 끊김',
  UNKNOWN: '판단 불가',
}

// 결정 원인 → 그 원인을 말하는 원인 줄 code (alerts.md 표). AGV 쪽은 모두 BODY_AGV_SHORTAGE 한 줄
const CAUSE_LINE_CODE = {
  CELL_FULL: 'CELL_FULL',
  CELL_FAULT: 'CELL_FAULT',
  KIT_SHORTAGE: 'KIT_SHORTAGE',
  AGV_SHORTAGE: 'BODY_AGV_SHORTAGE',
  AGV_STALLED: 'BODY_AGV_SHORTAGE',
  AGV_COMM_LOST: 'BODY_AGV_SHORTAGE',
  UNKNOWN: 'BODY_AGV_SHORTAGE',
}

export function primaryCauseLabel(code) {
  return Object.hasOwn(PRIMARY_CAUSE_LABEL, code ?? '') ? PRIMARY_CAUSE_LABEL[code] : null
}

/**
 * 원인 줄 중 결정 원인 줄을 골라 맨 위로 뺀다.
 * @param primaryCause calc.primaryCause
 * @param entries [{c: 글자, i: 원래 순서}] (카드가 진행 없음 줄을 뺀 목록)
 * @param codes   원래 순서의 code 배열 (mapAlert causeNoteCodes)
 * @returns {label, primary, rest} — 결정 원인이 없거나 모르는 값이면 label·primary null, rest = entries 그대로
 */
export function splitPrimaryCause(primaryCause, entries, codes) {
  const label = primaryCauseLabel(primaryCause)
  if (!label) return { label: null, primary: null, rest: entries }
  const want = CAUSE_LINE_CODE[primaryCause]
  // 같은 code 가 여러 줄이면(결품 셀마다 한 줄) 첫 줄: 서버가 여유를 더 깎은 원인부터 보낸다
  const primary = entries.find((e) => codes?.[e.i] === want) ?? null
  return { label, primary, rest: primary ? entries.filter((e) => e !== primary) : entries }
}

// ---- 여유시간 추이 ----
// y 축은 고정: −1택트 ~ +2택트(124초 기준). 넘는 값은 위아래 끝에 붙인다(선이 화면 밖으로 나가지 않게).
// 48px 높이에서 0초·124초 기준선 사이가 16px 은 되어야 글자가 겹치지 않는다
export const Y_MIN = -124
export const Y_MAX = 248
export const BUCKET_MS = 5000 // 서버 저장 칸(5초)
const BAND_STATES = ['CANNOT_CLEAR', 'NO_RISK', 'UNKNOWN']

// 시각(ms) → x, 여유(초) → y. 선 밖에 덧그리는 것(여유시간 분석 페이지의 동그라미, T3-107)도 같은 식을 쓴다
export function trendScale({ fromMs, toMs, width, height }) {
  const span = toMs - fromMs
  return {
    x: (t) => ((t - fromMs) / span) * width,
    y: (v) => ((Y_MAX - Math.min(Y_MAX, Math.max(Y_MIN, v))) / (Y_MAX - Y_MIN)) * height,
  }
}

/**
 * @param items  [{at(ms), marginS, marginState}] (fetchLineMargins 결과)
 * @param fromMs,toMs  그릴 기간 [from, to)
 * @returns {segments: [[{x,y}]], bands: [{state, x, w}], refs: {warning, critical}}
 *  - segments: NUMBER 행을 이은 선. 다음 행이 5초 칸 바로 뒤가 아니면(빈칸) 또는 숫자가 아닌 행이 끼면 끊는다
 *  - bands: 숫자가 아닌 상태(비움 불가·만차 위험 없음·판단 불가)를 점 대신 칸 구간으로. 같은 상태가 붙어 있으면 합친다
 */
export function buildTrend(items, { fromMs, toMs, width, height }) {
  const { x, y } = trendScale({ fromMs, toMs, width, height })
  const rows = (Array.isArray(items) ? items : [])
    .filter((r) => r && Number.isFinite(r.at) && r.at >= fromMs && r.at < toMs)
    .sort((a, b) => a.at - b.at)

  const segments = []
  const bands = []
  let seg = null
  let prevAt = null
  for (const r of rows) {
    const next = prevAt != null && r.at - prevAt <= BUCKET_MS // 빈칸 없이 바로 다음 칸
    prevAt = r.at
    if (r.marginState === 'NUMBER' && Number.isFinite(r.marginS)) {
      if (!seg || !next) segments.push((seg = []))
      seg.push({ x: x(r.at), y: y(r.marginS) })
      continue
    }
    seg = null
    if (!BAND_STATES.includes(r.marginState)) continue
    const end = Math.min(r.at + BUCKET_MS, toMs)
    const last = bands.at(-1)
    if (last && next && last.state === r.marginState && last.end === r.at) last.end = end
    else bands.push({ state: r.marginState, start: r.at, end })
  }
  return {
    segments,
    bands: bands.map((b) => ({ state: b.state, x: x(b.start), w: x(b.end) - x(b.start) })),
    refs: { warning: y(124), critical: y(0) },
  }
}

// 막대 길이 비율(0~1): 두 목록 전체에서 가장 많은 건수 = 1
export function barRatios(groups) {
  const max = Math.max(0, ...groups.flat().map((r) => r.count || 0))
  return (r) => (max > 0 ? (r.count || 0) / max : 0)
}
