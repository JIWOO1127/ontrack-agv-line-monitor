import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import VehicleCard from '../VehicleCard.vue'
import EquipmentCard from '../EquipmentCard.vue'
import AgvCard from '../AgvCard.vue'
import ZoneCard from '../ZoneCard.vue'
import SelectedCard from '../SelectedCard.vue'
import ChargerCard from '../ChargerCard.vue'
import KitStockList from '../../control/KitStockList.vue'
import { buildLayout } from '@/domain/master/adapter'
import { loadGithubSheets } from '@/domain/master/__tests__/loadMaster'

// 기준정보 라우팅 시트 12단계 (CHASSIS는 셀 단계(seq 8) 없음 → 11단계)
const ROUTING = [
  [1, 'IN', '바디번호 등록'],
  [2, 'M1', '도어 탈거'],
  [3, 'M2', '와이어링'],
  [4, 'M3', '크래시패드·헤드라이닝'],
  [5, 'M4', '섀시 모듈·배터리 체결'],
  [6, 'M5', '도어 재장착·후드·엠블럼'],
  [7, 'BF', '차체 AGV 대기'],
  [8, 'S2', '사양별 장착 → 체결·시험'],
  [9, 'Q1', '갭·단차 측정'],
  [10, 'Q2', '외관 비전'],
  [11, 'Q3', '최종 육안 검사'],
  [12, 'OUT', '출고'],
]
const T0 = Date.UTC(2026, 10, 16, 1, 0, 0) // 10:00:00 KST
const att = (o) => ({
  round: 1,
  arrivedAt: null,
  startedAt: null,
  endedAt: null,
  result: null,
  ngCode: null,
  ...o,
})

// doneUpTo 단계까지 끝, 다음 단계는 진입만. S2는 1차 NG(NG01) → 2차 OK
function makeVehicle({ spec = 'CARGO', doneUpTo = 9, rework = true } = {}) {
  const routing = spec === 'CHASSIS' ? ROUTING.filter((r) => r[0] !== 8) : ROUTING
  const steps = routing.map(([seq, stepId, label]) => {
    const t = T0 + seq * 60000
    let attempts = []
    if (seq <= doneUpTo) {
      if (stepId === 'S2' && rework) {
        attempts = [
          att({
            round: 1,
            arrivedAt: t,
            startedAt: t + 1000,
            endedAt: t + 20000,
            result: 'NG',
            ngCode: 'NG01',
          }),
          att({ round: 2, startedAt: t + 25000, endedAt: t + 50000, result: 'OK' }),
        ]
      } else {
        attempts = [
          att({
            arrivedAt: t,
            startedAt: t + 1000,
            endedAt: t + 30000,
            result: seq >= 8 && seq <= 11 ? 'OK' : null,
          }),
        ]
      }
    } else if (seq === doneUpTo + 1) {
      attempts = [att({ arrivedAt: t })]
    }
    return { seq, stepId, label, hasResult: seq >= 8 && seq <= 11, attempts }
  })
  return {
    bodyNo: 'PV5-261116-0003',
    spec,
    planId: 'PLAN-261116-01',
    planSeq: 3,
    status: 'IN_PROGRESS',
    currentZone: 'Q2',
    rework,
    createdAt: T0,
    finishedAt: null,
    steps,
  }
}

