import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import ChartFrame from '../ChartFrame.vue'
import HeatmapGrid from '../HeatmapGrid.vue'
import StackedHBar from '../StackedHBar.vue'
import LineChart from '../LineChart.vue'
import MeterList from '../MeterList.vue'
import ParetoChart from '../ParetoChart.vue'
import ColumnChart from '../ColumnChart.vue'

describe('ChartFrame', () => {
  const table = {
    head: ['공정', '대기'],
    rows: [
      ['M3', 9.2],
      ['M1', null],
    ],
    num: [1],
  }

  it('제목·설명을 보이고, 표 보기로 그림과 표를 바꾼다', async () => {
    const w = mount(ChartFrame, {
      props: { title: '대기 열지도', sub: '칸 = 평균 대기', table },
      slots: { default: '<p data-test="body">그림</p>' },
    })
    expect(w.get('h2').text()).toContain('대기 열지도')
    expect(w.get('[data-test=chart-sub]').text()).toBe('칸 = 평균 대기')
    expect(w.find('[data-test=body]').exists()).toBe(true)
    expect(w.find('[data-test=chart-table]').exists()).toBe(false)

    await w.get('[data-test=table-toggle]').trigger('click')
    expect(w.find('[data-test=body]').exists()).toBe(false)
    const rows = w.findAll('[data-test=chart-table] tbody tr')
    expect(rows).toHaveLength(2)
    expect(rows[0].text()).toContain('9.2')
    expect(rows[1].text()).toContain('-') // null은 '-'
    expect(w.get('[data-test=table-toggle]').text()).toBe('그림 보기')
    expect(w.get('[data-test=table-toggle]').attributes('aria-pressed')).toBe('true')

    await w.get('[data-test=table-toggle]').trigger('click')
    expect(w.find('[data-test=body]').exists()).toBe(true)
  })

  it('표를 안 주면 표 버튼을 숨긴다', () => {
    const w = mount(ChartFrame, { props: { title: '제목' } })
    expect(w.find('[data-test=table-toggle]').exists()).toBe(false)
  })
})

describe('HeatmapGrid', () => {
  const props = {
    cols: ['08시', '09시'],
    rows: [
      { label: 'M1', cells: [{ value: 0 }, { value: 1 }], extra: ['0.5'] },
      { label: 'M3', cells: [{ value: 9 }, { value: null }], extra: ['9.0'] },
    ],
    extraHeads: ['평균'],
    thresholds: [2, 4, 7, 11, 16],
    legend: ['0~1', '2~3', '4~6', '7~10', '11~15', '16 이상'],
    highlight: { row: 1, col: 0 },
    ariaLabel: '열지도 시험',
  }

  it('칸마다 값을 쓰고 값이 클수록 진한 색, 없는 칸은 비워 둔다', () => {
    const w = mount(HeatmapGrid, { props })
    const cells = w.findAll('[data-test=heat-cell]')
    expect(cells).toHaveLength(4)
    expect(cells.map((c) => c.text())).toEqual(['0', '1', '9', ''])
    expect(cells[0].attributes('style')).toContain('rgb(238, 245, 254)') // 가장 옅은 칸
    expect(cells[2].attributes('style')).toContain('rgb(85, 152, 231)') // 7~10 구간
    expect(cells[3].classes()).toContain('none')
    expect(w.findAll('[data-test=heat-extra]').map((c) => c.text())).toEqual(['0.5', '9.0'])
    expect(w.get('[role=img]').attributes('aria-label')).toBe('열지도 시험')
  })

  it('가장 큰 칸에 강조 테두리, 범례는 구간 글자로', () => {
    const w = mount(HeatmapGrid, { props })
    expect(w.findAll('[data-test=heat-cell]')[2].classes()).toContain('hl')
    expect(w.findAll('[data-test=heat-cell]')[0].classes()).not.toContain('hl')
    expect(w.get('[data-test=heat-legend]').text()).toContain('16 이상')
  })

  it('경계값이 적으면 고른 단계 색을 쓴다 (0·1·2 이상 세 칸)', () => {
    const w = mount(HeatmapGrid, {
      props: {
        cols: ['A'],
        rows: [
          { label: '카고', cells: [{ value: 0 }] },
          { label: '패신저', cells: [{ value: 2 }] },
        ],
        thresholds: [1, 2],
      },
    })
    const [a, b] = w.findAll('[data-test=heat-cell]')
    expect(a.attributes('style')).toContain('rgb(238, 245, 254)')
    expect(b.attributes('style')).toContain('rgb(16, 66, 129)') // 마지막 단계 = 가장 진한 색
  })

  it('행이 없으면 빈 안내', () => {
    const w = mount(HeatmapGrid, { props: { cols: ['A'], rows: [] } })
    expect(w.text()).toContain('표시할 값이 없습니다')
  })
})

