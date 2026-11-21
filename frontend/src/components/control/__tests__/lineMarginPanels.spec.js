import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { ApiError } from '@/api/http'
import { fetchLineMargins, fetchLineStopCauses } from '@/api/lineMargins'
import LineMarginTrend from '../LineMarginTrend.vue'
import LineStopCauseBars from '../LineStopCauseBars.vue'
import AlertPanel from '../AlertPanel.vue'
import { buildTrend } from '../marginTrend'

vi.mock('@/api/lineMargins', () => ({
  fetchLineMargins: vi.fn(),
  fetchLineStopCauses: vi.fn(),
}))

// 11/21 10:00 KST (= 01:00 UTC). TZ=UTC 로 돌려도 '오늘'은 KST 날짜
const NOW = Date.parse('2026-11-21T10:00:00+09:00')
const FROM = NOW - 30 * 60_000
const row = (sec, o = {}) => ({ at: FROM + sec * 1000, marginS: 56, marginState: 'NUMBER', ...o })
const err400 = () =>
  new ApiError({ status: 400, code: 'VALIDATION_ERROR', message: '기간은 24시간까지입니다.' })

beforeEach(() => {
  vi.useFakeTimers()
  vi.setSystemTime(NOW)
})
afterEach(() => {
  vi.useRealTimers()
  vi.clearAllMocks()
})

describe('여유시간 추이 (최근 30분)', () => {
  const ITEMS = [
    row(0),
    row(5, { marginS: 20 }),
    row(10, { marginS: -10 }),
    // 15·20초 빈칸 → 선이 끊긴다
    row(25, { marginS: null, marginState: 'CANNOT_CLEAR' }),
    row(30, { marginS: null, marginState: 'UNKNOWN' }),
    row(35, { marginS: null, marginState: 'NO_RISK' }),
    row(40),
    row(45),
  ]

  it('최근 30분 [지금−30분, 지금) 을 묻는다', async () => {
    fetchLineMargins.mockResolvedValue([])
    const w = mount(LineMarginTrend)
    await flushPromises()
    expect(fetchLineMargins).toHaveBeenCalledWith(FROM, NOW)
    w.unmount()
  })

  it('빈칸에서 선을 끊고, 숫자가 아닌 상태는 구간 색으로', async () => {
    fetchLineMargins.mockResolvedValue(ITEMS)
    const w = mount(LineMarginTrend)
    await flushPromises()
    expect(w.findAll('[data-test="trend-line"]')).toHaveLength(2)
    expect(w.findAll('[data-test="trend-band"]').map((b) => b.attributes('data-state'))).toEqual([
      'CANNOT_CLEAR',
      'UNKNOWN',
      'NO_RISK',
    ])
    w.unmount()
  })

  it('기준선 124초(주의)·0초(위험)가 계산한 위치에', async () => {
    fetchLineMargins.mockResolvedValue(ITEMS)
    const w = mount(LineMarginTrend)
    await flushPromises()
    const svg = w.get('svg')
    const [, , vw, vh] = svg.attributes('viewBox').split(' ').map(Number)
    const { refs } = buildTrend(ITEMS, { fromMs: FROM, toMs: NOW, width: vw, height: vh })
    expect(Number(w.get('[data-test="ref-warning"]').attributes('y1'))).toBeCloseTo(refs.warning)
    expect(Number(w.get('[data-test="ref-critical"]').attributes('y1'))).toBeCloseTo(refs.critical)
    expect(w.text()).toContain('124초')
    expect(w.text()).toContain('0초')
    w.unmount()
  })

  it('10초에 한 번만 다시 묻고, 같은 응답이면 화면이 같다', async () => {
    fetchLineMargins.mockResolvedValue(ITEMS)
    // 기간이 같아야 같은 응답을 비교할 수 있으니 시계를 고정한다
    const w = mount(LineMarginTrend, { props: { clock: () => NOW } })
    await flushPromises()
    const first = w.html()
    await vi.advanceTimersByTimeAsync(9_000)
    expect(fetchLineMargins).toHaveBeenCalledTimes(1)
    await vi.advanceTimersByTimeAsync(1_000)
    await flushPromises()
    expect(fetchLineMargins).toHaveBeenCalledTimes(2)
    expect(fetchLineMargins).toHaveBeenLastCalledWith(FROM, NOW)
    expect(w.html()).toBe(first)
    w.unmount()
    await vi.advanceTimersByTimeAsync(30_000)
    expect(fetchLineMargins).toHaveBeenCalledTimes(2) // 닫으면 멈춘다
  })

  it('앞 요청이 끝나지 않았으면 다음 갱신은 건너뛴다', async () => {
    let resolve
    fetchLineMargins.mockImplementation(() => new Promise((r) => (resolve = r)))
    const w = mount(LineMarginTrend)
    await vi.advanceTimersByTimeAsync(25_000)
    expect(fetchLineMargins).toHaveBeenCalledTimes(1)
    resolve([])
    w.unmount()
  })

  it('기록이 없으면 "기록 없음" 한 줄만', async () => {
    fetchLineMargins.mockResolvedValue([])
    const w = mount(LineMarginTrend)
    await flushPromises()
    expect(w.find('svg').exists()).toBe(false)
    expect(w.get('[data-test="trend-empty"]').text()).toBe('기록 없음')
    w.unmount()
  })

  it('400 이면 서버 이유를 오류 문구로', async () => {
    fetchLineMargins.mockRejectedValue(err400())
    const w = mount(LineMarginTrend)
    await flushPromises()
    expect(w.get('[data-test="trend-error"]').text()).toBe(
      '불러오지 못함: 기간은 24시간까지입니다.',
    )
    expect(w.find('svg').exists()).toBe(false)
    w.unmount()
  })
})