describe('VehicleCard', () => {
  it('입구 대기 태그 (구역·시작 시각), 없으면 안 보임', () => {
    const at = Date.parse('2026-11-17T10:00:00+09:00')
    const w = mount(VehicleCard, {
      props: { vehicle: makeVehicle(), wait: { zoneId: 'Q1', since: at } },
    })
    expect(w.get('[data-test="entry-wait"]').text()).toContain('Q1 입구 대기')
    expect(w.get('[data-test="entry-wait"]').text()).toContain('10:00:00')
    const none = mount(VehicleCard, { props: { vehicle: makeVehicle() } })
    expect(none.find('[data-test="entry-wait"]').exists()).toBe(false)
  })

  it('일반 사양은 12단계, 끝난 단계 수와 지금 단계', () => {
    const w = mount(VehicleCard, { props: { vehicle: makeVehicle() } })
    expect(w.get('[data-test="step-count"]').text()).toContain('12단계')
    expect(w.findAll('[data-test="step"]')).toHaveLength(12)
    expect(w.get('[data-test="progress"]').text()).toBe('9/12')
    expect(w.findAll('[data-test="step"].cur')).toHaveLength(1)
    expect(w.get('[data-test="step"].cur').text()).toContain('Q2')
  })

  it('샤시캡은 11단계 (셀 단계 없음)', () => {
    const w = mount(VehicleCard, {
      props: { vehicle: makeVehicle({ spec: 'CHASSIS', doneUpTo: 3, rework: false }) },
    })
    expect(w.get('[data-test="step-count"]').text()).toContain('11단계')
    expect(w.findAll('[data-test="step"]')).toHaveLength(11)
    expect(w.text()).toContain('샤시캡은 셀 단계 없음')
    expect(w.find('[data-test="rework-toggle"]').exists()).toBe(false)
  })

  it('재작업 회차: "재작업 1회" → 누르면 1차 NG(사유) → 2차 OK', async () => {
    const w = mount(VehicleCard, { props: { vehicle: makeVehicle() } })
    expect(w.get('[data-test="rework-tag"]').text()).toContain('재작업 1회')
    const btn = w.get('[data-test="rework-toggle"]')
    expect(btn.text()).toBe('재작업 1회')
    expect(w.find('[data-test="rounds"]').exists()).toBe(false)
    await btn.trigger('click')
    const rounds = w.findAll('[data-test="round"]')
    expect(rounds).toHaveLength(2)
    expect(rounds[0].text()).toContain('1차')
    expect(rounds[0].text()).toContain('NG')
    expect(rounds[0].text()).toContain('NG01 체결 불량')
    expect(rounds[1].text()).toContain('2차')
    expect(rounds[1].text()).toContain('OK')
    // 다시 누르면 접힌다
    await btn.trigger('click')
    expect(w.find('[data-test="rounds"]').exists()).toBe(false)
  })

  it('회차가 1개면 재작업 표시 없음', () => {
    const w = mount(VehicleCard, { props: { vehicle: makeVehicle({ rework: false }) } })
    expect(w.find('[data-test="rework-toggle"]').exists()).toBe(false)
    expect(w.find('[data-test="rework-tag"]').exists()).toBe(false)
  })

  it('단계가 비어도 깨지지 않고, 닫기·구역 선택을 올린다', async () => {
    const w = mount(VehicleCard, {
      props: {
        vehicle: { bodyNo: 'X', spec: 'WAV', status: 'IN_PROGRESS', currentZone: 'M1', steps: [] },
      },
    })
    expect(w.text()).toContain('단계 정보 없음')
    expect(w.get('[data-test="progress"]').text()).toBe('0/0')
    await w.get('.ov-props .ov-link').trigger('click')
    expect(w.emitted('select')).toEqual([['zone', 'M1']])
    await w.get('[aria-label="닫기"]').trigger('click')
    expect(w.emitted('close')).toHaveLength(1)
  })
})

