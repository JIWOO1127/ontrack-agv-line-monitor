// 정지 위험 여유시간 이력·원인별 집계 조회 (T3-100 API, docs/api/line-margins.md)
// 시각 파라미터는 +09:00 오프셋 ISO. query 로 넘기면 URLSearchParams 가 '+' 를 %2B 로 바꾼다.
// 400 VALIDATION_ERROR 등 오류는 request() 가 ApiError(message = 서버 이유)로 던진다 → 화면이 문구로 보인다
import { apiMode } from './mode'
import { itemsOf, request } from './http'
import { kstIso } from './kstTime'
import { fakeLineMargins, fakeLineStopCauses } from './fake/lineMargins'

const num = (v) => (typeof v === 'number' && Number.isFinite(v) ? v : null)
const str = (v) => (typeof v === 'string' ? v : null)
const range = (fromMs, toMs) => ({ from: kstIso(fromMs), to: kstIso(toMs) })

// 이력 한 행 → 화면 모양 (그래프에 쓰는 것만)
function mapMarginRow(r) {
  return {
    at: Date.parse(r.at),
    marginS: num(r.margin_s),
    marginState: str(r.margin_state),
    level: str(r.level),
    primaryCause: str(r.primary_cause),
  }
}

// 집계 한 행
function mapCauseRow(r) {
  return {
    primaryCause: str(r.primary_cause) ?? 'UNKNOWN',
    count: num(r.count) ?? 0,
    totalDurationS: num(r.total_duration_s),
    minMarginS: num(r.min_margin_s),
    minMarginState: str(r.min_margin_state),
  }
}
const list = (v) => (Array.isArray(v) ? v.filter((r) => r && typeof r === 'object') : [])

/** 여유시간 이력 [from, to) (상한 24시간), at 오름차순 → [{at(ms), marginS, marginState, level, primaryCause}] */
export async function fetchLineMargins(fromMs, toMs) {
  const body =
    apiMode() === 'server'
      ? await request('GET', '/api/line-margins', { query: range(fromMs, toMs) })
      : fakeLineMargins(fromMs, toMs)
  return list(itemsOf(body)).map(mapMarginRow)
}

/** 원인별 집계 [from, to) (상한 31일) → {stopRisk, warningOnly}. 서버 정렬(건수 내림차순, 이름순)을 그대로 둔다 */
export async function fetchLineStopCauses(fromMs, toMs) {
  const body =
    apiMode() === 'server'
      ? await request('GET', '/api/line-stop-causes', { query: range(fromMs, toMs) })
      : fakeLineStopCauses(fromMs, toMs)
  return {
    stopRisk: list(body?.stop_risk).map(mapCauseRow),
    warningOnly: list(body?.warning_only).map(mapCauseRow),
  }
}
