import { describe, expect, it } from 'vitest'
import {
  bannerItems,
  currentStep,
  equipmentGroups,
  fleetRows,
  fleetSummary,
  doneText,
  groupTasks,
  kpis,
  needsAck,
  planProgress,
  recommendationStage,
  reworkCount,
  sortAlerts,
  toList,
  levelTone,
  wipVehicles,
  worstLevel,
  zoneJobs,
} from '../summary'
import { hms, mss, pct, ngText, stateClass } from '../format'

const att = (o = {}) => ({
  round: 1,
  arrivedAt: null,
  startedAt: null,
  endedAt: null,
  result: null,
  ngCode: null,
  ...o,
})

describe('format', () => {
  it('mss: 음수는 앞에 −, 비면 —', () => {
    expect(mss(75)).toBe('1:15')
    expect(mss(-30)).toBe('−0:30')
    expect(mss(0)).toBe('0:00')
    expect(mss(null)).toBe('—')
    expect(mss(NaN)).toBe('—')
  })
  it('hms: 한국 시간', () => {
    expect(hms(Date.UTC(2026, 10, 16, 1, 2, 3))).toBe('10:02:03')
    expect(hms(undefined)).toBe('--:--:--')
  })
  it('pct: 범위 밖은 자르고 분모 0이면 0', () => {
    expect(pct(5, 10)).toBe(50)
    expect(pct(15, 10)).toBe(100)
    expect(pct(1, 0)).toBe(0)
  })
  it('ngText · stateClass', () => {
    expect(ngText('NG03')).toBe('NG03 동작 시험 실패')
    expect(ngText('NG99')).toBe('NG99')
    expect(ngText(null)).toBe('')
    expect(stateClass('DOWN')).toBe('is-critical')
    expect(stateClass('STOP')).toBe('is-warning')
    expect(stateClass('UNKNOWN')).toBe('is-unknown')
    expect(stateClass('RUN')).toBe('')
  })
})

describe('경보 정렬·배너', () => {
  const alerts = {
    a: { id: 'a', kind: 'EQUIP_DOWN', level: 'WARNING', state: 'OPEN', updatedAt: 3 },
    b: {
      id: 'b',
      kind: 'LINE_STOP_RISK',
      level: 'CRITICAL',
      state: 'OPEN',
      updatedAt: 1,
      title: '정지 권고',
    },
    c: { id: 'c', kind: 'COMM_LOST', level: 'CRITICAL', state: 'ACKED', updatedAt: 9 },
    d: { id: 'd', kind: 'LINE_STOP_RISK', level: 'CRITICAL', state: 'CLEARED', updatedAt: 10 },
  }
  it('미확인 → 확인함 → 해제, 같은 안에서는 위험이 위', () => {
    expect(sortAlerts(alerts).map((a) => a.id)).toEqual(['b', 'a', 'c', 'd'])
  })
  it('배너는 미확인 CRITICAL만', () => {
    const items = bannerItems(alerts)
    expect(items).toHaveLength(1)
    expect(items[0]).toMatchObject({
      id: 'b',
      kindLabel: '메인 라인 정지 위험', // T3-81: '정지 권고' 대신 위험·대응 필요
      title: '정지 권고', // 서버가 준 제목은 그대로 통과시킨다
    })
  })
  it('묶은 메인 라인 막힘: 대상은 구역 id가 아니라 막힌 구간 이름으로 보인다', () => {
    const items = bannerItems({
      m: {
        id: 'LINE_BLOCKED:MAIN',
        kind: 'LINE_BLOCKED',
        level: 'CRITICAL',
        state: 'OPEN',
        title: '메인 라인 막힘',
        target: 'M2',
        targetLabel: 'M2·M5 구간',
        updatedAt: 1,
      },
    })
    expect(items[0]).toMatchObject({
      kindLabel: '라인 막힘',
      title: '메인 라인 막힘',
      target: 'M2·M5 구간',
    })
  })
  it('빈 값', () => {
    expect(sortAlerts(null)).toEqual([])
    expect(bannerItems({})).toEqual([])
    expect(toList(undefined)).toEqual([])
  })
  it('needsAck: 확인 기록이 있으면 false (해제됐어도)', () => {
    expect(needsAck({ state: 'OPEN' })).toBe(true)
    expect(needsAck({ state: 'CLEARED' })).toBe(true)
    expect(needsAck({ state: 'CLEARED', ackedAt: 5 })).toBe(false)
    expect(needsAck({ state: 'ACKED' })).toBe(false)
    expect(needsAck(null)).toBe(false)
  })
})