describe('StackedHBar', () => {
  const series = [
    { name: '대기', color: '#2a78d6' },
    { name: '작업', color: '#c9c9c3' },
  ]

  it('길이는 가장 긴 합계 기준, 파랑·회색 순서로 쌓는다', () => {
    const w = mount(StackedHBar, {
      props: {
        series,
        unit: '분',
        rows: [
          { label: 'M3', parts: [10, 10] },
          { label: 'M1', parts: [5, 5] },
        ],
      },
    })
    const rows = w.findAll('[data-test=sbar-row]')
    expect(rows).toHaveLength(2)
    const segs = rows[0].findAll('[data-test=sbar-seg]')
    expect(segs[0].attributes('style')).toContain('width: 50%')
    expect(segs[1].attributes('style')).toContain('width: 50%')
    expect(rows[1].findAll('[data-test=sbar-seg]')[0].attributes('style')).toContain('width: 25%')
    expect(rows[0].text()).toContain('10 + 10')
    expect(rows[0].attributes('title')).toContain('대기 10분')
    expect(w.get('[data-test=sbar-legend]').text()).toContain('작업')
  })

  it('작업 시간이 없는 행(BF)은 두 번째 칸을 그리지 않는다', () => {
    const w = mount(StackedHBar, {
      props: {
        series,
        rows: [
          { label: 'BF', parts: [4, null], text: '4.0 + 0.0' },
          { label: 'M3', parts: [4, 4] },
        ],
      },
    })
    const bf = w.findAll('[data-test=sbar-row]')[0]
    expect(bf.findAll('[data-test=sbar-seg]')[1].attributes('style')).toContain('width: 0')
    expect(bf.text()).toContain('4.0 + 0.0')
  })

  it('값이 모두 0이면 빈 안내', () => {
    const w = mount(StackedHBar, { props: { series, rows: [{ label: 'A', parts: [0, 0] }] } })
    expect(w.text()).toContain('표시할 값이 없습니다')
  })
})

describe('LineChart', () => {
  const pts = (ys) => ys.map((y, i) => ({ x: i, y }))

  it('계열마다 선을 그리고 y가 null이면 선을 끊는다', () => {
    const w = mount(LineChart, {
      props: { series: [{ name: 'A', color: '#2a78d6', points: pts([1, 2, null, 4, 5]) }] },
    })
    expect(w.findAll('[data-test=line-0] polyline')).toHaveLength(2)
  })

  it('두 계열이면 범례, 점선·면 사이 칠하기', () => {
    const w = mount(LineChart, {
      props: {
        series: [
          { name: '누적 계획', color: '#a9a9a2', dashed: true, points: pts([0, 10, 20]) },
          { name: '누적 완료', color: '#2a78d6', points: pts([0, 8, 15]) },
        ],
        band: { upper: 0, lower: 1 },
      },
    })
    expect(w.get('[data-test=legend]').text()).toContain('누적 계획')
    expect(w.find('[data-test=line-band]').exists()).toBe(true)
    expect(w.get('[data-test=line-0] polyline').attributes('stroke-dasharray')).toBe('5 4')
  })

  it('한계를 넘은 구간만 굵게 그린다', () => {
    const w = mount(LineChart, {
      props: {
        series: [{ name: '대기열', color: '#2a78d6', points: pts([1, 4, 5, 2]) }],
        emphasis: { series: 0, above: 3 },
        refLines: [{ y: 3, label: '버퍼 한계 3대' }],
      },
    })
    expect(w.findAll('[data-test=line-strong]')).toHaveLength(1) // 4→5 구간만 (둘 다 한계 초과)
    expect(w.get('[data-test=line-ref]').text()).toContain('버퍼 한계 3대')
  })

  it('강조점과 글자를 그리고, 눈금은 기준선까지 늘린다', () => {
    const w = mount(LineChart, {
      props: {
        series: [{ name: 'A', color: '#2a78d6', points: pts([1, 2]) }],
        markers: [{ x: 1, y: 2, label: '최대 2대' }],
        refLines: [{ y: 20, label: '한계' }],
        xTicks: [{ x: 0, label: '08시' }],
      },
    })
    expect(w.get('[data-test=line-marker]').text()).toContain('최대 2대')
    expect(w.text()).toContain('08시')
    expect(w.text()).toContain('20') // 눈금이 20까지
  })

  it('값이 하나도 없으면 빈 안내', () => {
    const w = mount(LineChart, { props: { series: [{ name: 'A', points: pts([null, null]) }] } })
    expect(w.text()).toContain('표시할 값이 없습니다')
  })
})