describe('EquipmentCard', () => {
  const eq = (o = {}) => ({
    equipId: 'S2-EQ1',
    zoneId: 'S2',
    state: 'DOWN',
    alarm: { code: 'CELL_FAULT', text: '셀 설비 고장' },
    bodyNo: 'PV5-261116-0003',
    source: 'VIRTUAL',
    recentEvents: Array.from({ length: 25 }, (_, i) => ({
      ts: T0 + i * 1000,
      type: i % 2 ? 'FAULT' : 'JUDGMENT',
      detail: `e${i}`,
    })),
    updatedAt: T0,
    ...o,
  })
  it('상태·알람·현재 차량·가상, 최근 이벤트는 20개까지 최신이 위', async () => {
    const w = mount(EquipmentCard, { props: { equipment: eq() } })
    expect(w.get('[data-test="state"]').text()).toBe('고장')
    expect(w.get('[data-test="state"]').classes()).toContain('is-critical')
    expect(w.text()).toContain('CELL_FAULT')
    expect(w.get('[data-test="source"]').text()).toBe('가상')
    const evs = w.findAll('[data-test="event"]')
    expect(evs).toHaveLength(20)
    expect(evs[0].text()).toContain('e24')
    await w.get('.ov-link').trigger('click')
    expect(w.emitted('select')).toEqual([['vehicle', 'PV5-261116-0003']])
  })
  it('이벤트·차량 없음, 실물', () => {
    const w = mount(EquipmentCard, {
      props: {
        equipment: eq({
          recentEvents: [],
          bodyNo: null,
          alarm: null,
          source: 'REAL',
          state: 'RUN',
        }),
      },
    })
    expect(w.text()).toContain('이벤트 없음')
    expect(w.get('[data-test="source"]').text()).toBe('실물')
    expect(w.get('[data-test="state"]').classes()).not.toContain('is-critical')
  })
  it('서버 이벤트(바뀐 상태)는 한국어 이름, 고장은 빨강', () => {
    const w = mount(EquipmentCard, {
      props: {
        equipment: eq({
          recentEvents: [
            { ts: T0 + 2, type: 'COMM_LOST', detail: 'RUN → COMM_LOST' },
            { ts: T0 + 1, type: 'FAULT', detail: 'RUN → FAULT · E-102' },
            { ts: T0, type: 'RUN', detail: '처음 RUN' },
          ],
        }),
      },
    })
    const types = w.findAll('[data-test="event"] .ev-type')
    expect(types.map((t) => t.text())).toEqual(['통신 끊김', '고장', '가동'])
    expect(types[1].classes()).toContain('is-critical')
    expect(types[0].classes()).not.toContain('is-critical')
  })
  it('모르는 상태는 통신 끊김·받은 적 없음·통신 감시 제외로 나눠 보인다', () => {
    const lost = mount(EquipmentCard, {
      props: { equipment: eq({ state: 'UNKNOWN', comm: 'LOST', alarm: null }) },
    })
    expect(lost.get('[data-test="state"]').text()).toBe('통신 끊김')
    const none = mount(EquipmentCard, {
      props: { equipment: eq({ state: 'UNKNOWN', comm: 'NONE', alarm: null }) },
    })
    expect(none.get('[data-test="state"]').text()).toBe('받은 적 없음')
    const excluded = mount(EquipmentCard, {
      props: {
        equipment: eq({ state: 'UNKNOWN', comm: 'NOT_MONITORED', alarm: null }),
      },
    })
    expect(excluded.get('[data-test="state"]').text()).toBe('통신 감시 제외')
    expect(excluded.text()).not.toContain('갱신')
  })
})

