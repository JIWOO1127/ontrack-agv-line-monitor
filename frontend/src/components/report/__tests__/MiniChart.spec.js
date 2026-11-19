import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import MiniChart from '../MiniChart.vue'

describe('MiniChart (요약 칸 미니 차트)', () => {
  it('bars: 값에 비례한 높이, 강조, 마우스 올리면 값', () => {
    const w = mount(MiniChart, {
      props: {
        kind: 'bars',
        items: [
          { label: '09:00', value: 2 },
          { label: '10:00', value: 4 },
          { label: '11:00', value: 0 },
        ],
        unit: '건',
        highlight: 1,
      },
    })
    const rects = w.findAll('rect')
    expect(rects).toHaveLength(3)
    expect(Number(rects[1].attributes('height'))).toBeGreaterThan(
      Number(rects[0].attributes('height')),
    )
    expect(Number(rects[2].attributes('height'))).toBe(0)
    expect(rects[1].classes()).toContain('on')
    expect(rects[0].find('title').text()).toBe('09:00 2건')
  })

  it('bars: 모두 0이면 없음', () => {
    const w = mount(MiniChart, { props: { kind: 'bars', items: [{ label: 'a', value: 0 }] } })
    expect(w.get('[data-test=mini-empty]').text()).toBe('없음')
  })

  it('box: 다섯 수를 한 줄에, 없으면 표본 부족', () => {
    const box = { min: 10, q1: 20, median: 30, q3: 40, max: 50 }
    const w = mount(MiniChart, { props: { kind: 'box', box, unit: '초' } })
    const med = Number(w.get('.med').attributes('x1'))
    const q1 = Number(w.get('.box').attributes('x'))
    expect(med).toBeGreaterThan(q1)
    expect(w.get('title').text()).toContain('중앙값 30')
    const none = mount(MiniChart, { props: { kind: 'box', box: null } })
    expect(none.get('[data-test=mini-empty]').text()).toBe('표본 부족')
  })

  it('stack: 비율대로 나누고 0인 칸은 빼며, 합이 0이면 없음', () => {
    const w = mount(MiniChart, {
      props: {
        kind: 'stack',
        items: [
          { label: '미확인', value: 3, color: 'red' },
          { label: '확인함', value: 1, color: 'gray' },
          { label: '없음', value: 0, color: 'blue' },
        ],
        unit: '건',
      },
    })
    const rects = w.findAll('rect')
    expect(rects).toHaveLength(2)
    expect(Number(rects[0].attributes('width'))).toBeGreaterThan(
      Number(rects[1].attributes('width')) * 2,
    )
    expect(rects[0].find('title').text()).toBe('미확인 3건')
    const zero = mount(MiniChart, {
      props: { kind: 'stack', items: [{ label: 'a', value: 0, color: 'x' }] },
    })
    expect(zero.find('[data-test=mini-empty]').exists()).toBe(true)
  })
})
