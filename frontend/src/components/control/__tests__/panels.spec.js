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
    await w.get('[data-test="tab-vehicles"]').trigger('click')
    const rows = w.findAll('[data-test="wip-row"]')
    expect(rows).toHaveLength(1)
    expect(rows[0].text()).toContain('S2')
    expect(rows[0].text()).toContain('재작업 1회')
    await rows[0].trigger('click')
    expect(w.emitted('select')).toEqual([['vehicle', 'PV5-261116-0001']])
    expect(w.get('[data-test="plan-progress"]').text()).toContain('발행된 계획 없음')
  })
  it('작업 탭(처음 탭): 요약, 진행 중·대기 필터, 진행 줄을 누르면 AGV 선택', async () => {
    const w = mount(WorkPanel, {
      props: {
        vehicles: {},
        tasks,
        plans: [{ status: 'RELEASED', total: 10, released: 5, done: 2 }],
        layout: { STATIONS: { 'ST-S2-N': { name: 'S2 북쪽 차체 도킹' } } },
      },
    })
    expect(w.get('[data-test="plan-progress"]').text()).toContain('완료 2/10')
    expect(w.get('[data-test="task-summary"]').text()).toContain('진행 1')
    expect(w.get('[data-test="task-summary"]').text()).toContain('대기 1')
    const active = w.findAll('[data-test="task-active"]')
    expect(active).toHaveLength(1)
    expect(active[0].text()).toContain('S2 북쪽 차체 도킹')
    // 픽업 이동 = 단계 2/5
    expect(active[0].findAll('[data-test="legbar"] i.on')).toHaveLength(2)
    await active[0].trigger('click')
    expect(w.emitted('select')).toEqual([['agv', 'AGV-B01']])
    await w.get('[data-test="filter-waiting"]').trigger('click')
    expect(w.findAll('[data-test="task-waiting"]')).toHaveLength(1)
    expect(w.get('[data-test="task-waiting"]').text()).toContain('AGV 배정 전')
  })
  it('최근 완료: 30분 안에 끝난 작업만, 새것이 위', async () => {
    const now = Date.now()
    const w = mount(WorkPanel, {
      props: {
        plans: [],
        tasks: {
          a: { taskId: 'OLD', status: 'COMPLETED', agvId: 'AGV-B01', updatedAt: now - 40 * 60_000 },
          b: { taskId: 'NEW', status: 'COMPLETED', agvId: 'AGV-B02', updatedAt: now - 60_000 },
          c: { taskId: 'MID', status: 'CANCELLED', agvId: 'AGV-B03', updatedAt: now - 5 * 60_000 },
        },
      },
    })
    await w.get('[data-test="filter-recent"]').trigger('click')
    const rows = w.findAll('[data-test="task-recent"]')
    expect(rows.map((r) => r.get('.tid').text())).toEqual(['NEW', 'MID'])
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

describe('WorkPanel AGV·설비 탭', () => {
  const layout = {
    AGV_FLEET: [{ id: 'AGV-B01', kind: 'BODY', batteryLow: 25 }],
    ZONES: [{ id: 'S2', name: '카고 셀', zoneType: '셀' }],
    EQUIPMENT_UNITS: [{ id: 'S2-EQ1', zoneId: 'S2', name: '체결 로봇' }],
  }
  const props = {
    plans: [],
    layout,
    agvs: { 'AGV-B01': { agvId: 'AGV-B01', kind: 'BODY', comm: 'OK', batteryPct: 18, errors: [] } },
    equipments: { 'S2-EQ1': { equipId: 'S2-EQ1', state: 'DOWN', comm: 'OK' } },
    vehicles: {
      a: { bodyNo: 'PV5-261116-0003', status: 'IN_PROGRESS', currentZone: 'S2', steps: [] },
    },
  }
  it('AGV 탭: 가용 대수, 배터리 주의, 줄을 누르면 AGV 선택', async () => {
    const w = mount(WorkPanel, { props })
    expect(w.get('[data-test="tab-agvs"]').text()).toContain('1/1')
    await w.get('[data-test="tab-agvs"]').trigger('click')
    expect(w.get('[data-test="fleet-summary"]').text()).toContain('기준정보 1대')
    expect(w.get('[data-test="fleet-battery"]').classes()).toContain('is-warning')
    await w.get('[data-test="fleet-row"]').trigger('click')
    expect(w.emitted('select')).toEqual([['agv', 'AGV-B01']])
  })
  it('설비 탭: 구역별 설비 상태·차량, 설비·구역 선택', async () => {
    const w = mount(WorkPanel, { props })
    await w.get('[data-test="tab-equipments"]').trigger('click')
    const zone = w.get('[data-test="equip-zone"]')
    expect(zone.text()).toContain('카고 셀')
    expect(zone.text()).toContain('0003')
    expect(w.get('[data-test="equip-state"]').text()).toBe('고장')
    await w.get('[data-test="equip-unit"]').trigger('click')
    await w.get('.zone-head').trigger('click')
    expect(w.emitted('select')).toEqual([
      ['equipment', 'S2-EQ1'],
      ['zone', 'S2'],
    ])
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
    expect(w.get('[data-test="task-active"] [data-test="block-cause"]').text()).toBe('목적 셀 고장')
    expect(w.get('[data-test="task-summary"]').text()).toContain('막힘 1')
    await w.get('[data-test="filter-waiting"]').trigger('click')
    expect(w.get('[data-test="task-waiting"]').text()).toContain('셀 → 검사')
  })
})

describe('WorkPanel 작업 탭 설비·라인 작업', () => {
  const layout = {
    ZONES: [{ id: 'S2', name: '카고 셀', zoneType: '셀' }],
    EQUIPMENT_UNITS: [{ id: 'S2-EQ1', zoneId: 'S2', name: '체결 로봇', slot: 0 }],
  }
  const onLine = {
    A: { ...vehicles.A, currentZone: 'S2' },
    B: vehicles.B,
  }
  it('진행 중 목록 아래에 구역별로 보이고, 구역·차량을 누르면 선택한다', async () => {
    const w = mount(WorkPanel, {
      props: { vehicles: onLine, tasks, plans: [], layout, equipments: {} },
    })
    const rows = w.findAll('[data-test="zone-job"]')
    expect(rows).toHaveLength(1)
    expect(rows[0].text()).toContain('S2')
    expect(rows[0].text()).toContain('카고 셀')
    expect(rows[0].text()).toContain('0001')
    // 설비 상태는 설비 ID 전체로 (끝 글자만 보이면 어느 설비인지 모름)
    expect(rows[0].get('[data-test="zone-job-unit"]').text()).toContain('S2-EQ1')
    await rows[0].get('[data-test="zone-job-head"]').trigger('click')
    await rows[0].get('[data-test="zone-job-vehicle"]').trigger('click')
    expect(w.emitted('select')).toEqual([
      ['zone', 'S2'],
      ['vehicle', 'PV5-261116-0001'],
    ])
  })
  it('대기·최근 완료 필터에서는 숨기고, 구역에 차량이 없으면 구역 줄이 없다', async () => {
    const w = mount(WorkPanel, {
      props: { vehicles: onLine, tasks, plans: [], layout, equipments: {} },
    })
    await w.get('[data-test="filter-waiting"]').trigger('click')
    expect(w.findAll('[data-test="zone-job"]')).toHaveLength(0)
    const empty = mount(WorkPanel, { props: { vehicles: {}, tasks, plans: [], layout } })
    expect(empty.findAll('[data-test="zone-job"]')).toHaveLength(0)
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
