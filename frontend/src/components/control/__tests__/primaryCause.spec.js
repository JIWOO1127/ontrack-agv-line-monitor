import { afterEach, describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import { useControlLocale } from '@/domain/controlLocale'
import LineStopRiskCard from '../LineStopRiskCard.vue'

const { setLanguage } = useControlLocale()
afterEach(() => setLanguage('ko'))

// T3-101: 정지 위험 카드에서 결정 원인 줄을 맨 위에 굵게, 나머지는 흐리게. worst 가 있으면 가장 위험했던 순간 한 줄
const risk = (o = {}) => ({
  id: 'R1',
  kind: 'LINE_STOP_RISK',
  level: 'CRITICAL',
  state: 'OPEN',
  title: '',
  target: 'BF',
  openedAt: 1,
  updatedAt: 2,
  marginSec: -36,
  causes: ['BF 맨 앞 차의 목적 셀 S2 작업 중', '쉬는 차체 AGV 없음'],
  causeNoteCodes: ['CELL_FULL', 'BODY_AGV_SHORTAGE'],
  suggestions: [],
  ackedBy: null,
  ackedAt: null,
  ...o,
})
const withCalc = (calc, o = {}) => risk({ calc: { taktS: 124, ...calc }, ...o })
const causeItems = (w) => w.findAll('.rc-list li')

describe('결정 원인 강조', () => {
  it('결정 원인 줄이 맨 위·굵게, "결정 원인" 표시. 나머지는 흐리게', () => {
    const w = mount(LineStopRiskCard, {
      props: { alert: withCalc({ primaryCause: 'AGV_SHORTAGE' }) },
    })
    const items = causeItems(w)
    expect(items).toHaveLength(2)
    const top = w.get('[data-test="primary-cause"]')
    expect(top.element).toBe(items[0].element)
    expect(top.text()).toContain('결정 원인')
    expect(top.text()).toContain('차체 AGV 부족')
    expect(top.text()).toContain('쉬는 차체 AGV 없음')
    expect(top.find('b').exists()).toBe(true)
    expect(items[1].text()).toContain('S2 작업 중')
    expect(items[1].classes()).toContain('is-dim')
    expect(top.classes()).not.toContain('is-dim')
  })

  it('AGV 쪽 결정 원인은 같은 줄에 연결돼도 멈춤·끊김·부족을 구분해서 보인다', () => {
    const text = (pc) =>
      mount(LineStopRiskCard, { props: { alert: withCalc({ primaryCause: pc }) } })
        .get('[data-test="primary-cause"]')
        .text()
    expect(text('AGV_STALLED')).toContain('AGV 진행 없음')
    expect(text('AGV_COMM_LOST')).toContain('AGV 통신 끊김')
    expect(text('AGV_SHORTAGE')).toContain('차체 AGV 부족')
    expect(text('AGV_STALLED')).toContain('쉬는 차체 AGV 없음')
  })

  it('결정 원인 줄이 원인 목록에 없으면 이름만 맨 위에, 나머지 줄은 흐리게', () => {
    const w = mount(LineStopRiskCard, {
      props: { alert: withCalc({ primaryCause: 'CELL_FAULT' }) },
    })
    const items = causeItems(w)
    expect(items).toHaveLength(3)
    expect(items[0].text()).toContain('셀 고장')
    expect(items.slice(1).every((li) => li.classes().includes('is-dim'))).toBe(true)
  })

  it.each([
    ['calc 없음(옛 경보)', risk()],
    ['primary_cause null', withCalc({ primaryCause: null })],
    ['모르는 값', withCalc({ primaryCause: 'NEW_CAUSE' })],
  ])('%s → 기존처럼(원래 순서, 강조·흐림 없음)', (_, alert) => {
    const w = mount(LineStopRiskCard, { props: { alert } })
    expect(w.find('[data-test="primary-cause"]').exists()).toBe(false)
    expect(w.text()).not.toContain('결정 원인')
    const items = causeItems(w)
    expect(items.map((li) => li.text())).toEqual([
      'BF 맨 앞 차의 목적 셀 S2 작업 중',
      '쉬는 차체 AGV 없음',
    ])
    expect(w.findAll('.is-dim')).toHaveLength(0)
  })
})

describe('가장 위험했던 순간 (calc.worst)', () => {
  const at = Date.parse('2026-11-16T18:02:30+09:00')

  it('worst 있음 → "가장 위험했던 순간: 여유 N초 (시각)"', () => {
    const w = mount(LineStopRiskCard, {
      props: { alert: withCalc({ worst: { marginS: -40, primaryCause: 'AGV_SHORTAGE', at } }) },
    })
    expect(w.get('[data-test="worst"]').text()).toBe('가장 위험했던 순간: 여유 −40초 (18:02:30)')
  })

  it('worst 여유 null 은 비움 불가, 0·양수는 그대로', () => {
    const t = (marginS) =>
      mount(LineStopRiskCard, { props: { alert: withCalc({ worst: { marginS, at } }) } })
        .get('[data-test="worst"]')
        .text()
    expect(t(null)).toBe('가장 위험했던 순간: 비움 불가 (18:02:30)')
    expect(t(0)).toBe('가장 위험했던 순간: 여유 0초 (18:02:30)')
    expect(t(12)).toBe('가장 위험했던 순간: 여유 12초 (18:02:30)')
  })

  it('worst 없음(옛 경보·판단 불가만) → 그 줄이 없다', () => {
    for (const alert of [risk(), withCalc({ worst: null })]) {
      const w = mount(LineStopRiskCard, { props: { alert } })
      expect(w.find('[data-test="worst"]').exists()).toBe(false)
    }
  })
})

describe('번역', () => {
  it('영어 화면: 결정 원인 이름·가장 위험했던 순간도 번역된다', async () => {
    await setLanguage('en')
    const w = mount(LineStopRiskCard, {
      props: {
        alert: withCalc({
          primaryCause: 'AGV_COMM_LOST',
          worst: { marginS: -40, at: Date.parse('2026-11-16T18:02:30+09:00') },
        }),
      },
    })
    expect(w.get('[data-test="primary-cause"]').text()).toContain('Deciding cause')
    expect(w.get('[data-test="primary-cause"]').text()).toContain('AGV comm lost')
    expect(w.get('[data-test="worst"]').text()).toBe('Most critical moment: Margin −40s (18:02:30)')
  })
})