describe('worstLevel · levelTone (심각도 → 색 기준: 위험 빨강, 주의 주황, 알림 무채색)', () => {
  const at = (level) => ({ level })
  it('목록에서 가장 심각한 단계를 고른다', () => {
    expect(worstLevel([at('INFO'), at('WARNING'), at('CRITICAL')])).toBe('CRITICAL')
    expect(worstLevel([at('INFO'), at('WARNING')])).toBe('WARNING')
    expect(worstLevel([at('INFO')])).toBeNull()
  })
  it('비었거나 모르는 값이면 null', () => {
    expect(worstLevel([])).toBeNull()
    expect(worstLevel(null)).toBeNull()
    expect(worstLevel([at('이상한값'), null])).toBeNull()
  })
  it('보이는 단계를 따로 정하면(levelOf) 그 단계로 고른다', () => {
    const rows = [
      { level: 'WARNING', shown: 'CRITICAL' },
      { level: 'INFO', shown: 'WARNING' },
    ]
    expect(worstLevel(rows)).toBe('WARNING')
    expect(worstLevel(rows, (a) => a.shown)).toBe('CRITICAL')
  })
  it('단계 → 글자 색 클래스', () => {
    expect(levelTone('CRITICAL')).toBe('is-critical')
    expect(levelTone('WARNING')).toBe('is-warning')
    expect(levelTone('INFO')).toBe('')
    expect(levelTone(null)).toBe('')
  })
})

describe('recommendationStage', () => {
  it('LINE_STOP_RISK: 주의 · 정지 위험 · 대응 필요 · 해제 (정지 권고라고 하지 않음)', () => {
    expect(
      recommendationStage({ kind: 'LINE_STOP_RISK', level: 'WARNING', state: 'OPEN' }).stage,
    ).toBe('warning')
    expect(
      recommendationStage({ kind: 'LINE_STOP_RISK', level: 'CRITICAL', state: 'OPEN' }).text,
    ).toBe('정지 위험 · 대응 필요')
    expect(
      recommendationStage({ kind: 'LINE_STOP_RISK', level: 'CRITICAL', state: 'CLEARED' }).stage,
    ).toBe('cleared')
  })
  it('INSPECTION_IDLE: STOP · RESTART · advice 없음', () => {
    expect(
      recommendationStage({ kind: 'INSPECTION_IDLE', advice: 'STOP', state: 'OPEN' }).text,
    ).toBe('정지 권고')
    expect(
      recommendationStage({ kind: 'INSPECTION_IDLE', advice: 'RESTART', state: 'OPEN' }).text,
    ).toBe('재가동 권고')
    expect(
      recommendationStage({ kind: 'INSPECTION_IDLE', advice: null, state: 'OPEN' }).stage,
    ).toBe('info')
    expect(recommendationStage(null)).toBeNull()
  })
  // 색은 서버 경보 단계(level)를 따른다 — 3D 표시·배너·손잡이와 같은 기준. 정지·재가동·살펴보는 중은 글자로만 구분한다
  it('INSPECTION_IDLE: 색(tone·cls)은 advice가 아니라 level을 따른다', () => {
    const at = (level, advice, state = 'OPEN') =>
      recommendationStage({ kind: 'INSPECTION_IDLE', level, advice, state })
    for (const advice of ['STOP', 'RESTART', null]) {
      expect(at('WARNING', advice)).toMatchObject({ tone: 'warning', cls: 'is-warning' })
      expect(at('CRITICAL', advice)).toMatchObject({ tone: 'critical', cls: 'is-critical' })
      expect(at('INFO', advice)).toMatchObject({ tone: 'info', cls: '' })
    }
    expect(at('WARNING', 'STOP').text).toBe('정지 권고') // 글자는 advice
    expect(at('WARNING', 'STOP', 'CLEARED')).toMatchObject({ stage: 'cleared', tone: 'cleared' })
  })
  it('LINE_STOP_RISK: tone 은 단계와 같다', () => {
    const t = (level, state = 'OPEN') =>
      recommendationStage({ kind: 'LINE_STOP_RISK', level, state }).tone
    expect(t('WARNING')).toBe('warning')
    expect(t('CRITICAL')).toBe('critical')
    expect(t('CRITICAL', 'CLEARED')).toBe('cleared')
  })
})

