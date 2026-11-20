import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import EquipStatusList from '../EquipStatusList.vue'

const layout = {
  ZONES: [{ id: 'S1', name: '패신저 셀', zoneType: '셀' }],
  EQUIPMENT_UNITS: [{ id: 'S1-EQ1', zoneId: 'S1', name: '시트 투입 로봇', slot: 0 }],
  OTHER_DEVICES: [{ id: 'Q-CV1', name: '검사 라인 컨베이어', zoneId: 'Q1~Q3', dataSource: '실물' }],
}

describe('EquipStatusList 실물 설비 묶음', () => {
  it('마지막에 상태·수신 시각이 보이고, 누르면 설비 카드를 연다', async () => {
    const w = mount(EquipStatusList, {
      props: {
        layout,
        equipments: {
          'Q-CV1': {
            equipId: 'Q-CV1',
            state: 'RUN',
            comm: 'OK',
            updatedAt: Date.UTC(2026, 10, 16, 1, 2, 3),
          },
        },
      },
    })
    const rows = w.findAll('[data-test="device-row"]')
    expect(rows).toHaveLength(1)
    expect(rows[0].text()).toContain('Q-CV1')
    expect(rows[0].text()).toContain('가동')
    expect(rows[0].text()).toContain('10:02:03')
    await rows[0].trigger('click')
    expect(w.emitted('select')).toEqual([['equipment', 'Q-CV1']])
  })
  it('받은 적 없으면 "—"로, 시각은 비운다', () => {
    const w = mount(EquipStatusList, { props: { layout, equipments: {} } })
    const r = w.get('[data-test="device-row"]')
    expect(r.text()).toContain('—')
    expect(r.text()).not.toMatch(/\d\d:\d\d:\d\d/)
  })
  it('통신 감시 제외 설비는 제외 문구를 표시하고 시각은 비운다', () => {
    const w = mount(EquipStatusList, {
      props: {
        layout,
        equipments: {
          'Q-CV1': {
            equipId: 'Q-CV1',
            state: 'UNKNOWN',
            comm: 'NOT_MONITORED',
            updatedAt: Date.UTC(2026, 10, 16, 1, 2, 3),
          },
        },
      },
    })
    const r = w.get('[data-test="device-row"]')
    expect(r.text()).toContain('통신 감시 제외')
    expect(r.text()).not.toMatch(/\d\d:\d\d:\d\d/)
  })
})
