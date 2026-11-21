import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import ColumnChart from '../ColumnChart.vue'
import HistogramChart from '../HistogramChart.vue'
import HBarChart from '../HBarChart.vue'
import { niceTicks } from '../chartUtil'

// 경로 d에서 y 값들 → 막대 높이(아래 끝 - 위 끝)
const heightOf = (d) => {
  const ys = []
  for (const m of d.matchAll(/(?:M|Q)([\d.-]+),([\d.-]+)/g)) ys.push(Number(m[2]))
  for (const m of d.matchAll(/V([\d.-]+)/g)) ys.push(Number(m[1]))
  for (const m of d.matchAll(/v([\d.-]+)/g)) ys.push(ys[0] + Number(m[1]))
  return Math.max(...ys) - Math.min(...ys)
}

describe('niceTicks', () => {
  it('0부터 1·2·5 눈금', () => {
    expect(niceTicks(7)).toEqual([0, 2, 4, 6, 8])
    expect(niceTicks(48)).toEqual([0, 20, 40, 60])
    expect(niceTicks(0)).toEqual([0, 1])
  })
})

describe('ColumnChart', () => {
  const series2 = [
    { name: '위험', color: 'var(--critical)' },
    { name: '주의', color: 'var(--warning)' },
  ]

  it('버킷마다 막대, 누적 높이는 합에 비례, title에 계열별 값', () => {
    const w = mount(ColumnChart, {
      props: {
        buckets: [
          { label: '09:00', values: [2, 3] },
          { label: '10:00', values: [0, 1] },
        ],
        series: series2,
        unit: '건',
      },
    })
    expect(w.find('[data-test=column-chart]').exists()).toBe(true)
    const cols = w.findAll('[data-test^=col-]')
    expect(cols).toHaveLength(2)
    expect(cols[0].find('title').text()).toBe('09:00 위험 2건 · 주의 3건')
    expect(cols[0].findAll('path.seg')).toHaveLength(2)
    expect(cols[1].findAll('path.seg')).toHaveLength(1)
    // 누적 5 vs 1 → 높이 비 약 5 (조각 간격 2px 감안)
    const h0 = cols[0].findAll('path.seg').reduce((s, p) => s + heightOf(p.attributes('d')), 0)
    const h1 = heightOf(cols[1].find('path.seg').attributes('d'))
    expect(h0 / h1).toBeGreaterThan(4.5)
    expect(h0 / h1).toBeLessThan(5.1)
    expect(w.find('[data-test=legend]').text()).toContain('위험')
    expect(w.find('svg').attributes('role')).toBe('img')
  })

  it('계열이 하나면 범례 없음, title은 합계', () => {
    const w = mount(ColumnChart, {
      props: { buckets: [{ label: 'A', values: [4] }], series: [{ name: '건수' }], unit: '건' },
    })
    expect(w.find('[data-test=legend]').exists()).toBe(false)
    expect(w.find('title').text()).toBe('A 4건')
  })

  it('highlight 버킷은 강조, 라벨은 최대 12개 안팎', () => {
    const buckets = Array.from({ length: 24 }, (_, i) => ({ label: `${i}`, values: [1] }))
    const w = mount(ColumnChart, { props: { buckets, highlight: 5 } })
    expect(w.find('[data-test=col-5]').classes()).toContain('hl')
    expect(w.findAll('text.xl').length).toBeLessThanOrEqual(13)
    expect(w.find('[data-test=col-5] text.xl').exists()).toBe(true)
  })

  it('빈 데이터·전부 0이면 문구', () => {
    for (const buckets of [[], [{ label: 'a', values: [0] }]]) {
      const w = mount(ColumnChart, { props: { buckets } })
      expect(w.text()).toContain('표시할 값이 없습니다')
      expect(w.find('svg').exists()).toBe(false)
    }
  })
})