describe('차량 계산', () => {
  const v = {
    bodyNo: 'PV5-261116-0003',
    status: 'IN_PROGRESS',
    createdAt: 1,
    steps: [
      { seq: 1, stepId: 'IN', attempts: [att({ arrivedAt: 1, endedAt: 2 })] },
      {
        seq: 8,
        stepId: 'S2',
        attempts: [
          att({ round: 1, startedAt: 3, endedAt: 4, result: 'NG', ngCode: 'NG01' }),
          att({ round: 2, startedAt: 5, endedAt: 6, result: 'OK' }),
        ],
      },
      { seq: 9, stepId: 'Q1', attempts: [att({ arrivedAt: 7 })] },
      { seq: 10, stepId: 'Q2', attempts: [] },
    ],
  }
  it('지금 단계 = 들어왔지만 안 끝난 단계', () => {
    expect(currentStep(v).stepId).toBe('Q1')
  })
  it('모두 끝났으면 마지막으로 끝난 단계, 단계 없으면 null', () => {
    expect(currentStep({ steps: [v.steps[0], v.steps[1]] }).stepId).toBe('S2')
    expect(currentStep({})).toBeNull()
  })
  it('재작업 횟수 = 회차 − 1', () => {
    expect(reworkCount(v)).toBe(1)
    expect(reworkCount({ steps: [] })).toBe(0)
  })
  it('재공은 진행 중만, 투입 순', () => {
    const list = wipVehicles({
      a: { bodyNo: 'a', status: 'DONE', createdAt: 0 },
      b: { bodyNo: 'b', status: 'IN_PROGRESS', createdAt: 5 },
      c: { bodyNo: 'c', status: 'IN_PROGRESS', createdAt: 2 },
    })
    expect(list.map((x) => x.bodyNo)).toEqual(['c', 'b'])
  })
})

describe('task · 계획 · KPI', () => {
  it('진행(AGV 있음)과 대기(AGV 없음·예정)로 나누고 끝난 것은 뺀다', () => {
    const g = groupTasks([
      { taskId: 't1', status: 'TO_PICKUP', agvId: 'AGV-B01', etaS: 30 },
      { taskId: 't2', status: 'ASSIGNED', agvId: 'AGV-B02', etaS: 10 },
      { taskId: 't3', status: 'PLANNED', agvId: null },
      { taskId: 't4', status: 'COMPLETED', agvId: 'AGV-B03' },
    ])
    expect(g.active.map((t) => t.taskId)).toEqual(['t2', 't1'])
    expect(g.waiting.map((t) => t.taskId)).toEqual(['t3'])
  })
  it('멈춘 작업(BLOCKED)은 진행·대기 모두 맨 위', () => {
    const g = groupTasks([
      { taskId: 't1', status: 'TO_PICKUP', agvId: 'AGV-B01', etaS: 5 },
      { taskId: 't2', status: 'BLOCKED', agvId: 'AGV-B02', etaS: 90 },
      { taskId: 't3', status: 'PLANNED', agvId: null, updatedAt: 1 },
      { taskId: 't4', status: 'BLOCKED', agvId: null, updatedAt: 9 },
    ])
    expect(g.active.map((t) => t.taskId)).toEqual(['t2', 't1'])
    expect(g.waiting.map((t) => t.taskId)).toEqual(['t4', 't3'])
  })
  it('계획 진행률은 발행·완료 계획만 합한다', () => {
    const p = planProgress([
      { status: 'RELEASED', total: 10, released: 4, done: 2 },
      { status: 'VALIDATED', total: 5, released: 0, done: 0 },
      { status: 'DONE', total: 3, released: 3, done: 3 },
    ])
    expect(p).toEqual({ count: 2, total: 13, released: 7, done: 5 })
    expect(planProgress(null).total).toBe(0)
  })
  it('KPI: 계산 못 하면 null', () => {
    const empty = kpis({})
    expect(empty.done).toBeNull()
    expect(empty.equipRunPct).toBeNull()
    expect(empty.planTotal).toBeNull()
    const k = kpis({
      vehicles: { a: { status: 'DONE' }, b: { status: 'IN_PROGRESS' } },
      equipments: { e1: { state: 'RUN' }, e2: { state: 'DOWN' }, e3: { state: 'UNKNOWN' } },
      agvs: { x: { taskId: 't', comm: 'OK' }, y: { comm: 'LOST', driving: true } },
      plans: [{ status: 'RELEASED', total: 8, released: 3, done: 1 }],
    })
    expect(k).toMatchObject({
      done: 1,
      wip: 1,
      planDone: 1,
      planTotal: 8,
      equipRunPct: 50,
      equipDown: 1,
      agvBusy: 1,
      agvTotal: 2,
      agvLost: 1,
    })
  })

  it('완료 대수 글자: 계획 완료 수 → 완료 차량 수 → —, null을 그대로 찍지 않는다', () => {
    expect(doneText({ planDone: 1, planTotal: 8, done: 5 })).toBe('1/8')
    // 서버가 계획 진행률을 안 보냄(done null) → 완료 차량 수
    const k = kpis({
      vehicles: { a: { status: 'DONE' } },
      plans: [{ status: 'RELEASED', total: 14, released: null, done: null }],
    })
    expect(doneText(k)).toBe('1/14')
    expect(doneText({ planDone: null, planTotal: 14, done: null })).toBe('—/14')
    expect(doneText({ planTotal: null, done: 3 })).toBe('3')
    expect(doneText({})).toBe('—')
    expect(doneText(null)).toBe('—')
  })
})

