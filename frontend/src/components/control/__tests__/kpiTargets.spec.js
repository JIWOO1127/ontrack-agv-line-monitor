import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import { kpiTargets } from '../kpiTargets'
import { kpis } from '../summary'
import KpiPanel from '../KpiPanel.vue'

const settings = { agvTargetUtil: 0.8, targetUph: 29, fpyTarget: 0.95 }
const NOW = Date.parse('2026-11-18T15:00:00+09:00')
const MIN = 60_000

// 출고한 차 (finished 분 전, 재작업 횟수)
const doneCar = (minAgo, reworkCount = 0, id = `D${minAgo}-${reworkCount}`) => ({
  bodyNo: id,
  status: 'DONE',
  createdAt: NOW - 3 * 3600_000,
  finishedAt: NOW - minAgo * MIN,
  reworkCount,
  steps: [],
})

describe('kpis (T3-67 새 값)', () => {
  it('시간당 생산: 최근 60분 출고 대수와 10분 칸 6개 (오래된 칸 → 최근 칸)', () => {
    const vehicles = [doneCar(1), doneCar(5), doneCar(15), doneCar(59), doneCar(61), doneCar(-1)]
    const k = kpis({ vehicles, now: NOW })
    expect(k.uph).toBe(4)
    expect(k.uphBins).toEqual([1, 0, 0, 0, 1, 2])
    expect(k.uphSettled).toBe(true) // 첫 투입 3시간 전
  })

  it('첫 투입 뒤 60분이 안 지나면 시간당 생산은 판단 보류', () => {
    const v = { ...doneCar(1), createdAt: NOW - 30 * MIN }
    expect(kpis({ vehicles: [v], now: NOW }).uphSettled).toBe(false)
  })

  it('직행률: 오늘(한국 날짜) 출고한 차 중 재작업 없는 차, 소수 한 자리', () => {
    const yesterday = { ...doneCar(0), finishedAt: Date.parse('2026-11-17T23:50:00+09:00') }
    const vehicles = [doneCar(10), doneCar(20), doneCar(30, 1), yesterday]
    const k = kpis({ vehicles, now: NOW })
    expect(k.doneToday).toBe(3)
    expect(k.fpyOk).toBe(2)
    expect(k.fpyPct).toBe(66.7)
  })

  it('재작업 횟수가 없으면 공정 회차로 센다', () => {
    const v = {
      ...doneCar(5),
      reworkCount: null,
      steps: [{ stepId: 'S2', attempts: [{ round: 1 }, { round: 2 }] }],
    }
    expect(kpis({ vehicles: [v], now: NOW }).fpyPct).toBe(0)
  })

  it('설비 가동률은 서버 누적 utilization 평균, BF 칸은 구역에서', () => {
    const k = kpis({
      equipments: {
        a: { state: 'RUN', utilization: 0.9 },
        b: { state: 'DOWN', utilization: 0.5 },
        c: { state: 'RUN', utilization: null },
      },
      zones: { BF: { zoneId: 'BF', bufferUsed: 2, bufferCapacity: 2 } },
      now: NOW,
    })
    expect(k.equipUtilPct).toBe(70)
    expect(k.equipRunPct).toBe(67)
    expect(k).toMatchObject({ bufferUsed: 2, bufferCapacity: 2 })
  })

  it('계획 진행률을 서버가 안 주면 발행된 계획 ID가 붙은 출고 차량만 센다 (계획 밖 차 제외)', () => {
    const vehicles = [
      { ...doneCar(5), planId: 'P1' },
      { ...doneCar(6), planId: 'P1' },
      { ...doneCar(7), planId: null },
      { ...doneCar(8), planId: 'OLD' },
    ]
    const plans = [
      { planId: 'P1', status: 'RELEASED', total: 14, done: null },
      { planId: 'OLD', status: 'VALIDATED', total: 3, done: null },
    ]
    const k = kpis({ vehicles, plans, now: NOW })
    expect(k).toMatchObject({ planDone: 2, planTotal: 14, done: 4 })
    expect(kpiTargets(k, settings).plan.value).toBe(14)
  })

  it('구성: 재공은 차가 있는 구역, 설비·AGV는 지금 상태 (충전은 충전 신호)', () => {
    const k = kpis({
      vehicles: [
        { status: 'IN_PROGRESS', currentZone: 'M3' },
        { status: 'IN_PROGRESS', currentZone: 'BF' },
        { status: 'IN_PROGRESS', currentZone: 'S2' },
        { status: 'IN_PROGRESS', currentZone: 'Q1' },
        { status: 'IN_PROGRESS', currentZone: null },
        { status: 'DONE', currentZone: null },
      ],
      equipments: {
        a: { state: 'RUN' },
        b: { state: 'IDLE' },
        c: { state: 'BLOCKED' },
        d: { state: 'STOP' },
        e: { state: 'DOWN' },
        f: { state: 'UNKNOWN' },
      },
      agvs: {
        x: { comm: 'OK', taskId: 't' },
        y: { comm: 'OK' },
        z: { comm: 'OK', charging: true },
        w: { comm: 'LOST', taskId: 't' },
        n: { comm: 'NONE' },
      },
      now: NOW,
    })
    expect(k.wipParts).toEqual({ main: 1, bf: 1, cell: 1, insp: 1, other: 1 })
    expect(k.equipParts).toEqual({ run: 1, idle: 2, stop: 1, down: 1 })
    expect(k.agvParts).toEqual({ busy: 1, idle: 1, charge: 1, err: 1 })
  })

  it('아무것도 없으면 모두 null', () => {
    const k = kpis({})
    expect(k).toMatchObject({ uph: null, uphBins: null, fpyPct: null, equipUtilPct: null })
  })
})

