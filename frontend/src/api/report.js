// 운영 보고서 원천 조회 (T3-72). 기존 조회 API를 그대로 부른다 → 로그인·권한·오류 처리도 같다.
// 하나가 실패해도 나머지로 보고서를 만들 수 있게 결과를 따로 담는다(부분 응답).
// 서버 기간 집계 API가 생기면(docs/api/report-frontend.md) 여기서 바꾼다.
import { fetchEquipments, fetchVehicles } from './plant'
import { fetchAlertHistory } from './history'
import { apiMode } from './mode'
import { ApiError, request } from './http'

// 관제 근무 정리에 쓰는 원천 (domain/report.js SOURCE_LABEL과 같은 키)
export const REPORT_SOURCES = {
  alerts: fetchAlertHistory,
  equipments: fetchEquipments,
  vehicles: fetchVehicles,
}

/**
 * @param {{now?: () => number, sources?: Record<string, () => Promise<object[]>>}} [opts] 테스트용
 * @returns {Promise<{fetchedAt: number, sources: Record<string, {ok: boolean, items?: object[], error?: string}>}>}
 */
export async function fetchReportSources(opts = {}) {
  const fns = opts.sources ?? REPORT_SOURCES
  const keys = Object.keys(fns)
  const settled = await Promise.allSettled(keys.map((k) => fns[k]()))
  const sources = {}
  keys.forEach((k, i) => {
    const r = settled[i]
    sources[k] =
      r.status === 'fulfilled'
        ? { ok: true, items: Array.isArray(r.value) ? r.value : [] }
        : { ok: false, error: r.reason?.message || String(r.reason) }
  })
  // 조회가 끝난 시각 = 보고서 생성 시각 (기간 '최근 N시간'의 끝)
  return { fetchedAt: (opts.now ?? Date.now)(), sources }
}

/**
 * AI 해석 (서버가 로컬 Ollama를 부른다, docs/api/report-frontend.md 요청 B).
 * POST /api/reports/interpretations {summary} → {model, text, generated_at, unverified_numbers}
 * 가짜 모드에는 AI 서버가 없다 → 문장을 만들어 내지 않고 503으로 알린다.
 * @param {object} summary domain/report.js reportForAi 결과 (식별자 없음)
 * @returns {Promise<{model: string, text: string, generatedAt: number|null, unverifiedNumbers: string[]}>}
 *   unverifiedNumbers: 문장에 있지만 보낸 요약에 없는 숫자 (서버 검사, 사람이 확인)
 */
export async function requestInterpretation(summary, { signal } = {}) {
  if (apiMode() !== 'server')
    throw new ApiError({
      status: 503,
      code: 'AI_UNAVAILABLE',
      message: '가짜 모드에는 AI 해석 서버가 없습니다. 서버 모드에서 쓸 수 있습니다.',
    })
  const body = await request('POST', '/api/reports/interpretations', { json: { summary }, signal })
  const text = typeof body?.text === 'string' ? body.text.trim() : ''
  if (!text)
    throw new ApiError({ status: 503, code: 'AI_UNAVAILABLE', message: 'AI 해석이 비어 있습니다.' })
  const t = Date.parse(body?.generated_at ?? '')
  const unverified = Array.isArray(body?.unverified_numbers)
    ? body.unverified_numbers.map(String)
    : []
  return {
    model: String(body?.model ?? ''),
    text,
    generatedAt: Number.isNaN(t) ? null : t,
    unverifiedNumbers: unverified,
  }
}