const LAYOUT = {
  AGV_FLEET: [
    { id: 'AGV-P01', kind: 'PART', batteryLow: 25 },
    { id: 'AGV-B01', kind: 'BODY', batteryLow: 25 },
    { id: 'AGV-B02', kind: 'BODY', batteryLow: 25 },
  ],
  ZONES: [
    { id: 'M1', name: '도어 탈거', zoneType: '컨베이어' },
    { id: 'S2', name: '카고 셀', zoneType: '셀' },
    { id: 'Q1', name: '갭·단차', zoneType: '검사' },
    { id: 'CH-A', name: '충전', zoneType: '충전' },
  ],
  EQUIPMENT_UNITS: [
    { id: 'S2-EQ1', zoneId: 'S2', name: '체결 로봇' },
    { id: 'M1-EQ1', zoneId: 'M1', name: '도어 탈거 로봇' },
    { id: 'Q-CV1', zoneId: 'Q1~Q3', name: '검사 컨베이어' },
    { id: 'CH-EQ1', zoneId: 'CH-A', name: '충전기' },
  ],
}

describe('왼쪽 서랍 AGV·설비 현황', () => {
  it('AGV: 기준정보 전부(받은 적 없어도), 차체 먼저, 상태·배터리 주의', () => {
    const rows = fleetRows(
      {
        'AGV-B01': {
          agvId: 'AGV-B01',
          kind: 'BODY',
          comm: 'OK',
          batteryPct: 20,
          taskId: 'T-1',
          remainingNodes: 2,
          errors: [],
        },
        'AGV-P01': {
          agvId: 'AGV-P01',
          kind: 'PART',
          comm: 'OK',
          batteryPct: 80,
          errors: [{ code: 'BLOCKED', text: '교차로 대기' }],
        },
        'AGV-X09': { agvId: 'AGV-X09', kind: null, comm: 'LOST', batteryPct: null, errors: [] },
      },
      LAYOUT,
    )
    expect(rows.map((r) => [r.agvId, r.state])).toEqual([
      ['AGV-B01', 'BUSY'],
      ['AGV-B02', 'NONE'],
      ['AGV-P01', 'ERROR'],
      ['AGV-X09', 'LOST'],
    ])
    expect(rows[0]).toMatchObject({ batteryLow: true, taskId: 'T-1' })
    expect(rows[2]).toMatchObject({ batteryLow: false, reason: '교차로 대기' })
    expect(fleetSummary(rows, LAYOUT)).toEqual({ available: 1, total: 4, master: 3 })
    expect(fleetRows(null, null)).toEqual([])
  })

  it('설비: 메인 라인·셀·검사로 묶고 상태·지금 있는 차량, 충전 구역은 뺀다', () => {
    const groups = equipmentGroups(
      { 'S2-EQ1': { equipId: 'S2-EQ1', state: 'DOWN', comm: 'OK' } },
      {
        a: { bodyNo: 'PV5-261116-0003', status: 'IN_PROGRESS', currentZone: 'S2' },
        b: { bodyNo: 'PV5-261116-0001', status: 'DONE', currentZone: 'S2' },
      },
      LAYOUT,
    )
    expect(groups.map((g) => g.label)).toEqual(['메인 라인', '셀', '검사·출고'])
    const s2 = groups[1].zones[0]
    expect(s2).toMatchObject({ zoneId: 'S2', name: '카고 셀', vehicles: ['PV5-261116-0003'] })
    expect(s2.units[0]).toMatchObject({ id: 'S2-EQ1', state: 'DOWN' })
    expect(groups[0].zones[0].units[0]).toMatchObject({
      id: 'M1-EQ1',
      state: 'UNKNOWN',
      comm: 'NONE',
    })
    expect(groups[2].zones[0].zoneId).toBe('Q1~Q3')
    expect(equipmentGroups({}, {}, null)).toEqual([])
  })

  it('설비: 실물 설비(PLC·인버터)는 마지막 묶음으로, 받은 상태·수신 시각을 붙인다', () => {
    const layout = {
      ...LAYOUT,
      OTHER_DEVICES: [
        { id: 'Q-CV1', name: '검사 라인 컨베이어', zoneId: 'Q1~Q3', dataSource: '실물' },
        { id: 'S1-PLC1', name: '셀 1 제어반', zoneId: 'S1', dataSource: '실물' },
        { id: 'CHA-EQ1', name: '충전기', zoneId: 'CH-A', dataSource: '테스트 데이터' },
      ],
    }
    const groups = equipmentGroups(
      { 'Q-CV1': { equipId: 'Q-CV1', state: 'RUN', comm: 'OK', updatedAt: 1234 } },
      {},
      layout,
    )
    const real = groups.at(-1)
    expect(real).toMatchObject({ key: 'REAL', label: '실물 설비 (PLC·인버터)', zones: [] })
    expect(real.devices.map((d) => d.id)).toEqual(['Q-CV1', 'S1-PLC1']) // 실물만
    expect(real.devices[0]).toMatchObject({
      zoneId: 'Q1~Q3',
      state: 'RUN',
      comm: 'OK',
      updatedAt: 1234,
    })
    // 받은 적 없으면 모름·수신 없음
    expect(real.devices[1]).toMatchObject({ state: 'UNKNOWN', comm: 'NONE', updatedAt: null })
  })
  it('설비: 실물 설비가 없으면 묶음을 만들지 않는다', () => {
    expect(
      equipmentGroups({}, {}, { ...LAYOUT, OTHER_DEVICES: [] }).map((g) => g.key),
    ).not.toContain('REAL')
  })
})

