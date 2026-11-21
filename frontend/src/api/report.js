// 운영 보고서 원천 조회 (T3-72). 기존 조회 API를 그대로 부른다 → 로그인·권한·오류 처리도 같다.
// 하나가 실패해도 나머지로 보고서를 만들 수 있게 결과를 따로 담는다(부분 응답).
// 서버 기간 집계 API가 생기면(docs/api/report-frontend.md) 여기서 바꾼다.
import { fetchAgvs, fetchEquipments, fetchKitStocks, fetchTasks, fetchVehicles } from './plant'
import { fetchAlertHistory } from './history'
import { fetchMasterSheets } from './masterData'
import { fetchPlans } from './plans'
import { apiMode } from './mode'
import { ApiError, request } from './http'

// 보고서 종류가 쓸 수 있는 원천 전부. 키는 domain/report.js·domain/reports/*.js SOURCE_LABEL과 같다.
export const ALL_SOURCES = {
  alerts: fetchAlertHistory,
  equipments: fetchEquipments,
  vehicles: fetchVehicles,
  tasks: () => fetchTasks(),
  kitStocks: fetchKitStocks,
  agvs: fetchAgvs,
  plans: fetchPlans,
  // 기준정보 시트 → [{name, rows}] (원천은 모두 목록이다)
  master: async () =>
    Object.entries(await fetchMasterSheets()).map(([name, sheet]) => ({ name, rows: sheet.rows })),
}
// 관제 근무 정리에 쓰는 원천 (종류가 키를 따로 말하지 않을 때의 기본)
export const REPORT_SOURCES = ['alerts', 'equipments', 'vehicles']

/**
 * 보고서 종류가 필요한 원천만 부른다(`keys`). 하나가 실패해도 나머지는 담긴다.
 * @param {{keys?: string[], now?: () => number, sources?: Record<string, () => Promise<object[]>>}} [opts]
 *   keys: 부를 원천 키 (기본 REPORT_SOURCES), sources·now: 테스트용
 * @returns {Promise<{fetchedAt: number, sources: Record<string, {ok: boolean, items?: object[], error?: string}>}>}
 */
export async function fetchReportSources(opts = {}) {
  const fns = opts.sources ?? ALL_SOURCES
  const keys = opts.keys ?? (opts.sources ? Object.keys(fns) : REPORT_SOURCES)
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

// 개발 서버에서만 켜진다(배포 빌드에는 import.meta.env.DEV가 false). 주소가 비어 있으면 꺼진 상태.
const devAiUrl = () => (import.meta.env.DEV ? String(import.meta.env.VITE_AI_URL ?? '').trim() : '')

// 개발용 AI 연결 서버에 보낸다. 로그인·CSRF가 없는 서버라 http.js의 request()를 쓰지 않고 fetch로 직접 보낸다.
async function requestDevAi(url, summary, signal) {
  let res
  try {
    res = await fetch(url, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ summary }),
      signal,
    })
  } catch (e) {
    if (e?.name === 'AbortError') throw e // 사용자가 취소한 것은 오류 문구로 바꾸지 않는다
    throw new ApiError({
      status: 503,
      code: 'AI_UNAVAILABLE',
      message: `개발용 AI 연결 서버(${url})에 연결하지 못했습니다. 서버를 켰는지 확인하세요.`,
    })
  }
  const body = await res.json().catch(() => null)
  if (!res.ok)
    throw new ApiError({
      status: res.status,
      code: body?.code ?? 'AI_UNAVAILABLE',
      message: body?.message || `개발용 AI 연결 서버가 ${res.status}로 답했습니다.`,
    })
  return body
}

/**
 * AI 해석 (서버가 로컬 Ollama를 부른다, docs/api/report-frontend.md 요청 B).
 * POST /api/reports/interpretations {summary} → {model, text, generated_at, unverified_numbers}
 * 가짜 모드에는 AI 서버가 없다 → 문장을 만들어 내지 않고 503으로 알린다.
 * 단, 개발 서버(vite dev)에서 VITE_AI_URL을 주면 가짜 모드에서도 그 주소의 '개발용 AI 연결 서버'
 * (backend 테스트 소스 DevAiBridge, tools/dev-ai/README.md)로 요청한다. 발표 화면 등에서 가짜 데이터에 대한 실제 AI 문장을 볼 때 쓴다.
 * @param {object} summary domain/report.js reportForAi 결과 (식별자 없음)
 * @returns {Promise<{model: string, text: string, generatedAt: number|null, unverifiedNumbers: string[]}>}
 *   unverifiedNumbers: 문장에 있지만 보낸 요약에 없는 숫자 (서버 검사, 사람이 확인)
 */
export async function requestInterpretation(summary, { signal } = {}) {
  let body
  if (apiMode() === 'server') {
    body = await request('POST', '/api/reports/interpretations', { json: { summary }, signal })
  } else {
    const url = devAiUrl()
    if (!url)
      throw new ApiError({
        status: 503,
        code: 'AI_UNAVAILABLE',
        message: '가짜 모드에는 AI 해석 서버가 없습니다. 서버 모드에서 쓸 수 있습니다.',
      })
    body = await requestDevAi(url, summary, signal)
  }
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
