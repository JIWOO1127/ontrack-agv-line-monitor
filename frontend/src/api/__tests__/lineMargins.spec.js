import { afterEach, describe, expect, it, vi } from 'vitest'
import { fetchLineMargins, fetchLineStopCauses } from '../lineMargins'
import { fakeLineMargins, fakeLineStopCauses } from '../fake/lineMargins'
import { findStopRiskIntervals } from '@/domain/marginAnalysis'

const FROM = Date.parse('2026-11-21T09:30:00+09:00')
const TO = Date.parse('2026-11-21T10:00:00+09:00')

const jsonRes = (status, body) => ({
  ok: status >= 200 && status < 300,
  status,
  headers: { get: () => 'application/json' },
  text: async () => JSON.stringify(body),
})

describe('정지 위험 여유시간·원인 집계 API (server 모드)', () => {
  afterEach(() => {
    vi.unstubAllEnvs()
    vi.unstubAllGlobals()
  })

  it('GET /api/line-margins: 시각은 +09:00 오프셋, + 는 %2B. 응답을 화면 모양으로', async () => {
    vi.stubEnv('VITE_API_MODE', 'server')
    const fetchMock = vi.fn(async () =>
      jsonRes(200, {
        items: [
          {
            at: '2026-11-21T10:00:00+09:00',
            margin_s: 56,
            margin_state: 'NUMBER',
            level: 'WARNING',
            primary_cause: 'CELL_FULL',
            t_full_s: 176,
            t_clear_s: 120,
            eta_agv_s: 18,
            eta_cell_s: 120,
            bf_occupied: 1,
          },
          {
            at: '2026-11-21T10:00:05+09:00',
            margin_s: null,
            margin_state: 'CANNOT_CLEAR',
            level: 'CRITICAL',
            primary_cause: 'AGV_SHORTAGE',
          },
        ],
        total: 2,
      }),
    )
    vi.stubGlobal('fetch', fetchMock)

    const items = await fetchLineMargins(FROM, TO)
    expect(fetchMock.mock.calls[0][0]).toBe(
      '/api/line-margins?from=2026-11-21T09%3A30%3A00%2B09%3A00&to=2026-11-21T10%3A00%3A00%2B09%3A00',
    )
    expect(items).toEqual([
      {
        at: Date.parse('2026-11-21T10:00:00+09:00'),
        marginS: 56,
        marginState: 'NUMBER',
        level: 'WARNING',
        primaryCause: 'CELL_FULL',
      },
      {
        at: Date.parse('2026-11-21T10:00:05+09:00'),
        marginS: null,
        marginState: 'CANNOT_CLEAR',
        level: 'CRITICAL',
        primaryCause: 'AGV_SHORTAGE',
      },
    ])
  })

  it('GET /api/line-stop-causes: 두 목록을 서버 순서 그대로', async () => {
    vi.stubEnv('VITE_API_MODE', 'server')
    const fetchMock = vi.fn(async () =>
      jsonRes(200, {
        from: '2026-11-21T00:00:00+09:00',
        to: '2026-11-22T00:00:00+09:00',
        stop_risk: [
          { primary_cause: 'CELL_FAULT', count: 2, total_duration_s: 400, min_margin_s: null },
          { primary_cause: 'AGV_STALLED', count: 1, total_duration_s: 50, min_margin_s: -1 },
        ],
        warning_only: [],
      }),
    )
    vi.stubGlobal('fetch', fetchMock)

    const r = await fetchLineStopCauses(
      Date.parse('2026-11-21T00:00:00+09:00'),
      Date.parse('2026-11-22T00:00:00+09:00'),
    )
    expect(fetchMock.mock.calls[0][0]).toBe(
      '/api/line-stop-causes?from=2026-11-21T00%3A00%3A00%2B09%3A00&to=2026-11-22T00%3A00%3A00%2B09%3A00',
    )
    expect(r.stopRisk.map((x) => [x.primaryCause, x.count])).toEqual([
      ['CELL_FAULT', 2],
      ['AGV_STALLED', 1],
    ])
    expect(r.warningOnly).toEqual([])
  })

  it('400 VALIDATION_ERROR 는 서버 message 를 담은 오류로 던진다', async () => {
    vi.stubEnv('VITE_API_MODE', 'server')
    vi.stubGlobal(
      'fetch',
      vi.fn(async () =>
        jsonRes(400, { code: 'VALIDATION_ERROR', message: '기간은 24시간까지입니다.' }),
      ),
    )
    await expect(fetchLineMargins(FROM, TO)).rejects.toMatchObject({
      status: 400,
      code: 'VALIDATION_ERROR',
      message: '기간은 24시간까지입니다.',
    })
  })

  it('목록이 아닌 응답도 빈 목록으로', async () => {
    vi.stubEnv('VITE_API_MODE', 'server')
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => jsonRes(200, {})),
    )
    expect(await fetchLineMargins(FROM, TO)).toEqual([])
    expect(await fetchLineStopCauses(FROM, TO)).toEqual({ stopRisk: [], warningOnly: [] })
  })
})

