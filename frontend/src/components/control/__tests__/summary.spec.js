import { describe, expect, it } from 'vitest'
import {
  bannerItems,
  currentStep,
  doneText,
  groupTasks,
  kpis,
  needsAck,
  planProgress,
  recommendationStage,
  reworkCount,
  sortAlerts,
  toList,
  wipVehicles,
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
      kindLabel: '메인 라인 정지 권고',
      title: '정지 권고',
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

describe('recommendationStage', () => {
  it('LINE_STOP_RISK: 주의 · 정지 권고 · 해제', () => {
    expect(
      recommendationStage({ kind: 'LINE_STOP_RISK', level: 'WARNING', state: 'OPEN' }).stage,
    ).toBe('warning')
    expect(
      recommendationStage({ kind: 'LINE_STOP_RISK', level: 'CRITICAL', state: 'OPEN' }).text,
    ).toBe('정지 권고')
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
