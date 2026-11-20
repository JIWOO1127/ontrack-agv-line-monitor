import { describe, expect, it } from 'vitest'
import { nextTick, reactive } from 'vue'
import { useControlLocale } from '@/domain/controlLocale'
import { mountBfCard, openBfAlert } from '../bfCard'

const risk = (o = {}) => ({
  id: 'R1',
  kind: 'LINE_STOP_RISK',
  level: 'CRITICAL',
  state: 'OPEN',
  marginSec: -20,
  marginState: 'NUMBER',
  causes: ['차체 AGV 부족 (AGV-B02 충전 중)'],
  suggestions: ['S4(유연 셀) 대체 투입'],
  ...o,
})
const bf = (el) => el.querySelector('[data-test="bf-risk"]')

describe('mountBfCard (3D BF 이름표 위의 위험 카드)', () => {
  it('스토어의 경보·구역·작업으로 카드를 그리고, 값이 바뀌면 따라 바뀐다', async () => {
    const store = reactive({
      alerts: {},
      zones: { BF: { zoneId: 'BF', bufferUsed: 1, bufferCapacity: 2 } },
      tasks: {},
    })
    const el = document.createElement('div')
    const unmount = mountBfCard(el, store)
    expect(bf(el).dataset.state).toBe('normal')
    expect(el.querySelector('[data-test="bf-occupancy"]').textContent).toBe('1/2칸')

    store.alerts = { R1: risk() }
    await nextTick()
    expect(bf(el).dataset.state).toBe('critical')
    expect(el.querySelector('[data-test="bf-margin"]').textContent).toBe('−0:20')

    store.alerts = { R1: risk({ state: 'ACKED' }) }
    await nextTick()
    expect(bf(el).dataset.state).toBe('acked') // 확인함 뒤에도 위험이 이어지면 카드가 남는다

    store.alerts = { R1: risk({ state: 'CLEARED' }) }
    await nextTick()
    expect(bf(el).dataset.state).toBe('cleared')

    unmount()
    expect(bf(el)).toBeNull()
  })

  it('BF 구역 값이 아직 없어도 그린다(점유는 값 없음)', () => {
    const el = document.createElement('div')
    const unmount = mountBfCard(el, reactive({ alerts: {}, zones: {}, tasks: {} }))
    expect(bf(el)).not.toBeNull()
    expect(el.querySelector('[data-test="bf-occupancy"]').textContent).toBe('—')
    unmount()
  })

  it('언어를 바꾸면 카드 글자도 바뀐다', async () => {
    const { setLanguage } = useControlLocale()
    const el = document.createElement('div')
    const unmount = mountBfCard(el, reactive({ alerts: { R1: risk() }, zones: {}, tasks: {} }))
    try {
      await setLanguage('en', { translate: false })
      await nextTick()
      expect(el.querySelector('[data-test="bf-state"]').textContent).toBe(
        'Stop risk · action required',
      )
    } finally {
      await setLanguage('ko', { translate: false })
      unmount()
    }
  })
})

describe('openBfAlert (BF 카드를 눌렀을 때)', () => {
  it('BF 위험 경보가 있으면 그 경보를 서랍에서 보여 달라고 스토어에 알린다', () => {
    const calls = []
    const store = reactive({
      alerts: { R1: risk() },
      zones: {},
      tasks: {},
      focusAlert: (id) => calls.push(id),
    })
    openBfAlert(store)
    expect(calls).toEqual(['R1'])
  })

  it('해소된 경보도 그 경보를 가리킨다', () => {
    const calls = []
    openBfAlert({
      alerts: { R1: risk({ state: 'CLEARED' }) },
      zones: {},
      tasks: {},
      focusAlert: (id) => calls.push(id),
    })
    expect(calls).toEqual(['R1'])
  })

  it('경보가 없으면 id 없이 알린다(서랍만 열림)', () => {
    const calls = []
    openBfAlert({ alerts: {}, zones: {}, tasks: {}, focusAlert: (id) => calls.push(id) })
    expect(calls).toEqual([null])
  })
})