describe('MeterList', () => {
  it('막대 길이 = 값 / max, 기준 눈금과 상태 글자', () => {
    const w = mount(MeterList, {
      props: {
        rows: [
          { label: 'M3', value: 96, valueText: '96%', chip: '주의', tone: 'warn', mark: 100 },
          { label: 'M1', value: 52, valueText: '52%' },
        ],
      },
    })
    const rows = w.findAll('[data-test=meter-row]')
    expect(rows[0].get('[data-test=meter-fill]').attributes('style')).toContain('width: 96%')
    expect(rows[0].get('[data-test=meter-chip]').text()).toBe('주의')
    expect(rows[0].get('[data-test=meter-mark]').attributes('style')).toContain('left: 100%')
    expect(rows[1].find('[data-test=meter-chip]').exists()).toBe(false)
    expect(rows[1].attributes('title')).toContain('52%')
  })

  it('max를 바꿔 쓰고(재고), 범위를 넘는 값은 끝에서 자른다, 표본이 적으면 연하게', () => {
    const w = mount(MeterList, {
      props: {
        max: 10,
        rows: [
          { label: 'S3', value: 2, valueText: '2 / 10', mark: 3 },
          { label: 'S1', value: 25, faint: true },
        ],
      },
    })
    const fills = w.findAll('[data-test=meter-fill]')
    expect(fills[0].attributes('style')).toContain('width: 20%')
    expect(w.get('[data-test=meter-mark]').attributes('style')).toContain('left: 30%')
    expect(fills[1].attributes('style')).toContain('width: 100%')
    expect(fills[1].classes()).toContain('faint')
  })

  it('행이 없으면 빈 안내', () => {
    expect(mount(MeterList, { props: { rows: [] } }).text()).toContain('표시할 값이 없습니다')
  })
})

describe('ParetoChart', () => {
  const rows = [
    { label: '갭·단차 초과', count: 4, pct: 50, cumPct: 50 },
    { label: '체결 불량', count: 3, pct: 37.5, cumPct: 87.5 },
    { label: '외관 결함', count: 1, pct: 12.5, cumPct: 100 },
  ]

  it('막대는 비중, 누적 점선은 같은 0~100% 눈금', () => {
    const w = mount(ParetoChart, { props: { rows } })
    expect(
      w.findAll('[data-test^=pareto-]').filter((x) => /pareto-\d/.test(x.attributes('data-test'))),
    ).toHaveLength(3)
    expect(w.get('[data-test=pareto-0] title').text()).toContain('4건')
    expect(w.get('[data-test=pareto-0] title').text()).toContain('누적 50%')
    // 눈금 100% 글자와 누적 선
    expect(w.text()).toContain('100%')
    expect(w.get('[data-test=pareto-cum]').attributes('points').split(' ')).toHaveLength(3)
    expect(w.get('[data-test=legend]').text()).toContain('누적 비중')
  })

  it('막대 높이는 비중에 비례', () => {
    const w = mount(ParetoChart, { props: { rows } })
    const h = (i) => Number(w.get(`[data-test=pareto-${i}] .barfill`).attributes('height'))
    expect(h(0) / h(2)).toBeCloseTo(4, 1)
  })

  it('항목이 없으면 빈 안내', () => {
    expect(mount(ParetoChart, { props: { rows: [] } }).text()).toContain('표시할 값이 없습니다')
  })
})

