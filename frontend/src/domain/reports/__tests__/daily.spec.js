import { describe, expect, it } from 'vitest'
import { buildDaily, dailyForAi } from '../daily'

const MIN = 60_000
const T0 = Date.parse('2026-11-20T08:00:00+09:00')
const NOW = T0 + 4 * 60 * MIN // 12:00
const period = { from: T0, to: NOW, label: '직접 입력' }
const at = (min) => T0 + min * MIN

// 완료 차량: 투입 startMin, 완료 endMin (분, T0 기준)
const done = (n, startMin, endMin, extra = {}) => ({
  bodyNo: `PV5-261120-${String(n).padStart(4, '0')}`,
  spec: 'CARGO',
  status: 'DONE',
  createdAt: at(startMin),
  finishedAt: at(endMin),
  reworkCount: 0,
  steps: [],
  ...extra,
})
const plan = (total, releasedMin = 1) => ({
  planId: 'PLAN-261120-01',
  status: 'RELEASED',
  releasedAt: at(releasedMin),
  total,
})
const MASTER = [
  {
    name: 'specs',
    rows: [
      { spec_code: 'CARGO', spec_name: '카고' },
      { spec_code: 'PASSENGER', spec_name: '패신저' },
    ],
  },
]
const data = (vehicles, over = {}) => ({
  fetchedAt: NOW,
  sources: {
    vehicles: { ok: true, items: vehicles },
    plans: { ok: true, items: [plan(40)] },
    master: { ok: true, items: MASTER },
    ...over,
  },
})

// 시작 60분 전에 투입해 40분 걸린 차 N대, 완료 시각은 시간대마다 흩어 놓는다
const fleet = () => [
  done(1, 10, 50),
  done(2, 20, 70),
  done(3, 30, 80, { spec: 'PASSENGER' }),
  done(4, 70, 130),
  done(5, 80, 140, { reworkCount: 1 }),
  done(6, 100, 150, { reworkCount: 2 }),
  done(7, 150, 200, { status: 'IN_PROGRESS', finishedAt: null }),
]

