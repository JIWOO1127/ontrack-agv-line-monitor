import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import AlertPanel from '../AlertPanel.vue'

// 3D BF 카드를 누르면 서랍이 그 경보로 이동한다: 접힌 묶음이면 펼치고, 카드로 스크롤하고, 잠깐 강조한다
const alert = (id, o = {}) => ({
  id,
  kind: 'EQUIP_FAULT',
  level: 'CRITICAL',
  state: 'OPEN',
  target: `S${id}`,
  title: `고장 ${id}`,
  openedAt: 1,
  updatedAt: 1,
  causes: [],
  suggestions: [],
  ...o,
})
const risk = (o = {}) => alert('R1', { kind: 'LINE_STOP_RISK', title: '메인 라인 정지 위험', ...o })
const mountPanel = (alerts) => mount(AlertPanel, { props: { alerts }, attachTo: document.body })
const card = (w, id) => w.find(`[data-alert-id="${id}"]`)

let scrolled
beforeEach(() => {
  vi.useFakeTimers()
  scrolled = []
  Element.prototype.scrollIntoView = function () {
    scrolled.push(this.getAttribute('data-alert-id'))
  }
})
afterEach(() => {
  vi.useRealTimers()
  delete Element.prototype.scrollIntoView
})

describe('AlertPanel focus (경보 보기 신호)', () => {
  it('정지 위험 카드로 스크롤하고 잠깐 강조한다', async () => {
    const w = mountPanel([risk(), alert('A1', { level: 'WARNING' })])
    expect(card(w, 'R1').exists()).toBe(true)
    expect(card(w, 'R1').classes()).not.toContain('is-focused')
    await w.setProps({ focus: { seq: 1, id: 'R1' } })
    await flushPromises()
    expect(scrolled).toEqual(['R1'])
    expect(card(w, 'R1').classes()).toContain('is-focused')
    vi.advanceTimersByTime(2000)
    await flushPromises()
    expect(card(w, 'R1').classes()).not.toContain('is-focused') // 강조는 잠깐만
    w.unmount()
  })

  it('접힌 묶음 안의 경보면 묶음을 펼치고 그 카드로 간다', async () => {
    const w = mountPanel([alert('E1'), alert('E2'), alert('E3')]) // 같은 종류 3개 → 한 줄로 묶임
    expect(card(w, 'E2').exists()).toBe(false)
    await w.setProps({ focus: { seq: 1, id: 'E2' } })
    await flushPromises()
    expect(card(w, 'E2').exists()).toBe(true)
    expect(scrolled).toEqual(['E2'])
    w.unmount()
  })

  it('같은 경보를 또 눌러도(번호가 올라가면) 다시 이동한다', async () => {
    const w = mountPanel([risk()])
    await w.setProps({ focus: { seq: 1, id: 'R1' } })
    await flushPromises()
    await w.setProps({ focus: { seq: 2, id: 'R1' } })
    await flushPromises()
    expect(scrolled).toEqual(['R1', 'R1'])
    w.unmount()
  })

  it('id가 없거나 목록에 없는 경보면 아무것도 하지 않는다(서랍만 열린 상태)', async () => {
    const w = mountPanel([risk()])
    await w.setProps({ focus: { seq: 1, id: null } })
    await w.setProps({ focus: { seq: 2, id: 'NONE' } })
    await flushPromises()
    expect(scrolled).toEqual([])
    expect(w.findAll('.is-focused')).toHaveLength(0)
    w.unmount()
  })

  // 3D AGV 이름표에서 온 신호: 서버 경보가 없는 AGV 이상(AGV 오류)은 agv-<AGV id>, 정지 위험의 원인으로 묶인 진행 없음은 그 경보 id
  it('경보 없는 AGV 이상 카드(agv-AGV id)로 이동한다', async () => {
    const agvs = {
      'AGV-B01': {
        agvId: 'AGV-B01',
        kind: 'BODY',
        comm: 'OK',
        loads: [],
        errors: [{ code: 'actionError', text: '하역 대상이 다름' }],
      },
    }
    const w = mount(AlertPanel, { props: { alerts: [], agvs }, attachTo: document.body })
    expect(card(w, 'agv-AGV-B01').exists()).toBe(true)
    await w.setProps({ focus: { seq: 1, id: 'agv-AGV-B01' } })
    await flushPromises()
    expect(scrolled).toEqual(['agv-AGV-B01'])
    expect(card(w, 'agv-AGV-B01').classes()).toContain('is-focused')
    w.unmount()
  })

  it('정지 위험의 원인으로 묶인 진행 없음 경보 id면 그 카드 안의 원인 줄로 가고 카드를 강조한다', async () => {
    const stall = alert('ST1', {
      kind: 'AGV_STALLED',
      target: 'AGV-B01',
      targetKind: 'AGV',
      title: 'AGV 진행 없음',
    })
    const w = mountPanel([risk({ causeCodes: ['AGV_STALLED'] }), stall])
    expect(w.find('[data-alert-id="ST1"]').exists()).toBe(true)
    await w.setProps({ focus: { seq: 1, id: 'ST1' } })
    await flushPromises()
    expect(scrolled).toEqual(['ST1'])
    expect(card(w, 'R1').classes()).toContain('is-focused')
    w.unmount()
  })
})