describe('AgvCard', () => {
  const agv = (o = {}) => ({
    agvId: 'AGV-B01',
    kind: 'BODY',
    x: 10,
    y: 20,
    theta: 0,
    batteryPct: 22.4,
    driving: true,
    mode: 'AUTOMATIC',
    loads: [{ loadId: 'PV5-261116-0003', loadType: 'BODY' }],
    taskId: 'T-000123',
    lastNodeId: 'N_BF',
    errors: [{ code: 'EDGE_OCCUPIED', text: '구간 점유 대기' }],
    comm: 'OK',
    updatedAt: T0,
    ...o,
  })
  const task = {
    taskId: 'T-000123',
    type: 'BODY_TRANSFER',
    status: 'TO_DROPOFF',
    fromStation: 'ST-BF-OUT',
    toStation: 'ST-S2-N',
    agvId: 'AGV-B01',
    etaS: 48,
  }
  it('남은 노드 수로 작업 중/대기 (끝난 작업 번호가 남아 있어도 대기)', () => {
    const working = mount(AgvCard, {
      props: { agv: agv({ remainingNodes: 2, remainingEdges: 1 }), task },
    })
    expect(working.get('[data-test="busy"]').text()).toBe('작업 중')
    expect(working.text()).toContain('남은 노드 2')
    const done = mount(AgvCard, {
      props: { agv: agv({ remainingNodes: 0, remainingEdges: 0 }), task: null },
    })
    expect(done.get('[data-test="busy"]').text()).toBe('대기')
    expect(done.get('[data-test="task"]').text()).toContain('없음')
    expect(done.get('[data-test="task"]').text()).toContain('마지막 작업 T-000123')
    expect(done.find('[data-test="task-pending"]').exists()).toBe(false)
  })

  it('현재 작업의 막힘 이유와 배정 이유(재배정이면 이전 AGV)', () => {
    const w = mount(AgvCard, {
      props: {
        agv: agv({ remainingNodes: 2, remainingEdges: 1 }),
        task: {
          ...task,
          status: 'BLOCKED',
          blockCause: '목적 셀 고장',
          assignment: {
            agvId: 'AGV-B01',
            prevAgvId: 'AGV-B03',
            reason: 'REASSIGN_AGV_LOST',
            detail: 'AGV-B03 통신 끊김',
          },
        },
      },
    })
    expect(w.get('[data-test="task-block"]').text()).toContain('목적 셀 고장')
    const as = w.get('[data-test="task-assign"]').text()
    expect(as).toContain('통신 끊김 재배정')
    expect(as).toContain('AGV-B03')
  })

  // FMS는 eta_s를 AGV가 노드를 지날 때마다 다시 계산해 보낸다(fms FmsMessages) → 배정 시각이 아니라 받은 시각 기준 (T3-80)
  it('도착 예상은 task를 받은 시각 + eta_s 시각, 받은 시각 없으면 남은 시간, 끝나면 숨김', () => {
    const at = Date.parse('2026-11-16T10:00:00+09:00')
    const w = mount(AgvCard, {
      props: {
        agv: agv(),
        task: {
          ...task,
          etaS: 90,
          updatedAt: at,
          assignment: { agvId: 'AGV-B01', assignedAt: at - 60_000 },
        },
      },
    })
    expect(w.get('[data-test="eta"]').text()).toContain('10:01:30')
    const left = mount(AgvCard, { props: { agv: agv(), task } })
    expect(left.get('[data-test="eta"]').text()).toContain('0:48')
    expect(left.get('[data-test="eta"]').text()).toContain('남음')
    const done = mount(AgvCard, { props: { agv: agv(), task: { ...task, etaS: 0 } } })
    expect(done.find('[data-test="eta"]').exists()).toBe(false)
    expect(done.get('[data-test="dest"]').text()).toContain('ST-S2-N')
  })

  it('도착 예상: 내려놓는 중·끝난 작업은 숨김, 시각이 지났는데 가는 중이면 지남', () => {
    const past = { ...task, etaS: 30, updatedAt: Date.now() - 600_000 }
    const late = mount(AgvCard, { props: { agv: agv(), task: past } })
    expect(late.get('[data-test="eta-late"]').text()).toBe('지남')
    const soon = { ...past, updatedAt: Date.now() }
    expect(
      mount(AgvCard, { props: { agv: agv(), task: soon } })
        .find('[data-test="eta-late"]')
        .exists(),
    ).toBe(false)
    const unloading = mount(AgvCard, {
      props: { agv: agv(), task: { ...past, status: 'UNLOADING' } },
    })
    expect(unloading.find('[data-test="eta"]').exists()).toBe(false)
    expect(unloading.get('[data-test="dest"]').text()).toContain('ST-S2-N')
  })

  it('작업 번호만 있고 작업 정보가 아직 없으면 준비 중 안내', () => {
    const w = mount(AgvCard, { props: { agv: agv(), task: null } })
    expect(w.get('[data-test="task"]').text()).toContain('T-000123')
    expect(w.get('[data-test="task-pending"]').text()).toContain('작업 정보 준비 중')
    expect(w.get('[data-test="dest"]').text()).toBe('작업 정보 준비 중')
    const idle = mount(AgvCard, { props: { agv: agv({ taskId: null }), task: null } })
    expect(idle.get('[data-test="task"]').text()).toBe('없음')
    expect(idle.find('[data-test="task-pending"]').exists()).toBe(false)
  })

  it('운송물·목적지·배터리·대기 원인·task·통신', async () => {
    const w = mount(AgvCard, { props: { agv: agv(), task } })
    expect(w.get('[data-test="loads"]').text()).toContain('PV5-261116-0003')
    expect(w.get('[data-test="dest"]').text()).toContain('ST-S2-N')
    expect(w.get('[data-test="dest"]').text()).toContain('0:48')
    expect(w.get('[data-test="battery"]').text()).toBe('22%')
    expect(w.get('[data-test="battery"]').classes()).not.toContain('is-warning') // 기본 기준 20%
    await w.setProps({ batteryLow: 25 }) // 기준정보 값
    expect(w.get('[data-test="battery"]').classes()).toContain('is-warning')
    expect(w.get('[data-test="errors"]').text()).toContain('구간 점유 대기')
    expect(w.get('[data-test="task"]').text()).toContain('운송')
    expect(w.get('[data-test="comm"]').text()).toContain('정상')
    await w.get('[data-test="loads"] button').trigger('click')
    expect(w.emitted('select')).toEqual([['vehicle', 'PV5-261116-0003']])
  })
  it('공차·task 없음·통신 끊김·배터리 범위 밖', () => {
    const w = mount(AgvCard, {
      props: { agv: agv({ loads: [], taskId: null, errors: [], comm: 'LOST', batteryPct: 140 }) },
    })
    expect(w.get('[data-test="loads"]').text()).toContain('공차')
    expect(w.get('[data-test="task"]').text()).toContain('없음')
    expect(w.get('[data-test="errors"]').text()).toContain('없음')
    expect(w.get('[data-test="comm"]').text()).toContain('통신 끊김')
    expect(w.get('[data-test="battery"]').text()).toBe('100%')
  })
})

