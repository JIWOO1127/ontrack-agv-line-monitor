import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import TimelineChart from '../TimelineChart.vue'
import BoxPlotChart from '../BoxPlotChart.vue'

const H = 3600000
const T0 = Date.parse('2026-11-18T09:00:00+09:00')
const hhmm = (ms) => new Date(ms + 9 * H).toISOString().slice(11, 16)
// 플롯 영역 (TimelineChart: 148~632)
const PL = 148
const PW = 632 - 148
const num = (el, a) => Number(el.attributes(a))

describe('TimelineChart', () => {
  const base = { from: T0, to: T0 + 4 * H, formatTick: hhmm }

  it('행마다 한 줄, 구간 x·폭은 기간에 비례', () => {
    const w = mount(TimelineChart, {
      props: {
        ...base,
        rows: [
          { label: 'S2-EQ1', sub: 'S2', intervals: [{ from: T0 + H, to: T0 + 2 * H }] },
          { label: 'M1-EQ1', intervals: [] },
        ],
      },
    })
    expect(w.findAll('[data-test=row]')).toHaveLength(2)
    const seg = w.get('[data-test=seg]')
    expect(num(seg, 'x')).toBeCloseTo(PL + PW / 4, 5)
    expect(num(seg, 'width')).toBeCloseTo(PW / 4, 5)
    expect(seg.get('title').text()).toBe('S2-EQ1 10:00~11:00 (60분)')
    expect(w.get('[data-test=timeline]').attributes('role')).toBe('img')
  })

  it('기간 밖으로 걸친 구간은 잘리고, 완전히 밖이면 그리지 않는다', () => {
    const w = mount(TimelineChart, {
      props: {
        ...base,
        rows: [
          {
            label: 'A',
            intervals: [
              { from: T0 - H, to: T0 + H }, // 앞쪽 잘림
              { from: T0 + 3.5 * H, to: T0 + 6 * H }, // 뒤쪽 잘림
              { from: T0 + 5 * H, to: T0 + 6 * H }, // 완전히 밖
            ],
          },
        ],
      },
    })
    const segs = w.findAll('[data-test=seg]')
    expect(segs).toHaveLength(2)
    expect(num(segs[0], 'x')).toBeCloseTo(PL, 5)
    expect(num(segs[0], 'width')).toBeCloseTo(PW / 4, 5)
    expect(num(segs[1], 'x') + num(segs[1], 'width')).toBeCloseTo(PL + PW, 5)
    expect(segs[0].get('title').text()).toBe('A 09:00~10:00 (60분)')
  })

  it('아주 짧은 구간도 최소 2px', () => {
    const w = mount(TimelineChart, {
      props: { ...base, rows: [{ label: 'A', intervals: [{ from: T0 + H, to: T0 + H + 6000 }] }] },
    })
    const seg = w.get('[data-test=seg]')
    expect(num(seg, 'width')).toBe(2)
    expect(seg.get('title').text()).toBe('A 10:00~10:00 (0.1분)')
  })

  it('눈금은 tickMs 간격, 최대 12개', () => {
    const four = mount(TimelineChart, { props: { ...base, rows: [{ label: 'A', intervals: [] }] } })
    expect(four.findAll('[data-test=tick]')).toHaveLength(5) // 09~13시
    const week = mount(TimelineChart, {
      props: {
        from: T0,
        to: T0 + 7 * 24 * H,
        formatTick: hhmm,
        rows: [{ label: 'A', intervals: [] }],
      },
    })
    const n = week.findAll('[data-test=tick]').length
    expect(n).toBeGreaterThan(0)
    expect(n).toBeLessThanOrEqual(12)
  })

  it('빈 rows면 안내 문구', () => {
    const w = mount(TimelineChart, { props: { ...base, rows: [] } })
    expect(w.find('[data-test=timeline]').exists()).toBe(false)
    expect(w.text()).toContain('표시할 값이 없습니다')
  })
})

describe('BoxPlotChart', () => {
  const rows = [
    { label: 'S2', box: { min: 9, q1: 12, median: 15, q3: 18, max: 30 }, n: 12 },
    { label: 'Q1', box: { min: 1, q1: 2, median: 3, q3: 4, max: 5 }, n: 6 },
    { label: 'IN', box: null, n: 2 },
  ]

  it('모든 행이 x축 하나를 같이 쓴다 (중앙값 위치가 값에 비례)', () => {
    const w = mount(BoxPlotChart, { props: { rows, unit: '분' } })
    expect(w.findAll('[data-test=row]')).toHaveLength(3)
    const meds = w.findAll('[data-test=median]').map((m) => num(m, 'x1'))
    expect(meds).toHaveLength(2)
    // 축 0~30: 128 + v/30*448
    expect(meds[0]).toBeCloseTo(128 + (15 / 30) * 448, 5)
    expect(meds[1]).toBeCloseTo(128 + (3 / 30) * 448, 5)
    expect(meds[0]).toBeGreaterThan(meds[1])
    // 눈금 0~30
    const ticks = w.findAll('[data-test=tick]').map((t) => t.text())
    expect(ticks[0]).toBe('0')
    expect(ticks.at(-1)).toBe('30')
  })

  it('title 문구와 n=', () => {
    const w = mount(BoxPlotChart, { props: { rows, unit: '분' } })
    expect(w.find('title').text()).toBe('S2 중앙값 15분 · Q1 12 · Q3 18 · 최소 9 · 최대 30 (n=12)')
    expect(w.text()).toContain('n=12')
  })

  it('box가 null이면 표본 부족 글씨', () => {
    const w = mount(BoxPlotChart, { props: { rows, unit: '분' } })
    const ins = w.findAll('[data-test=insufficient]')
    expect(ins).toHaveLength(1)
    expect(ins[0].text()).toBe('표본 부족')
    expect(w.text()).toContain('n=2')
  })

  it('빈 rows면 안내 문구', () => {
    const w = mount(BoxPlotChart, { props: { rows: [], unit: '분' } })
    expect(w.find('[data-test=boxplot]').exists()).toBe(false)
    expect(w.text()).toContain('표시할 값이 없습니다')
  })
})