describe('관제 서랍(AlertPanel) 안 위치', () => {
  it('라인 경보가 없어도 라인 칸 아래 추이·집계가 보이고, 데이터가 없으면 각각 "기록 없음" 한 줄', async () => {
    fetchLineMargins.mockResolvedValue([])
    fetchLineStopCauses.mockResolvedValue({ stopRisk: [], warningOnly: [] })
    const w = mount(AlertPanel, { props: { alerts: [] } })
    await flushPromises()
    const html = w.html()
    const lineEmpty = html.indexOf('지금 라인 경보 없음')
    const trend = html.indexOf('data-test="margin-trend"')
    const bars = html.indexOf('data-test="cause-bars"')
    const others = html.indexOf('활성 경보 없음')
    expect(lineEmpty).toBeGreaterThan(-1)
    expect(lineEmpty < trend && trend < bars && bars < others).toBe(true)
    expect(w.get('[data-test="trend-empty"]').text()).toBe('기록 없음')
    expect(w.get('[data-test="causes-empty"]').text()).toBe('기록 없음')
    w.unmount()
  })
})

describe('정지 위험 원인별 집계 (오늘)', () => {
  const r = (primaryCause, count) => ({ primaryCause, count, totalDurationS: 0, minMarginS: 0 })

  it('오늘 KST 00:00 ~ 다음 날 00:00 을 묻는다', async () => {
    fetchLineStopCauses.mockResolvedValue({ stopRisk: [], warningOnly: [] })
    const w = mount(LineStopCauseBars)
    await flushPromises()
    expect(fetchLineStopCauses).toHaveBeenCalledWith(
      Date.parse('2026-11-21T00:00:00+09:00'),
      Date.parse('2026-11-22T00:00:00+09:00'),
    )
    w.unmount()
  })

  it('두 목록이 모두 [] 이면 "기록 없음" 한 줄만', async () => {
    fetchLineStopCauses.mockResolvedValue({ stopRisk: [], warningOnly: [] })
    const w = mount(LineStopCauseBars)
    await flushPromises()
    expect(w.findAll('[data-test="cause-row"]')).toHaveLength(0)
    expect(w.get('[data-test="causes-empty"]').text()).toBe('기록 없음')
    w.unmount()
  })

  it('정지 위험 → 주의만 순서, 각 목록은 서버 순서 그대로. 원인 이름은 한국어, 막대는 건수 비율', async () => {
    fetchLineStopCauses.mockResolvedValue({
      stopRisk: [r('CELL_FAULT', 2), r('AGV_STALLED', 1)],
      warningOnly: [r('AGV_SHORTAGE', 4)],
    })
    const w = mount(LineStopCauseBars)
    await flushPromises()
    const rows = w.findAll('[data-test="cause-row"]')
    expect(rows.map((x) => [x.attributes('data-group'), x.get('.lc-name').text()])).toEqual([
      ['stop_risk', '셀 고장'],
      ['stop_risk', 'AGV 진행 없음'],
      ['warning_only', '차체 AGV 부족'],
    ])
    expect(rows.map((x) => x.get('.lc-count').text())).toEqual(['2', '1', '4'])
    expect(rows.map((x) => x.get('.lc-fill').attributes('style'))).toEqual([
      'width: 50%;',
      'width: 25%;',
      'width: 100%;',
    ])
    w.unmount()
  })

  it('막대는 최대 4줄, 넘치면 "외 N"', async () => {
    fetchLineStopCauses.mockResolvedValue({
      stopRisk: [r('CELL_FAULT', 3), r('KIT_SHORTAGE', 2), r('CELL_FULL', 1)],
      warningOnly: [r('AGV_SHORTAGE', 2), r('AGV_COMM_LOST', 1), r('UNKNOWN', 1)],
    })
    const w = mount(LineStopCauseBars)
    await flushPromises()
    const rows = w.findAll('[data-test="cause-row"]')
    expect(rows).toHaveLength(4)
    expect(rows.map((x) => x.get('.lc-name').text())).toEqual([
      '셀 고장',
      '셀 키트 결품',
      '목적 셀 만차',
      '차체 AGV 부족',
    ])
    expect(w.get('[data-test="causes-more"]').text()).toBe('외 2')
    w.unmount()
  })

  it('모르는 원인 코드는 코드 그대로', async () => {
    fetchLineStopCauses.mockResolvedValue({ stopRisk: [r('NEW_CAUSE', 1)], warningOnly: [] })
    const w = mount(LineStopCauseBars)
    await flushPromises()
    expect(w.get('.lc-name').text()).toBe('NEW_CAUSE')
    w.unmount()
  })

  it('400 이면 서버 이유를 오류 문구로', async () => {
    fetchLineStopCauses.mockRejectedValue(err400())
    const w = mount(LineStopCauseBars)
    await flushPromises()
    expect(w.get('[data-test="causes-error"]').text()).toBe(
      '불러오지 못함: 기간은 24시간까지입니다.',
    )
    w.unmount()
  })
})