describe('kpiTargets', () => {
  it('AGV 가동률이 운영 기준 목표를 넘거나 통신 끊김이면 주의', () => {
    const ok = kpiTargets({ agvBusy: 4, agvTotal: 6, agvLost: 0 }, settings).agv
    expect(ok).toMatchObject({ value: 67, tone: 'ok', target: '80% 이하 (운영 기준)' })
    expect(ok.bar).toEqual({ pct: 67, goal: 80 })
    expect(kpiTargets({ agvBusy: 6, agvTotal: 6, agvLost: 0 }, settings).agv.tone).toBe('warning')
    expect(kpiTargets({ agvBusy: 1, agvTotal: 6, agvLost: 1 }, settings).agv.tone).toBe('warning')
  })

  it('기준이 없으면 목표 줄·목표선 없음, 값이 없으면 판단 안 함', () => {
    const t = kpiTargets({ agvBusy: 1, agvTotal: 6, fpyPct: 90, uph: 3, uphSettled: true }, null)
    expect(t.agv.target).toBeNull()
    expect(t.agv.bar.goal).toBeNull()
    expect(t.fpy).toMatchObject({ target: null, tone: null })
    expect(t.uph).toMatchObject({ target: null, tone: null, hold: '' })
    expect(kpiTargets({}, settings).agv.tone).toBeNull()
    expect(kpiTargets(null, null).equip.tone).toBeNull()
  })

  it('계획 달성: 완료/계획 %, 정상·주의는 가리지 않음', () => {
    const t = kpiTargets({ planDone: 7, planTotal: 14, done: 9 }, settings).plan
    expect(t).toMatchObject({ value: 50, done: 7, total: 14, target: '계획 14대', tone: null })
    // 계획 진행률을 서버가 안 보내면 출고 대수로
    expect(kpiTargets({ planDone: null, planTotal: 10, done: 3 }).plan.value).toBe(30)
  })

  it('시간당 생산: 정격 29대/h 미달이면 주의, 60분 전이면 판단 보류', () => {
    expect(kpiTargets({ uph: 24, uphSettled: true }, settings).uph.tone).toBe('warning')
    expect(kpiTargets({ uph: 30, uphSettled: true }, settings).uph.tone).toBe('ok')
    const hold = kpiTargets({ uph: 2, uphSettled: false }, settings).uph
    expect(hold.tone).toBeNull()
    expect(hold.hold).toMatch(/판단 보류/)
    expect(kpiTargets({ uph: 3, uphBins: [0, 0, 1, 0, 1, 1] }, settings).uph.binGoal).toBeCloseTo(
      29 / 6,
    )
  })

  it('직행률: 목표 95% 미만이면 주의, 목표는 "운영 기준"으로 표시', () => {
    const t = kpiTargets({ fpyPct: 92, fpyOk: 23, doneToday: 25 }, settings).fpy
    expect(t).toMatchObject({ tone: 'warning', target: '95% (운영 기준)', ok: 23, total: 25 })
    expect(t.bar).toEqual({ pct: 92, goal: 95 })
    expect(kpiTargets({ fpyPct: 100 }, settings).fpy.tone).toBe('ok')
    expect(kpiTargets({ fpyPct: null }, settings).fpy.tone).toBeNull()
  })

  it('재공: BF 만차면 주의, 설비: 고장 있으면 주의·누적 값이 없으면 지금 비율', () => {
    expect(kpiTargets({ wip: 6, bufferUsed: 2, bufferCapacity: 2 }).wip).toMatchObject({
      tone: 'warning',
      bf: '2/2칸',
    })
    expect(kpiTargets({ wip: 6, bufferUsed: 1, bufferCapacity: 2 }).wip.tone).toBe('ok')
    expect(kpiTargets({ wip: 6 }).wip).toMatchObject({ tone: null, bf: null })
    expect(kpiTargets({ equipKnown: 5, equipDown: 1, equipUtilPct: 70 }).equip).toMatchObject({
      tone: 'warning',
      value: 70,
      live: false,
    })
    expect(kpiTargets({ equipKnown: 5, equipDown: 0, equipRunPct: 80 }).equip).toMatchObject({
      tone: 'ok',
      value: 80,
      live: true,
    })
  })
})

