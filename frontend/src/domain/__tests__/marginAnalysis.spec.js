import { describe, expect, it } from 'vitest'
import {
  MAX_RANGE_MS,
  causeShares,
  checkRange,
  findGaps,
  findStopRiskIntervals,
  summarizeMargins,
  timeTicks,
} from '../marginAnalysis'

// 11/21 09:00 KST 부터 5초 칸. TZ=UTC 로 돌려도 같다(시각은 ms 숫자만 쓴다)
const T0 = Date.parse('2026-11-21T09:00:00+09:00')
const at = (i) => T0 + i * 5000
const num = (i, marginS, primaryCause = 'CELL_FULL') => ({
  at: at(i),
  marginS,
  marginState: 'NUMBER',
  primaryCause,
})
const cc = (i, primaryCause = 'CELL_FAULT') => ({
  at: at(i),
  marginS: null,
  marginState: 'CANNOT_CLEAR',
  primaryCause,
})
const st = (i, marginState) => ({ at: at(i), marginS: null, marginState, primaryCause: null })

describe('정지 위험 구간 찾기', () => {
  it('여유 < 0 이 이어진 샘플을 한 구간으로, 결정 원인은 가장 낮은 지점의 원인', () => {
    const items = [
      num(0, 30),
      num(1, -5, 'CELL_FULL'),
      num(2, -20, 'AGV_STALLED'),
      num(3, -8, 'CELL_FULL'),
      num(4, 0), // 0초는 위험 아님 (여유 < 0 만)
    ]
    expect(findStopRiskIntervals(items)).toEqual([
      {
        no: 1,
        startAt: at(1),
        endAt: at(4), // 마지막 샘플 + 5초
        durationS: 15,
        minMarginS: -20,
        cannotClear: false,
        lowestAt: at(2),
        primaryCause: 'AGV_STALLED',
      },
    ])
  })

  it('빈칸(샘플 없음)이 끼면 구간을 끊는다', () => {
    const items = [num(0, -5), num(1, -6), num(3, -7), num(4, -2)] // 2번 칸 없음
    const got = findStopRiskIntervals(items)
    expect(got.map((r) => [r.no, r.startAt, r.durationS])).toEqual([
      [1, at(0), 10],
      [2, at(3), 10],
    ])
  })

  it('비움 불가도 정지 위험: 구간의 원인은 첫 비움 불가 샘플의 원인, 최저 여유는 비움 불가', () => {
    const items = [
      num(0, -3, 'CELL_FULL'),
      num(1, -40, 'CELL_FULL'),
      cc(2, 'CELL_FAULT'),
      cc(3, 'AGV_SHORTAGE'),
      num(4, 10),
    ]
    const [r] = findStopRiskIntervals(items)
    expect(r).toMatchObject({
      startAt: at(0),
      durationS: 20,
      minMarginS: null,
      cannotClear: true,
      lowestAt: at(2),
      primaryCause: 'CELL_FAULT',
    })
  })

  it('다른 상태(판단 불가·만차 위험 없음)가 끼면 끊는다, 원인이 없으면 판단 불가로 센다', () => {
    const items = [num(0, -5, null), st(1, 'UNKNOWN'), num(2, -5, 'CELL_FULL'), st(3, 'NO_RISK')]
    const got = findStopRiskIntervals(items)
    expect(got.map((r) => r.primaryCause)).toEqual(['UNKNOWN', 'CELL_FULL'])
  })

  it('정지 위험이 없으면 빈 목록, 입력이 비었거나 이상해도 빈 목록', () => {
    expect(findStopRiskIntervals([num(0, 10), num(1, 124)])).toEqual([])
    expect(findStopRiskIntervals([])).toEqual([])
    expect(findStopRiskIntervals(null)).toEqual([])
    expect(findStopRiskIntervals([null, { at: 'x' }])).toEqual([])
  })

  it('같은 최저값이 둘이면 먼저 온 지점, 순서가 섞여 와도 시각순으로 본다', () => {
    const items = [num(2, -9, 'AGV_STALLED'), num(0, -9, 'CELL_FULL'), num(1, -1)]
    const [r] = findStopRiskIntervals(items)
    expect(r.lowestAt).toBe(at(0))
    expect(r.primaryCause).toBe('CELL_FULL')
  })

  it('같은 입력을 두 번 넣으면 같은 결과, 입력 배열은 바꾸지 않는다', () => {
    const items = [num(1, -5), num(0, -2), cc(5), num(6, -1)]
    const copy = structuredClone(items)
    expect(findStopRiskIntervals(items)).toEqual(findStopRiskIntervals(items))
    expect(items).toEqual(copy)
  })
})