describe('ZoneCard · SelectedCard', () => {
  it('BF 만차 표시와 설비 선택', async () => {
    const w = mount(ZoneCard, {
      props: {
        zoneId: 'BF',
        zone: { zoneId: 'BF', state: 'RUN', bufferUsed: 2, bufferCapacity: 2, updatedAt: T0 },
        equipments: [{ equipId: 'BF-EQ1', state: 'RUN' }],
      },
    })
    expect(w.text()).toContain('만차')
    await w.get('.eq').trigger('click')
    expect(w.emitted('select')).toEqual([['equipment', 'BF-EQ1']])
  })

  it('selected 종류에 맞는 카드 하나만', () => {
    const base = {
      agvs: { 'AGV-B01': { agvId: 'AGV-B01', kind: 'BODY', loads: [], errors: [], taskId: null } },
      equipments: { 'S2-EQ1': { equipId: 'S2-EQ1', zoneId: 'S2', state: 'RUN', recentEvents: [] } },
      vehicles: { V1: makeVehicle() },
    }
    expect(
      mount(SelectedCard, { props: { ...base, selected: { kind: 'agv', id: 'AGV-B01' } } })
        .findComponent(AgvCard)
        .exists(),
    ).toBe(true)
    expect(
      mount(SelectedCard, { props: { ...base, selected: { kind: 'equipment', id: 'S2-EQ1' } } })
        .findComponent(EquipmentCard)
        .exists(),
    ).toBe(true)
    expect(
      mount(SelectedCard, { props: { ...base, selected: { kind: 'vehicle', id: 'V1' } } })
        .findComponent(VehicleCard)
        .exists(),
    ).toBe(true)
    const z = mount(SelectedCard, { props: { ...base, selected: { kind: 'zone', id: 'S2' } } })
    expect(z.findComponent(ZoneCard).props('equipments')).toHaveLength(1)
    expect(mount(SelectedCard, { props: { ...base, selected: null } }).html()).not.toContain(
      'ov-card',
    )
  })

  it('없는 대상은 안내 카드, 닫기를 올린다', async () => {
    const w = mount(SelectedCard, { props: { selected: { kind: 'vehicle', id: 'NOPE' } } })
    expect(w.get('[data-test="missing"]').text()).toContain('차량 정보 없음')
    await w.get('[aria-label="닫기"]').trigger('click')
    expect(w.emitted('close')).toHaveLength(1)
  })

  it('목록에 없던 차량을 따로 받아 오면 그것을 보인다', () => {
    const v = makeVehicle()
    const w = mount(SelectedCard, {
      props: { selected: { kind: 'vehicle', id: v.bodyNo }, extraVehicle: v },
    })
    expect(w.findComponent(VehicleCard).exists()).toBe(true)
  })
})