describe('KpiPanel 6개', () => {
  const kpi = {
    planDone: 7,
    planTotal: 14,
    done: 9,
    uph: 24,
    uphBins: [3, 4, 5, 4, 4, 4],
    uphSettled: true,
    doneToday: 25,
    fpyOk: 23,
    fpyPct: 92,
    wip: 6,
    bufferUsed: 2,
    bufferCapacity: 2,
    equipUtilPct: 87,
    equipRunning: 13,
    equipKnown: 15,
    equipDown: 1,
    agvBusy: 6,
    agvTotal: 8,
    agvLost: 0,
    wipParts: { main: 2, bf: 2, cell: 1, insp: 1, other: 0 },
    equipParts: { run: 13, idle: 1, stop: 0, down: 1 },
    agvParts: { busy: 6, idle: 1, charge: 1, err: 0 },
  }

  it('순서·기간·큰 숫자·목표 줄·정상/주의', () => {
    const w = mount(KpiPanel, { props: { kpi, settings } })
    const ids = w.findAll('.tile').map((x) => x.attributes('data-test'))
    expect(ids).toEqual(['kpi-done', 'kpi-uph', 'kpi-fpy', 'kpi-wip', 'kpi-equip', 'kpi-agv'])
    expect(w.get('[data-test="kpi-done"]').text()).toContain('50%')
    expect(w.get('[data-test="kpi-done"]').text()).toMatch(/7\s*\/\s*14/)
    expect(w.get('[data-test="kpi-uph"]').text()).toContain('최근 60분')
    expect(w.get('[data-test="tone-uph"]').text()).toBe('주의')
    expect(w.get('[data-test="goal-uph"]').text()).toContain('29대/h')
    expect(w.findAll('[data-test="uph-bins"] .bin')).toHaveLength(6)
    expect(w.get('[data-test="kpi-fpy"]').text()).toContain('92%')
    expect(w.get('[data-test="goal-fpy"]').text()).toBe('목표 95% (운영 기준)')
    expect(w.get('[data-test="tone-fpy"]').text()).toBe('주의')
    expect(w.get('[data-test="wip-bf"]').text()).toContain('2/2')
    expect(w.findAll('[data-test="wip-bf"] .cells i.on.warn')).toHaveLength(2)
    expect(w.get('[data-test="tone-wip"]').text()).toBe('주의')
    expect(w.get('[data-test="kpi-equip"]').text()).toContain('누적')
    expect(w.get('[data-test="kpi-equip"]').text()).toContain('87%')
    expect(w.get('[data-test="tone-equip"]').text()).toBe('주의')
    expect(w.get('[data-test="kpi-agv"]').text()).toContain('75%')
    expect(w.get('[data-test="goal-agv"]').text()).toContain('80% 이하')
    expect(w.get('[data-test="tone-agv"]').text()).toBe('정상')
  })

  it('모양: 도넛 조각·목표 눈금·게이지·재공 칸 (T3-67 시안)', () => {
    const w = mount(KpiPanel, { props: { kpi, settings } })
    // 계획: 완료/남은 두 조각, 직행률: 한 번에/재작업 + 목표 눈금
    expect(w.findAll('[data-test="kpi-done"] [data-test="donut-arc"]')).toHaveLength(2)
    expect(w.findAll('[data-test="kpi-fpy"] [data-test="donut-arc"]')).toHaveLength(2)
    expect(w.find('[data-test="kpi-fpy"] [data-test="donut-goal"]').exists()).toBe(true)
    // 설비: 0인 상태(정지)는 조각 없음, AGV: 목표 눈금
    expect(w.findAll('[data-test="kpi-equip"] [data-test="donut-arc"]')).toHaveLength(3)
    expect(w.find('[data-test="kpi-agv"] [data-test="donut-goal"]').exists()).toBe(true)
    expect(w.get('[data-test="kpi-agv"]').text()).toContain('충전 1')
    // 게이지: 목표 미달이면 채움이 주의 색
    expect(w.get('[data-test="kpi-uph"] [data-test="gauge-fill"]').classes()).toContain('warn')
    // 재공: 구역마다 칸 (칸 하나 = 차 한 대)
    expect(w.findAll('[data-test="wip-main"] .cells i.on')).toHaveLength(2)
    expect(w.findAll('[data-test="wip-cell"] .cells i.on')).toHaveLength(1)
    expect(w.find('[data-test="wip-other"]').exists()).toBe(false)
  })

  it('60분 전이면 판단 보류, 값이 없으면 —', () => {
    const w = mount(KpiPanel, { props: { kpi: { ...kpi, uphSettled: false }, settings } })
    expect(w.find('[data-test="tone-uph"]').exists()).toBe(false)
    expect(w.get('[data-test="hold-uph"]').text()).toBe('판단 보류')
    const e = mount(KpiPanel, { props: { kpi: kpis({}), settings } })
    for (const id of ['kpi-done', 'kpi-uph', 'kpi-fpy', 'kpi-wip', 'kpi-equip', 'kpi-agv'])
      expect(e.get(`[data-test="${id}"]`).text()).toContain('—')
    expect(e.find('[data-test="uph-bins"]').exists()).toBe(false)
  })
})