describe('설비·라인 작업 (구역별 지금 하는 일)', () => {
  const layout = {
    ZONES: [
      { id: 'M1', name: '도어 탈거', zoneType: '컨베이어' },
      { id: 'S2', name: '카고 셀', zoneType: '셀' },
    ],
    EQUIPMENT_UNITS: [
      { id: 'S2-EQ1', zoneId: 'S2', name: '체결 로봇', slot: 0 },
      { id: 'S2-EQ2', zoneId: 'S2', name: '시험기', slot: 1 },
      { id: 'M1-EQ1', zoneId: 'M1', name: '탈거 로봇', slot: 0 },
    ],
  }
  const v = (bodyNo, currentZone, attempts, o = {}) => ({
    bodyNo,
    spec: 'CARGO',
    status: 'IN_PROGRESS',
    currentZone,
    createdAt: 1,
    steps: [{ stepId: currentZone, label: '셀', attempts }],
    ...o,
  })
  const at = (o) => ({ round: 1, arrivedAt: null, startedAt: null, endedAt: null, ...o })

  it('차량이 있는 구역만, 구역 순서대로, 차량 단계와 설비 상태를 붙인다', () => {
    const rows = zoneJobs(
      {
        a: v('PV5-0002', 'S2', [at({ startedAt: 5 })]),
        b: v('PV5-0001', 'M1', [at({ arrivedAt: 3 })]),
        c: v('PV5-0003', 'S2', [at({ arrivedAt: 4 })]),
        done: v('PV5-0009', 'M1', [], { status: 'DONE' }),
      },
      { 'S2-EQ1': { equipId: 'S2-EQ1', state: 'DOWN' } },
      layout,
    )
    expect(rows.map((r) => r.zoneId)).toEqual(['M1', 'S2'])
    expect(rows[0].vehicles).toEqual([
      expect.objectContaining({ bodyNo: 'PV5-0001', phase: '대기' }),
    ])
    expect(rows[1].vehicles.map((x) => [x.bodyNo, x.phase])).toEqual([
      ['PV5-0002', '작업 중'],
      ['PV5-0003', '대기'],
    ])
    expect(rows[1]).toMatchObject({ name: '카고 셀' })
    expect(rows[1].units.map((u) => [u.id, u.state])).toEqual([
      ['S2-EQ1', 'DOWN'],
      ['S2-EQ2', 'UNKNOWN'], // 받은 적 없음
    ])
  })

  it('구역을 모르는 차량·빈 입력은 건너뛴다', () => {
    expect(zoneJobs({ a: v('X', null, []) }, {}, layout)).toEqual([])
    expect(zoneJobs({}, {}, null)).toEqual([])
    expect(zoneJobs(null, null, layout)).toEqual([])
  })
})