describe('ColumnChart 기준선', () => {
  const buckets = [
    { label: '08시', values: [10] },
    { label: '09시', values: [13] },
  ]

  it('시간당 계획 같은 기준선을 그리고 눈금을 그 값까지 늘린다', () => {
    const w = mount(ColumnChart, {
      props: {
        buckets,
        series: [{ name: '완료', color: '#2a78d6' }],
        refLine: { value: 20, label: '시간당 계획' },
        unit: '대',
      },
    })
    expect(w.get('[data-test=ref-line]').text()).toContain('시간당 계획 20')
    expect(w.text()).toContain('20') // 눈금 끝이 막대 최댓값(13)보다 위
  })

  it('기준선을 안 주면 그리지 않는다 (기존 동작)', () => {
    const w = mount(ColumnChart, {
      props: { buckets, series: [{ name: '완료', color: '#2a78d6' }] },
    })
    expect(w.find('[data-test=ref-line]').exists()).toBe(false)
  })
})

describe('차트 보강 (정수 눈금·행 색·호버 이름)', () => {
  it('intY면 건수 축에 0.5 같은 눈금을 쓰지 않는다', () => {
    const pts = [
      { x: 0, y: 0 },
      { x: 1, y: 1 },
    ]
    const frac = mount(LineChart, { props: { series: [{ name: 'A', points: pts }] } })
    expect(frac.text()).toContain('0.5')
    const w = mount(LineChart, { props: { series: [{ name: 'A', points: pts }], intY: true } })
    expect(w.text()).not.toContain('0.5')
    const col = mount(ColumnChart, {
      props: { buckets: [{ label: 'a', values: [1] }], intY: true },
    })
    expect(col.text()).not.toContain('0.5')
  })

  it('niceTicks: 최소 간격', async () => {
    const { niceTicks } = await import('../chartUtil')
    expect(niceTicks(1)).toContain(0.5) // 기본은 소수 눈금도 쓴다
    expect(niceTicks(1, 4, 1)).toEqual([0, 1])
    expect(niceTicks(0, 4, 1)).toEqual([0, 1])
    expect(niceTicks(40, 4, 1).at(-1)).toBe(40) // 큰 값은 그대로
  })

  it('MeterList: 행마다 색을 따로 줄 수 있다 (맥락 값은 회색)', () => {
    const w = mount(MeterList, {
      props: {
        rows: [
          { label: '계획', value: 50, color: 'rgb(201, 201, 195)' },
          { label: '완료', value: 20 },
        ],
      },
    })
    const f = w.findAll('[data-test=meter-fill]')
    expect(f[0].attributes('style')).toContain('background: rgb(201, 201, 195)')
    expect(f[1].attributes('style')).not.toContain('background')
  })

  it('LineChart: 오른쪽 끝 강조점 글자는 잘리지 않게 끝맞춤', () => {
    const w = mount(LineChart, {
      props: {
        series: [
          {
            name: 'A',
            points: [
              { x: 0, y: 1 },
              { x: 1, y: 2 },
            ],
          },
        ],
        markers: [{ x: 1, y: 2, label: '최대 2대' }],
      },
    })
    expect(w.get('[data-test=line-marker] text').attributes('text-anchor')).toBe('end')
  })

  it('ParetoChart: 이름은 호버에, 아래 글자는 짧은 코드', () => {
    const w = mount(ParetoChart, {
      props: { rows: [{ label: 'NG05', name: '갭·단차 초과', count: 4, pct: 100, cumPct: 100 }] },
    })
    expect(w.get('[data-test=pareto-0] title').text()).toContain('NG05 갭·단차 초과 4건')
    expect(w.get('[data-test=pareto-0] .xl').text()).toBe('NG05')
  })

  it('HeatmapGrid: 열이 적어도 칸을 끝없이 키우지 않는다', () => {
    const w = mount(HeatmapGrid, {
      props: { cols: ['A'], rows: [{ label: 'x', cells: [{ value: 1 }] }], thresholds: [1] },
    })
    expect(w.get('.hm').attributes('style')).toContain('minmax(0, 120px)')
  })
})