describe('카드 아래 버튼 · 차체 운반 줄 (T3-37)', () => {
  const stations = { 'ST-S2-N': { zoneId: 'S2' }, 'ST-Q1-IN': { zoneId: 'Q1' } }
  const leg = (o) => ({
    taskId: 'L1',
    type: 'BODY_TRANSFER',
    status: 'COMPLETED',
    bodyNo: makeVehicle().bodyNo,
    toStation: 'ST-S2-N',
    agvId: 'AGV-B01',
    leg: 1,
    updatedAt: T0,
    ...o,
  })

  it('차량 카드: 도착 구역 단계 앞에 차체 AGV 이송 줄, AGV를 누르면 선택', async () => {
    const tasks = {
      L1: leg(),
      L2: leg({
        taskId: 'L2',
        leg: 2,
        toStation: 'ST-Q1-IN',
        status: 'TO_DROPOFF',
        agvId: 'AGV-B03',
      }),
      K: leg({ taskId: 'K', type: 'KIT_SUPPLY' }),
      X: leg({ taskId: 'X', bodyNo: 'OTHER' }),
    }
    const w = mount(VehicleCard, { props: { vehicle: makeVehicle(), tasks, stations } })
    const legs = w.findAll('[data-test="leg"]')
    expect(legs).toHaveLength(2)
    expect(legs[0].text()).toContain('→ S2')
    expect(legs[1].text()).toContain('→ Q1')
    expect(legs[1].classes()).toContain('cur')
    // 줄 순서: S2 이송 줄 바로 다음이 S2 단계
    const items = w.findAll('ol.tl > li')
    const i = items.findIndex((li) => li.attributes('data-test') === 'leg')
    expect(items[i + 1].text()).toContain('S2')
    await legs[0].get('button').trigger('click')
    expect(w.emitted('select')).toEqual([['agv', 'AGV-B01']])
  })

  it('차량 카드: 3D에서 보기, 이력에서 보기는 이력 화면이 있을 때만', async () => {
    const w = mount(VehicleCard, { props: { vehicle: makeVehicle() } })
    expect(w.find('[data-test="act-history"]').exists()).toBe(false)
    await w.get('[data-test="act-focus"]').trigger('click')
    expect(w.emitted('camera')).toEqual([['focus']])
    const h = mount(VehicleCard, { props: { vehicle: makeVehicle(), canHistory: true } })
    await h.get('[data-test="act-history"]').trigger('click')
    expect(h.emitted('history')).toEqual([[makeVehicle().bodyNo]])
  })

  it('AGV 카드: 따라가기·전체 보기 / 설비·구역 카드: 3D에서 보기', async () => {
    const a = mount(AgvCard, {
      props: { agv: { agvId: 'AGV-B01', kind: 'BODY', comm: 'OK', loads: [], errors: [] } },
    })
    await a.get('[data-test="act-follow"]').trigger('click')
    await a.get('[data-test="act-overview"]').trigger('click')
    expect(a.emitted('camera')).toEqual([['follow'], ['overview']])
    const e = mount(EquipmentCard, {
      props: { equipment: { equipId: 'S2-EQ1', state: 'RUN', comm: 'OK', events: [] } },
    })
    await e.get('[data-test="act-focus"]').trigger('click')
    expect(e.emitted('camera')).toEqual([['focus']])
    const z = mount(ZoneCard, { props: { zoneId: 'S2', zone: null, equipments: [] } })
    await z.get('[data-test="act-focus"]').trigger('click')
    expect(z.emitted('camera')).toEqual([['focus']])
  })

  it('SelectedCard가 카드 버튼을 그대로 넘긴다', async () => {
    const v = makeVehicle()
    const w = mount(SelectedCard, {
      props: {
        selected: { kind: 'vehicle', id: v.bodyNo },
        vehicles: { [v.bodyNo]: v },
        canHistory: true,
      },
    })
    await w.get('[data-test="act-focus"]').trigger('click')
    await w.get('[data-test="act-history"]').trigger('click')
    expect(w.emitted('camera')).toEqual([['focus']])
    expect(w.emitted('history')).toEqual([[v.bodyNo]])
  })
})

