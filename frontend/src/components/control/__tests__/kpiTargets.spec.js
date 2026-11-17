import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import { kpiTargets } from '../kpiTargets'
import KpiPanel from '../KpiPanel.vue'

const settings = { agvTargetUtil: 0.8 }

describe('kpiTargets', () => {
  it('AGV 가동률이 운영 기준 목표를 넘거나 통신 끊김이면 주의', () => {
    expect(kpiTargets({ agvBusy: 4, agvTotal: 6, agvLost: 0 }, settings).agv).toEqual({
      target: '가동률 ≤ 80% (운영 기준)',
      util: 67,
      tone: 'ok',
    })
    expect(kpiTargets({ agvBusy: 6, agvTotal: 6, agvLost: 0 }, settings).agv.tone).toBe('warning')
    expect(kpiTargets({ agvBusy: 1, agvTotal: 6, agvLost: 1 }, settings).agv.tone).toBe('warning')
  })
  it('기준이 없으면 목표 null, 값이 없으면 판단 안 함', () => {
    const t = kpiTargets({ agvBusy: 1, agvTotal: 6 }, null)
    expect(t.agv.target).toBeNull()
    expect(kpiTargets({}, settings).agv.tone).toBeNull()
    expect(kpiTargets(null, null).equip.tone).toBeNull()
  })
  it('설비: 고장 있으면 주의, 완료: 계획 대수가 목표', () => {
    expect(kpiTargets({ equipKnown: 5, equipDown: 1 }).equip.tone).toBe('warning')
    expect(kpiTargets({ equipKnown: 5, equipDown: 0 }).equip.tone).toBe('ok')
    expect(kpiTargets({ planTotal: 14 }).done.target).toBe('계획 14대')
  })
})

describe('KpiPanel 목표·상태', () => {
  it('카드에 정상/주의와 목표 줄', () => {
    const kpi = { agvBusy: 6, agvTotal: 6, agvLost: 0, equipKnown: 3, equipDown: 1, planTotal: 14 }
    const w = mount(KpiPanel, { props: { kpi, settings } })
    expect(w.get('[data-test="tone-agv"]').text()).toBe('주의')
    expect(w.get('[data-test="goal-agv"]').text()).toContain('80%')
    expect(w.get('[data-test="tone-equip"]').text()).toBe('주의')
    expect(w.get('[data-test="goal-done"]').text()).toContain('계획 14대')
    expect(w.find('[data-test="tone-wip"]').exists()).toBe(false)
  })
})