describe('HistogramChart', () => {
  const bins = [
    { from: 10, to: 12, count: 1 },
    { from: 12, to: 14, count: 4 },
    { from: 14, to: 16, count: 2 },
  ]

  it('칸마다 막대와 title, 경계 숫자, 단위', () => {
    const w = mount(HistogramChart, { props: { bins, unit: '분' } })
    expect(w.findAll('[data-test^=bin-]')).toHaveLength(3)
    expect(w.find('[data-test=bin-1] title').text()).toBe('12~14분 4건')
    const xl = w.findAll('text.xl').map((t) => t.text())
    expect(xl[0]).toBe('10')
    expect(xl.at(-1)).toBe('16분')
    const h = (i) => heightOf(w.find(`[data-test=bin-${i}] path`).attributes('d'))
    expect(h(1) / h(0)).toBeCloseTo(4, 0)
  })

  it('기준선 라벨, 가까우면 위아래로 엇갈림', () => {
    const w = mount(HistogramChart, {
      props: {
        bins,
        markers: [
          { value: 13, label: '중앙값 13' },
          { value: 13.2, label: 'p90 13.2' },
        ],
      },
    })
    const marks = w.findAll('[data-test=marker]')
    expect(marks.map((m) => m.find('text').text())).toEqual(['중앙값 13', 'p90 13.2'])
    const ys = marks.map((m) => m.find('text').attributes('y'))
    expect(ys[0]).not.toBe(ys[1])
  })

  it('기준선이 셋 이상 모여 있어도 라벨이 서로 다른 줄에 놓여 겹치지 않음', () => {
    const w = mount(HistogramChart, {
      props: {
        bins,
        markers: [
          { value: 13, label: '중앙값' },
          { value: 13.1, label: 'p90' },
          { value: 13.2, label: '이상치 기준' },
        ],
      },
    })
    const ys = w.findAll('[data-test=marker] text').map((t) => t.attributes('y'))
    expect(new Set(ys).size).toBe(3)
    // 줄이 늘면 라벨이 막대 칸 위로 내려오지 않도록 위쪽 여백도 같이 늘어난다
    const lastLabelY = Math.max(...ys.map(Number))
    const plotTop = Number(w.find('[data-test=marker] line').attributes('y1')) + 4
    expect(lastLabelY).toBeLessThan(plotTop)
  })

  it('멀리 떨어진 기준선은 같은 줄에 둠', () => {
    const w = mount(HistogramChart, {
      props: {
        bins,
        markers: [
          { value: 10.5, label: '중앙값' },
          { value: 15.5, label: 'p90' },
        ],
      },
    })
    const ys = w.findAll('[data-test=marker] text').map((t) => t.attributes('y'))
    expect(new Set(ys).size).toBe(1)
  })

  it('빈 데이터면 문구', () => {
    const w = mount(HistogramChart, { props: { bins: [] } })
    expect(w.text()).toContain('표시할 값이 없습니다')
  })
})

describe('HBarChart', () => {
  it('행마다 막대, 길이는 최댓값 기준, 값·note·title', () => {
    const w = mount(HBarChart, {
      props: {
        rows: [
          { label: 'S2-EQ1', value: 10, valueText: '10분', note: '누적 50%' },
          { label: 'M3-EQ1', value: 5, valueText: '5분', note: '누적 75%' },
        ],
      },
    })
    const rows = w
      .findAll('[data-test^=hbar-]')
      .filter((r) => r.attributes('data-test') !== 'hbar-chart')
    expect(rows).toHaveLength(2)
    const wOf = (r) => Number(r.find('path.seg').attributes('data-w'))
    expect(wOf(rows[0]) / wOf(rows[1])).toBeCloseTo(2, 5)
    expect(rows[0].find('text.val').text()).toBe('10분')
    expect(rows[1].find('text.note').text()).toBe('누적 75%')
    expect(rows[0].find('title').text()).toBe('S2-EQ1 10분 · 누적 50%')
    expect(w.find('svg').attributes('height')).toBe(String(2 * 26 + 4))
  })

  it('긴 라벨은 말줄임, title에는 전체', () => {
    const long = '아주아주아주아주아주아주아주아주아주아주 긴 라벨'
    const w = mount(HBarChart, { props: { rows: [{ label: long, value: 1 }] } })
    expect(w.find('text.lb').text().endsWith('…')).toBe(true)
    expect(w.find('title').text()).toContain(long)
  })

  it('빈 데이터면 문구', () => {
    const w = mount(HBarChart, { props: { rows: [{ label: 'a', value: 0 }] } })
    expect(w.text()).toContain('표시할 값이 없습니다')
  })
})
