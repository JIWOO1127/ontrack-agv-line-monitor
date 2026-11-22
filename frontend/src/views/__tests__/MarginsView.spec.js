import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { ApiError } from '@/api/http'
import { fetchLineMargins } from '@/api/lineMargins'
import MarginsView from '../MarginsView.vue'

vi.mock('@/api/lineMargins', () => ({ fetchLineMargins: vi.fn() }))

// 11/21 10:00 KST (= 01:00 UTC). TZ=UTC 로 돌려도 화면 시각은 KST
const NOW = Date.parse('2026-11-21T10:00:00+09:00')
const H = 3600_000
const FROM = NOW - H
const row = (sec, marginS, o = {}) => ({
  at: FROM + sec * 1000,
  marginS,
  marginState: 'NUMBER',
  primaryCause: 'CELL_FULL',
  ...o,
})
const cc = (sec, primaryCause = 'CELL_FAULT') =>
  row(sec, null, { marginState: 'CANNOT_CLEAR', primaryCause })

// 정지 위험 구간 3개: ① 09:00:05~ 최저 −30(목적 셀 만차) ② 09:10:00~ 비움 불가(셀 고장) ③ 09:20:00~ 최저 −5(목적 셀 만차)
const ITEMS = [
  row(0, 40),
  row(5, -10),
  row(10, -30),
  row(15, 20),
  row(600, -2),
  cc(605),
  cc(610),
  row(615, 50),
  row(1200, -5),
  row(1205, 60),
]

const mountView = () => mount(MarginsView, { props: { clock: () => NOW } })

beforeEach(() => {
  vi.useFakeTimers()
  vi.setSystemTime(NOW)
})
afterEach(() => {
  vi.useRealTimers()
  vi.clearAllMocks()
})

describe('여유시간 분석 페이지: 기간', () => {
  it('처음에는 최근 1시간 [지금−1시간, 지금) 을 묻는다', async () => {
    fetchLineMargins.mockResolvedValue([])
    const w = mountView()
    await flushPromises()
    expect(fetchLineMargins).toHaveBeenCalledTimes(1)
    expect(fetchLineMargins).toHaveBeenCalledWith(FROM, NOW)
    expect(w.get('[data-test="preset-1h"]').attributes('aria-pressed')).toBe('true')
  })

  it('8시간·24시간 버튼을 누르면 그 기간으로 다시 묻는다', async () => {
    fetchLineMargins.mockResolvedValue([])
    const w = mountView()
    await flushPromises()
    await w.get('[data-test="preset-8h"]').trigger('click')
    await flushPromises()
    expect(fetchLineMargins).toHaveBeenLastCalledWith(NOW - 8 * H, NOW)
    await w.get('[data-test="preset-24h"]').trigger('click')
    await flushPromises()
    expect(fetchLineMargins).toHaveBeenLastCalledWith(NOW - 24 * H, NOW)
    expect(w.get('[data-test="preset-24h"]').attributes('aria-pressed')).toBe('true')
  })

  it('직접 입력: 24시간 이하면 그 기간(KST)으로 묻는다', async () => {
    fetchLineMargins.mockResolvedValue([])
    const w = mountView()
    await flushPromises()
    await w.get('[data-test="range-from"]').setValue('2026-11-21T08:00')
    await w.get('[data-test="range-to"]').setValue('2026-11-21T16:00')
    await w.get('[data-test="range-apply"]').trigger('click')
    await flushPromises()
    expect(fetchLineMargins).toHaveBeenLastCalledWith(
      Date.parse('2026-11-21T08:00:00+09:00'),
      Date.parse('2026-11-21T16:00:00+09:00'),
    )
    expect(w.find('[data-test="range-error"]').exists()).toBe(false)
  })

  it('24시간을 넘거나 시작 ≥ 끝이면 묻지 않고 이유를 보인다', async () => {
    fetchLineMargins.mockResolvedValue([])
    const w = mountView()
    await flushPromises()
    fetchLineMargins.mockClear()

    await w.get('[data-test="range-from"]').setValue('2026-11-20T08:00')
    await w.get('[data-test="range-to"]').setValue('2026-11-21T08:01')
    await w.get('[data-test="range-apply"]').trigger('click')
    await flushPromises()
    expect(fetchLineMargins).not.toHaveBeenCalled()
    expect(w.get('[data-test="range-error"]').text()).toContain('24시간')

    await w.get('[data-test="range-from"]').setValue('2026-11-21T09:00')
    await w.get('[data-test="range-to"]').setValue('2026-11-21T09:00')
    await w.get('[data-test="range-apply"]').trigger('click')
    await flushPromises()
    expect(fetchLineMargins).not.toHaveBeenCalled()
    expect(w.get('[data-test="range-error"]').text()).toContain('시작')
  })

  it('서버 오류는 이유를 보인다', async () => {
    fetchLineMargins.mockRejectedValue(
      new ApiError({ status: 400, code: 'VALIDATION_ERROR', message: '기간은 24시간까지입니다.' }),
    )
    const w = mountView()
    await flushPromises()
    expect(w.get('[data-test="load-error"]').text()).toContain('기간은 24시간까지입니다.')
  })
})