describe('차량 셀 · AGV 운전 모드 (T3-37)', () => {
  it('차량 카드: 사양의 셀(누르면 구역 선택), 샤시캡은 셀 없음', async () => {
    const w = mount(VehicleCard, {
      props: { vehicle: makeVehicle(), cell: { id: 'S2', name: '카고 셀' } },
    })
    expect(w.get('[data-test="cell"]').text()).toContain('S2 카고 셀')
    await w.get('[data-test="cell"] button').trigger('click')
    expect(w.emitted('select')).toEqual([['zone', 'S2']])
    const c = mount(VehicleCard, { props: { vehicle: makeVehicle({ spec: 'CHASSIS' }) } })
    expect(c.get('[data-test="cell"]').text()).toContain('샤시캡은 셀 없음')
  })

  it('SelectedCard가 기준정보로 셀 이름을 찾는다', () => {
    const v = makeVehicle()
    const layout = { SPEC_CELL: { CARGO: 'S2' }, zoneById: { S2: { name: '카고 셀' } } }
    const w = mount(SelectedCard, {
      props: { selected: { kind: 'vehicle', id: v.bodyNo }, vehicles: { [v.bodyNo]: v }, layout },
    })
    expect(w.get('[data-test="cell"]').text()).toContain('S2 카고 셀')
  })

  it('AGV 카드: 운전 모드 따로 한 줄, 수동은 주의', () => {
    const base = { agvId: 'AGV-B01', kind: 'BODY', comm: 'OK', loads: [], errors: [] }
    expect(
      mount(AgvCard, { props: { agv: base } })
        .get('[data-test="mode"]')
        .text(),
    ).toBe('자동')
    const m = mount(AgvCard, { props: { agv: { ...base, mode: 'MANUAL' } } }).get(
      '[data-test="mode"]',
    )
    expect(m.text()).toBe('수동 (배차 제외)')
    expect(m.classes()).toContain('is-warning')
  })
})

