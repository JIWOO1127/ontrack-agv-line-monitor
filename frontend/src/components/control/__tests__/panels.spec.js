import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import WorkPanel from '../WorkPanel.vue'
import KpiPanel from '../KpiPanel.vue'
import { kpis } from '../summary'

const att = (o) => ({
  round: 1,
  arrivedAt: null,
  startedAt: null,
  endedAt: null,
  result: null,
  ngCode: null,
  ...o,
})
const vehicles = {
  A: {
    bodyNo: 'PV5-261116-0001',
    spec: 'CARGO',
    status: 'IN_PROGRESS',
    createdAt: 1,
    steps: [
      {
        seq: 8,
        stepId: 'S2',
        label: '셀',
        attempts: [
          att({ startedAt: 1, endedAt: 2, result: 'NG' }),
          att({ round: 2, startedAt: 3 }),
        ],
      },
    ],
  },
  B: { bodyNo: 'PV5-261116-0002', spec: 'WAV', status: 'DONE', createdAt: 0, steps: [] },
}
const tasks = {
  T1: {
    taskId: 'T1',
    type: 'BODY_TRANSFER',
    status: 'TO_PICKUP',
    agvId: 'AGV-B01',
    fromStation: 'ST-BF-OUT',
    toStation: 'ST-S2-N',
    etaS: 30,
  },
  T2: { taskId: 'T2', type: 'KIT_SUPPLY', status: 'PLANNED', agvId: null },
}

describe('WorkPanel', () => {
  it('재공 차량: 지금 단계와 재작업 회수, 누르면 차량 선택', async () => {
    const w = mount(WorkPanel, { props: { vehicles, tasks, plans: [] } })
    const rows = w.findAll('[data-test="wip-row"]')
    expect(rows).toHaveLength(1)
    expect(rows[0].text()).toContain('S2')
    expect(rows[0].text()).toContain('재작업 1회')
    await rows[0].trigger('click')
    expect(w.emitted('select')).toEqual([['vehicle', 'PV5-261116-0001']])
    expect(w.get('[data-test="plan-progress"]').text()).toContain('발행된 계획 없음')
  })
  it('작업 탭: 진행·대기, 진행 줄을 누르면 AGV 선택', async () => {
    const w = mount(WorkPanel, {
      props: {
        vehicles: {},
        tasks,
        plans: [{ status: 'RELEASED', total: 10, released: 5, done: 2 }],
      },
    })
    expect(w.get('[data-test="plan-progress"]').text()).toContain('완료 2/10')
    await w.findAll('[role="tab"]')[1].trigger('click')
    expect(w.findAll('[data-test="task-active"]')).toHaveLength(1)
    expect(w.findAll('[data-test="task-waiting"]')).toHaveLength(1)
    await w.get('[data-test="task-active"]').trigger('click')
    expect(w.emitted('select')).toEqual([['agv', 'AGV-B01']])
  })
  it('서버가 계획 진행률을 안 보내면 null 대신 —', () => {
    const w = mount(WorkPanel, {
      props: { plans: [{ status: 'RELEASED', total: 14, released: null, done: null }] },
    })
    const text = w.get('[data-test="plan-progress"]').text()
    expect(text).toContain('완료 —/14')
    expect(text).toContain('투입 —')
    expect(text).not.toContain('null')
  })
  it('계획을 아직 못 받았거나 오류', () => {
    expect(mount(WorkPanel, { props: { plans: null } }).text()).toContain('불러오는 중')
    expect(mount(WorkPanel, { props: { plans: null, planError: '못 읽음' } }).text()).toContain(
      '못 읽음',
    )
  })
})

describe('WorkPanel 작업 탭 FMS 필드', () => {
  it('막힘 이유와 운반 구간을 보인다', async () => {
    const w = mount(WorkPanel, {
      props: {
        plans: [],
        tasks: {
          a: {
            taskId: 'T-A',
            type: 'BODY_TRANSFER',
            status: 'BLOCKED',
            agvId: 'AGV-B01',
            blockCause: '목적 셀 고장',
            updatedAt: 1,
          },
          b: {
            taskId: 'T-B',
            type: 'BODY_TRANSFER',
            status: 'PLANNED',
            agvId: null,
            leg: 2,
            updatedAt: 2,
          },
        },
      },
    })
    await w.findAll('[role="tab"]')[1].trigger('click')
    expect(w.get('[data-test="task-active"] [data-test="block-cause"]').text()).toBe('목적 셀 고장')
    expect(w.get('[data-test="task-waiting"]').text()).toContain('셀 → 검사')
  })
})

describe('KpiPanel', () => {
  it('계산 못 하는 값은 —', () => {
    const w = mount(KpiPanel, { props: { kpi: kpis({}) } })
    expect(w.get('[data-test="kpi-wip"]').text()).toContain('—')
    expect(w.get('[data-test="kpi-equip"]').text()).toContain('—')
  })
  it('완료/계획·재공·가동', () => {
    const k = kpis({
      vehicles,
      equipments: { e: { state: 'RUN' } },
      plans: [{ status: 'RELEASED', total: 8, done: 3 }],
    })
    const w = mount(KpiPanel, { props: { kpi: k } })
    expect(w.get('[data-test="kpi-done"]').text()).toMatch(/3\s*\/\s*8/)
    expect(w.get('[data-test="kpi-wip"]').text()).toContain('1')
    expect(w.get('[data-test="kpi-equip"]').text()).toContain('100%')
  })
})