describe('여유시간 분석 페이지: 같은 기준(5초 샘플)으로 요약·그래프·비율·표', () => {
  it('요약: 정지 위험 횟수, 가장 많은 원인과 비율, 가장 낮았던 여유와 시각, 누적 시간', async () => {
    fetchLineMargins.mockResolvedValue(ITEMS)
    const w = mountView()
    await flushPromises()
    expect(w.get('[data-test="sum-count"]').text()).toContain('3')
    const top = w.get('[data-test="sum-top"]').text()
    expect(top).toContain('목적 셀 만차')
    expect(top).toContain('67%')
    expect(top).toContain('3회 중 2회')
    const low = w.get('[data-test="sum-lowest"]').text()
    expect(low).toContain('−30초')
    expect(low).toContain('09:00:10')
    expect(low).toContain('①')
    // 누적: 10초 + 15초 + 5초 = 30초
    expect(w.get('[data-test="sum-total"]').text()).toContain('30초')
  })

  it('그래프의 빨간 동그라미 수 = 구간 수, 번호가 붙는다', async () => {
    fetchLineMargins.mockResolvedValue(ITEMS)
    const w = mountView()
    await flushPromises()
    const dots = w.findAll('[data-test="risk-dot"]')
    expect(dots).toHaveLength(3)
    expect(dots.map((d) => d.attributes('data-no'))).toEqual(['1', '2', '3'])
  })

  it('동그라미에 마우스를 올리면 시각·최저 여유·결정 원인·구간 길이, 비움 불가는 "비움 불가"', async () => {
    fetchLineMargins.mockResolvedValue(ITEMS)
    const w = mountView()
    await flushPromises()
    expect(w.find('[data-test="risk-tooltip"]').exists()).toBe(false)

    const dots = w.findAll('[data-test="risk-dot"]')
    await dots[0].trigger('mouseenter')
    let tip = w.get('[data-test="risk-tooltip"]').text()
    expect(tip).toContain('정지 위험 ①')
    expect(tip).toContain('09:00:05')
    expect(tip).toContain('−30초')
    expect(tip).toContain('10초') // 길이
    expect(tip).toContain('목적 셀 만차')

    await dots[0].trigger('mouseleave')
    expect(w.find('[data-test="risk-tooltip"]').exists()).toBe(false)

    await dots[1].trigger('focus') // 키보드로도
    tip = w.get('[data-test="risk-tooltip"]').text()
    expect(tip).toContain('정지 위험 ②')
    expect(tip).toContain('비움 불가')
    expect(tip).toContain('셀 고장')
  })

  it('원인 비율: 횟수가 있는 원인만, 많은 순', async () => {
    fetchLineMargins.mockResolvedValue(ITEMS)
    const w = mountView()
    await flushPromises()
    const rows = w.findAll('[data-test="cause-row"]').map((r) => r.text())
    expect(rows).toHaveLength(2)
    expect(rows[0]).toContain('목적 셀 만차')
    expect(rows[0]).toContain('67%')
    expect(rows[0]).toContain('2회')
    expect(rows[1]).toContain('셀 고장')
    expect(rows[1]).toContain('33%')
  })

  it('구간 표: 최근 것이 위, 시각·길이·최저 여유·결정 원인', async () => {
    fetchLineMargins.mockResolvedValue(ITEMS)
    const w = mountView()
    await flushPromises()
    const rows = w.findAll('[data-test="interval-row"]')
    expect(rows.map((r) => r.attributes('data-no'))).toEqual(['3', '2', '1'])
    const second = rows[1].text()
    expect(second).toContain('09:10:00')
    expect(second).toContain('15초')
    expect(second).toContain('비움 불가')
    expect(second).toContain('셀 고장')
  })

  it('표의 행을 누르면 그래프의 그 동그라미를 강조하고 말풍선을 보인다', async () => {
    fetchLineMargins.mockResolvedValue(ITEMS)
    const w = mountView()
    await flushPromises()
    await w.findAll('[data-test="interval-row"]')[0].trigger('click') // ③
    const active = w.findAll('[data-test="risk-dot"]').filter((d) => d.classes('is-active'))
    expect(active.map((d) => d.attributes('data-no'))).toEqual(['3'])
    expect(w.get('[data-test="risk-tooltip"]').text()).toContain('정지 위험 ③')
  })

  it('구간이 없으면 정지 위험 없음', async () => {
    fetchLineMargins.mockResolvedValue([row(0, 40), row(5, 30)])
    const w = mountView()
    await flushPromises()
    expect(w.get('[data-test="sum-count"]').text()).toContain('0')
    expect(w.get('[data-test="sum-top"]').text()).toContain('정지 위험 없음')
    expect(w.findAll('[data-test="risk-dot"]')).toHaveLength(0)
    expect(w.findAll('[data-test="interval-row"]')).toHaveLength(0)
  })
})