describe('buildDaily', () => {
  it('정상: 완료·계획 대비·시간당·재작업', () => {
    const r = buildDaily(data(fleet()), period)
    expect(r.status).toBe('ok')
    expect(r.kpi.done).toBe(6)
    expect(r.kpi.wipNow).toBe(1)
    expect(r.plan).toMatchObject({ total: 40, ok: true })
    expect(r.kpi.planPct).toBe(15) // 6 / 40
    expect(r.kpi.perHour).toBe(1.5) // 6 / 4시간
    expect(r.kpi.planPerHour).toBe(10)
    expect(r.kpi.reworkVehicles).toBe(2)
    expect(r.kpi.reworkTotal).toBe(3)
    expect(r.kpi.reworkPct).toBe(33.3)
    expect(r.funnel).toMatchObject({ plan: 40, started: 7, done: 6, wipNow: 1 })
  })

  it('시간대별 완료·누적 완료·누적 계획선·차이', () => {
    const r = buildDaily(data(fleet()), period)
    // 완료: 08시 칸 0건(50분=08:50 → 08시 칸 1건), 계산: 50→칸0, 70·80→칸1, 130·140·150→칸2
    expect(r.hourly.map((h) => h.done)).toEqual([1, 2, 3, 0])
    expect(r.hourly.map((h) => h.cumDone)).toEqual([1, 3, 6, 6])
    expect(r.hourly.map((h) => h.planCum)).toEqual([10, 20, 30, 40])
    expect(r.hourly.map((h) => h.diff)).toEqual([-9, -17, -24, -34])
    expect(r.plan.perBucket).toBe(10)
  })

  it('리드타임: 표본이 5건 이상이면 중앙값·p90, 사양별 완료는 많은 순', () => {
    const r = buildDaily(data(fleet()), period)
    expect(r.kpi.lead.n).toBe(6)
    expect(r.kpi.lead.median).toBe(50)
    expect(r.kpi.lead.p90).not.toBeNull()
    expect(r.specs.map((s) => [s.label, s.count, s.pct])).toEqual([
      ['카고', 5, 83.3],
      ['패신저', 1, 16.7],
    ])
  })

  it('이상치는 IQR 울타리를 넘는 차량만, 긴 순서', () => {
    const vs = [...fleet(), done(8, 0, 230, { spec: 'PASSENGER' })] // 230분
    const r = buildDaily(data(vs), period)
    expect(r.outliers).toHaveLength(1)
    expect(r.outliers[0]).toMatchObject({
      bodyNo: 'PV5-261120-0008',
      specLabel: '패신저',
      min: 230,
    })
  })

  it('같은 입력을 두 번 넣거나 차체 번호가 중복돼도 결과가 같다', () => {
    const once = buildDaily(data(fleet()), period)
    const twice = buildDaily(data([...fleet(), ...fleet()]), period)
    expect(twice.kpi).toEqual(once.kpi)
    expect(twice.hourly).toEqual(once.hourly)
    expect(twice.vehicleCount).toBe(7)
  })

  it('빈 값·범위 밖·진행 중·표본 부족', () => {
    const none = buildDaily(data([]), period)
    expect(none.status).toBe('none')
    expect(none.kpi.done).toBe(0)
    expect(none.kpi.perHour).toBeNull()
    expect(none.kpi.lead.median).toBeNull()
    expect(none.specs).toEqual([])
    expect(none.findings).toEqual([])

    // 기간 밖에 끝난 차량, 아직 진행 중인 차량은 완료가 아니다
    const out = buildDaily(
      data([done(1, -600, -500), done(2, 10, null, { status: 'IN_PROGRESS', finishedAt: null })]),
      period,
    )
    expect(out.kpi.done).toBe(0)
    expect(out.kpi.wipNow).toBe(1)
    expect(out.status).toBe('none')

    // 4대뿐이면 표본 부족: 분위수·이상치는 계산하지 않는다
    const few = buildDaily(data(fleet().slice(0, 4)), period)
    expect(few.status).toBe('insufficient')
    expect(few.kpi.lead.p90).toBeNull()
    expect(few.histogram).toEqual([])
    expect(few.outliers).toEqual([])
  })

  it('계획: 기간 밖에 발행된 계획은 빼고, 없으면 계획 대비를 비운다', () => {
    const r = buildDaily(
      data(fleet(), {
        plans: {
          ok: true,
          items: [
            plan(40),
            { ...plan(50), planId: 'OLD', releasedAt: at(-1000) },
            { ...plan(9), status: 'VALIDATED' },
          ],
        },
      }),
      period,
    )
    expect(r.plan.total).toBe(40)
    expect(r.plan.ids).toEqual(['PLAN-261120-01'])

    const none = buildDaily(data(fleet(), { plans: { ok: true, items: [] } }), period)
    expect(none.plan.total).toBeNull()
    expect(none.kpi.planPct).toBeNull()
    expect(none.hourly.every((h) => h.planCum === null && h.diff === null)).toBe(true)
    expect(none.limits.some((l) => l.includes('발행된 투입 계획이 없어'))).toBe(true)
  })

  it('계획 원천만 실패해도 나머지는 계산한다 (부분 응답)', () => {
    const r = buildDaily(data(fleet(), { plans: { ok: false, error: '500' } }), period)
    expect(r.status).toBe('ok')
    expect(r.plan.ok).toBe(false)
    expect(r.kpi.planPct).toBeNull()
    expect(r.coverage.find((c) => c.key === 'plans').ok).toBe(false)
    expect(r.limits.some((l) => l.includes('투입 계획 목록을 받지 못해'))).toBe(true)
  })

  it('차량 원천이 실패하면 error', () => {
    const r = buildDaily(data([], { vehicles: { ok: false, error: '503' } }), period)
    expect(r.status).toBe('error')
    expect(r.error).toBe('503')
  })

  it('서버 재작업 횟수가 없어도 공정 회차(round ≥ 2)로 센다', () => {
    const v = done(1, 10, 50, {
      reworkCount: NaN,
      steps: [{ stepId: 'M1', attempts: [{ round: 1 }, { round: 2 }] }],
    })
    const r = buildDaily(data([v]), period)
    expect(r.kpi.reworkVehicles).toBe(1)
    expect(r.kpi.reworkTotal).toBe(1)
  })

  it('3일 기간은 6시간 칸이고 계획선은 마지막에 총량에 닿는다', () => {
    const wide = { from: T0, to: T0 + 3 * 24 * 60 * MIN, label: '직접 입력' }
    const r = buildDaily({ ...data(fleet()), fetchedAt: wide.to }, wide)
    expect(r.bucketHours).toBe(6)
    expect(r.hourly.at(-1).planCum).toBe(40)
  })

  it('AI 요약에는 차체 번호·사번이 없다', () => {
    const json = JSON.stringify(dailyForAi(buildDaily(data(fleet()), period)))
    expect(json).not.toMatch(/PV5-\d{6}-\d+/)
    expect(json).not.toMatch(/(?<!\d)\d{8}(?!\d)/)
    expect(json).toContain('"report":"daily"')
  })
})