describe('EquipmentCard 현재 값 (T3-47 values)', () => {
  const base = { equipId: 'Q-CV1', zoneId: 'Q1~Q3', state: 'RUN', source: 'REAL', recentEvents: [] }
  it('values가 있으면 항목과 값, 값 모름(null)은 "값 모름"', () => {
    const w = mount(EquipmentCard, {
      props: {
        equipment: { ...base, values: { output_hz: 40, run: true, trip: null }, valuesTs: T0 },
      },
    })
    const rows = w.findAll('[data-test="value"]').map((r) => r.text())
    expect(rows).toHaveLength(3)
    expect(rows[0]).toContain('output_hz')
    expect(rows[0]).toContain('40')
    expect(rows[1]).toContain('true')
    expect(rows[2]).toContain('값 모름')
  })
  it('values가 없으면 안내만, 항목은 없다', () => {
    const w = mount(EquipmentCard, { props: { equipment: { ...base, values: null } } })
    expect(w.findAll('[data-test="value"]')).toHaveLength(0)
    expect(w.get('[data-test="values-empty"]').text()).toContain('수신 대기')
  })
})

describe('ChargerCard (충전소)', () => {
  const info = {
    zoneId: 'CH-A',
    name: '충전소 A (부품 AGV)',
    agvKind: 'PART',
    chargers: [{ id: 'CHA-EQ1', name: '충전기 (부품 AGV)', qty: 2 }],
    slots: [
      {
        stationId: 'ST-CH-A1',
        name: '충전소 A 1번',
        agv: { agvId: 'AGV-P01', battery: 18, charging: true, low: true },
      },
      { stationId: 'ST-CH-A2', name: '충전소 A 2번', agv: null },
    ],
    coming: [{ agvId: 'AGV-P02', taskId: 'T9', stationId: 'ST-CH-A2', battery: 19 }],
    batteryLow: 20,
    batteryFull: 80,
    chargeRate: 0.1,
  }
  it('자리·오는 중·기준을 보이고, AGV를 누르면 AGV 카드', async () => {
    const w = mount(ChargerCard, { props: { info } })
    expect(w.get('[data-test="charger-kind"]').text()).toBe('부품 AGV')
    expect(w.get('[data-test="charger-used"]').text()).toContain('1/2')
    expect(w.get('[data-test="charger-rule"]').text()).toContain('20%')
    const slots = w.findAll('[data-test="charger-slot"]')
    expect(slots[0].text()).toContain('충전 중')
    expect(slots[0].find('.is-warning').text()).toBe('18%')
    expect(slots[1].text()).toContain('비어 있음')
    await slots[0].trigger('click')
    expect(w.emitted('select')[0]).toEqual(['agv', 'AGV-P01'])
    expect(w.get('[data-test="charger-coming"]').text()).toContain('AGV-P02')
  })
  it('SelectedCard: kind charger → 충전소 카드', () => {
    const layout = buildLayout(loadGithubSheets())
    const w = mount(SelectedCard, { props: { selected: { kind: 'charger', id: 'CH-B' }, layout } })
    expect(w.findComponent(ChargerCard).exists()).toBe(true)
    expect(w.find('[data-test="missing"]').exists()).toBe(false)
  })
})

describe('KitStockList', () => {
  it('음수 재고는 결품 · 부족 n, 서버 값이 없으면 안내', () => {
    const row = (o) => ({
      zoneId: 'S2',
      kitCode: 'KIT-S2',
      maxQty: 8,
      reorderPoint: 3,
      inboundQty: 0,
      ...o,
    })
    const w = mount(KitStockList, { props: { rows: [row({ qty: -2, level: 'empty' })] } })
    expect(w.get('[data-test="kit-qty"]').text()).toBe('-2/8')
    expect(w.get('[data-test="kit-row"]').text()).toContain('결품 · 부족 2')
    expect(w.find('[data-test="kit-no-data"]').exists()).toBe(false)
    const none = mount(KitStockList, { props: { rows: [row({ qty: null, level: 'unknown' })] } })
    expect(none.find('[data-test="kit-no-data"]').exists()).toBe(true)
  })
})