describe('가짜 데이터 (VITE_API_MODE=fake)', () => {
  it('30분 기간: 5초 칸, 기간 안, 숫자·빈칸·비움 불가·판단 불가·만차 위험 없음이 모두 있다', () => {
    const body = fakeLineMargins(FROM, TO)
    const at = body.items.map((r) => Date.parse(r.at))
    expect(body.total).toBe(body.items.length)
    expect(at.every((t) => t % 5000 === 0 && t >= FROM && t < TO)).toBe(true)
    expect(body.items.every((r) => r.at.endsWith('+09:00'))).toBe(true)
    for (let i = 1; i < at.length; i++) expect(at[i]).toBeGreaterThan(at[i - 1])
    expect(at.some((t, i) => i > 0 && t - at[i - 1] > 5000)).toBe(true) // 빈칸
    const states = new Set(body.items.map((r) => r.margin_state))
    expect([...states].sort()).toEqual(['CANNOT_CLEAR', 'NO_RISK', 'NUMBER', 'UNKNOWN'])
    // 숫자 상태만 정수 여유, 나머지는 null
    const bad = body.items.filter((r) =>
      r.margin_state === 'NUMBER' ? !Number.isInteger(r.margin_s) : r.margin_s !== null,
    )
    expect(bad).toEqual([])
  })

  it('같은 기간이면 같은 결과, 기간이 밀려도 같은 시각의 값은 같다', () => {
    expect(fakeLineMargins(FROM, TO)).toEqual(fakeLineMargins(FROM, TO))
    const later = fakeLineMargins(FROM + 60_000, TO + 60_000).items
    const common = later.find((r) => Date.parse(r.at) === FROM + 120_000)
    const before = fakeLineMargins(FROM, TO).items.find((r) => Date.parse(r.at) === FROM + 120_000)
    expect(common).toEqual(before)
  })

  it('1시간이면 여유시간 분석 페이지에 정지 위험 구간 4개·결정 원인 2~3종이 보인다 (T3-107)', async () => {
    const from = Date.parse('2026-11-21T09:00:00+09:00')
    const intervals = findStopRiskIntervals(await fetchLineMargins(from, from + 3600_000))
    expect(intervals).toHaveLength(4)
    const causes = new Set(intervals.map((r) => r.primaryCause))
    expect(causes.size).toBeGreaterThanOrEqual(2)
    expect(causes.size).toBeLessThanOrEqual(3)
    // 비움 불가 구간(동그라미가 그래프 맨 아래)과 숫자 구간이 둘 다 있다
    expect(intervals.some((r) => r.cannotClear)).toBe(true)
    expect(intervals.some((r) => !r.cannotClear)).toBe(true)
  })

  it('원인 집계는 docs 예시 값, from·to 는 요청한 기간', () => {
    const [from, to] = [
      Date.parse('2026-11-21T00:00:00+09:00'),
      Date.parse('2026-11-22T00:00:00+09:00'),
    ]
    const body = fakeLineStopCauses(from, to)
    expect(body.from).toBe('2026-11-21T00:00:00+09:00')
    expect(body.to).toBe('2026-11-22T00:00:00+09:00')
    expect(body.stop_risk.map((r) => r.primary_cause)).toEqual(['CELL_FAULT', 'AGV_STALLED'])
    expect(body.warning_only.map((r) => r.primary_cause)).toEqual(['AGV_SHORTAGE'])
  })

  it('fake 모드의 fetch 함수는 가짜 데이터를 화면 모양으로 돌려준다', async () => {
    const items = await fetchLineMargins(FROM, TO)
    expect(items.length).toBe(fakeLineMargins(FROM, TO).total)
    expect(items[0]).toHaveProperty('marginState')
    const causes = await fetchLineStopCauses(FROM, TO)
    expect(causes.stopRisk[0]).toMatchObject({ primaryCause: 'CELL_FAULT', count: 2 })
  })
})