describe('원인 비율과 요약', () => {
  const iv = (no, primaryCause, extra = {}) => ({
    no,
    primaryCause,
    startAt: at(no * 10),
    endAt: at(no * 10 + 2),
    durationS: 10,
    minMarginS: -no,
    cannotClear: false,
    lowestAt: at(no * 10),
    ...extra,
  })

  it('원인별 횟수·비율, 많은 순, 같으면 원인 코드 이름순, 0회 원인은 없다', () => {
    const shares = causeShares([
      iv(1, 'CELL_FULL'),
      iv(2, 'AGV_STALLED'),
      iv(3, 'CELL_FULL'),
      iv(4, 'CELL_FAULT'),
    ])
    expect(shares).toEqual([
      { cause: 'CELL_FULL', count: 2, ratio: 0.5 },
      { cause: 'AGV_STALLED', count: 1, ratio: 0.25 },
      { cause: 'CELL_FAULT', count: 1, ratio: 0.25 },
    ])
    expect(causeShares([])).toEqual([])
  })

  it('요약: 횟수, 최다 원인(동률이면 이름순), 누적 시간과 기간 중 비율', () => {
    const intervals = [iv(1, 'CELL_FULL'), iv(2, 'AGV_STALLED')]
    const s = summarizeMargins([], intervals, { fromMs: T0, toMs: T0 + 1000_000 })
    expect(s.count).toBe(2)
    expect(s.noStopRisk).toBe(false)
    expect(s.topCause).toEqual({ cause: 'AGV_STALLED', count: 1, ratio: 0.5 })
    expect(s.totalS).toBe(20)
    expect(s.totalRatio).toBeCloseTo(0.02)
  })

  it('가장 낮았던 여유: 기간 전체의 가장 낮은 숫자 여유와 시각, 그 시각이 든 구간 번호', () => {
    const items = [num(0, 50), num(1, -3), num(2, -30), cc(4), num(6, 200)]
    const intervals = findStopRiskIntervals(items)
    const s = summarizeMargins(items, intervals, { fromMs: T0, toMs: at(10) })
    expect(s.lowest).toEqual({ marginS: -30, cannotClear: false, at: at(2), intervalNo: 1 })
  })

  it('숫자 여유가 없고 비움 불가만 있으면 가장 낮은 것은 비움 불가', () => {
    const items = [cc(3), cc(4)]
    const s = summarizeMargins(items, findStopRiskIntervals(items), { fromMs: T0, toMs: at(10) })
    expect(s.lowest).toEqual({ marginS: null, cannotClear: true, at: at(3), intervalNo: 1 })
  })

  it('구간이 0개면 정지 위험 없음: 최다 원인 없음, 누적 0', () => {
    const items = [num(0, 10)]
    const s = summarizeMargins(items, [], { fromMs: T0, toMs: at(10) })
    expect(s).toMatchObject({
      count: 0,
      noStopRisk: true,
      topCause: null,
      totalS: 0,
      totalRatio: 0,
    })
    expect(s.lowest).toEqual({ marginS: 10, cannotClear: false, at: at(0), intervalNo: null })
    expect(summarizeMargins([], [], { fromMs: T0, toMs: at(10) }).lowest).toBeNull()
  })
})

describe('기간 검사 (요청 전에)', () => {
  it('24시간까지는 통과', () => {
    expect(checkRange(T0, T0 + MAX_RANGE_MS)).toEqual({ ok: true })
    expect(checkRange(T0, T0 + 3600_000)).toEqual({ ok: true })
  })
  it('24시간 초과, 시작 ≥ 끝, 비었거나 잘못된 값은 막고 이유를 준다', () => {
    expect(checkRange(T0, T0 + MAX_RANGE_MS + 60_000)).toEqual({ ok: false, reason: 'TOO_LONG' })
    expect(checkRange(T0, T0)).toEqual({ ok: false, reason: 'ORDER' })
    expect(checkRange(T0 + 1, T0)).toEqual({ ok: false, reason: 'ORDER' })
    expect(checkRange(null, T0)).toEqual({ ok: false, reason: 'EMPTY' })
    expect(checkRange(T0, Number.NaN)).toEqual({ ok: false, reason: 'EMPTY' })
  })
})

describe('기록 없는 시간(빈칸)', () => {
  it('샘플 사이가 5초보다 벌어진 곳과 기간 앞뒤의 빈 곳', () => {
    const items = [num(2, 10), num(3, 10), num(6, 10)]
    expect(findGaps(items, { fromMs: T0, toMs: at(10) })).toEqual([
      { start: T0, end: at(2) },
      { start: at(4), end: at(6) },
      { start: at(7), end: at(10) },
    ])
  })
  it('빈칸이 없으면 빈 목록, 기록이 하나도 없으면 기간 전체', () => {
    const items = [num(0, 10), num(1, 10)]
    expect(findGaps(items, { fromMs: T0, toMs: at(2) })).toEqual([])
    expect(findGaps([], { fromMs: T0, toMs: at(2) })).toEqual([{ start: T0, end: at(2) }])
  })
})

describe('가로축 눈금 (KST 정각 기준)', () => {
  const H = 3600_000
  it('1시간이면 10분마다, 8시간이면 1시간마다, 24시간이면 3시간마다', () => {
    expect(timeTicks(T0, T0 + H)).toHaveLength(7) // 09:00 ~ 10:00
    expect(timeTicks(T0 + 60_000, T0 + H)[0]).toBe(T0 + 10 * 60_000)
    expect(timeTicks(T0, T0 + 8 * H)).toHaveLength(9)
    const day = timeTicks(T0, T0 + 24 * H)
    expect(day[1] - day[0]).toBe(3 * H)
    expect((day[0] + 9 * H) % (3 * H)).toBe(0) // KST 0·3·6…시
  })
})
