import { describe, expect, it } from 'vitest'
import { MIN_SAMPLE } from '../../report'
import { buildBottleneck, bottleneckForAi, LOAD_WARN_PCT } from '../bottleneck'

const MIN = 60_000
const T0 = Date.parse('2026-11-20T08:00:00+09:00')
const NOW = T0 + 4 * 60 * MIN // 12:00
const period = { from: T0, to: NOW, label: '직접 입력' }
const at = (min) => T0 + min * MIN

// 공정 회차 한 건. wait·work 분을 주면 시각을 만든다 (도착 min, 시작 = 도착 + wait, 종료 = 시작 + work)
const att = (stepId, arriveMin, wait, work, extra = {}) => ({
  stepId,
  attempts: [
    {
      round: 1,
      arrivedAt: arriveMin == null ? null : at(arriveMin),
      startedAt: wait == null ? null : at(arriveMin + wait),
      endedAt: work == null || wait == null ? null : at(arriveMin + wait + work),
      result: 'OK',
      ngCode: null,
      ...extra,
    },
  ],
})
const veh = (n, steps, extra = {}) => ({
  bodyNo: `PV5-261120-${String(n).padStart(4, '0')}`,
  spec: 'CARGO',
  status: 'DONE',
  createdAt: at(0),
  finishedAt: at(200),
  reworkCount: 0,
  steps,
  ...extra,
})

const MASTER = [
  {
    name: 'zones',
    rows: [
      { zone_id: 'M1', zone_name: '도어 탈거', zone_type: '컨베이어', seq: 2, cycle_sec: 124 },
      {
        zone_id: 'M3',
        zone_name: '크래시패드·헤드라이닝',
        zone_type: '컨베이어',
        seq: 4,
        cycle_sec: 124,
      },
      { zone_id: 'BF', zone_name: '분기 버퍼 (2칸)', zone_type: '버퍼', seq: 7, cycle_sec: null },
      {
        zone_id: 'S4',
        zone_name: '유연 셀',
        zone_type: '셀',
        seq: 11,
        cycle_sec: '사양별 셀과 같음',
      },
    ],
  },
  { name: 'settings', rows: [{ item: 'BF 버퍼 칸 수', value: 2 }] },
]
const data = (vehicles, over = {}) => ({
  fetchedAt: NOW,
  sources: {
    vehicles: { ok: true, items: vehicles },
    master: { ok: true, items: MASTER },
    ...over,
  },
})

// M3에서 10분 기다리고 6분 작업하는 차 6대 + M1에서 1분 기다리는 차 6대
const base = () =>
  Array.from({ length: 6 }, (_, i) =>
    veh(i + 1, [att('M1', 10 + i * 20, 1, 5), att('M3', 20 + i * 20, 10, 6)]),
  )

describe('buildBottleneck', () => {
  it('정상: 대기가 가장 긴 공정, 대기+작업, 대기 비율을 계산한다', () => {
    const r = buildBottleneck(data(base()), period)
    expect(r.status).toBe('ok')
    expect(r.kpi.worst).toMatchObject({ stepId: 'M3', mean: 10, n: 6 })
    expect(r.kpi.avgWait).toBe(5.5) // (6×10 + 6×1) / 12
    expect(r.stack.map((s) => s.id)).toEqual(['M3', 'M1'])
    expect(r.stack[0]).toMatchObject({ wait: 10, work: 6, nWait: 6 })
    // 대기 66분 / (대기 66 + 작업 6×6 + 6×5 = 66 + 66)
    expect(r.kpi.waitShare).toBe(50)
    expect(r.findings[0]).toContain('M3')
  })

  it('열지도: 도착한 시간대 칸의 평균 대기, 공정은 기준정보 순서', () => {
    const r = buildBottleneck(data(base()), period)
    expect(r.heat.rows.map((x) => x.id)).toEqual(['M1', 'M3']) // seq 2, 4
    expect(r.buckets).toHaveLength(4) // 08~12시, 1시간 칸
    const m3 = r.heat.rows[1]
    // M3 도착: 20, 40, 60, 80, 100, 120분 → 08시 칸 2건, 09시 칸 3건(60·80·100분), 10시 칸 1건(120분)
    expect(m3.cells.map((c) => c.n)).toEqual([2, 3, 1, 0])
    expect(m3.cells[3].mean).toBeNull()
    expect(r.heat.max).toBe(10)
  })

  it('재작업 회차(도착 시각 null)와 시각이 빠진 구간은 대기·작업에서 뺀다', () => {
    const vs = base()
    vs.push(
      veh(7, [
        {
          stepId: 'M3',
          attempts: [
            {
              round: 1,
              arrivedAt: at(30),
              startedAt: at(40),
              endedAt: at(46),
              result: 'NG',
              ngCode: 'NG05',
            },
            {
              round: 2,
              arrivedAt: null,
              startedAt: at(100),
              endedAt: at(110),
              result: 'OK',
              ngCode: null,
            },
          ],
        },
        att('M1', 50, null, null), // 도착만 있고 시작 없음 → 대기도 작업도 못 센다
      ]),
    )
    const r = buildBottleneck(data(vs), period)
    const m3 = r.stack.find((s) => s.id === 'M3')
    expect(m3.nWait).toBe(7) // 회차 1만 7번째로 센다 (회차 2는 대기 없음)
    expect(m3.nWork).toBe(8) // 작업은 회차 2도 센다 (시작·종료 시각이 있다)
    const m1 = r.stack.find((s) => s.id === 'M1')
    expect(m1.nWait).toBe(6)
  })

  it('같은 입력을 두 번 넣거나 차체 번호가 중복돼도 결과가 같다', () => {
    const vs = base()
    const once = buildBottleneck(data(vs), period)
    const twice = buildBottleneck(data([...vs, ...vs]), period)
    expect(twice.kpi).toEqual(once.kpi)
    expect(twice.stack).toEqual(once.stack)
    expect(twice.vehicleCount).toBe(6)
    expect(buildBottleneck(data(vs), period)).toEqual(once)
  })

  it('빈 값·범위 밖·표본 부족', () => {
    const none = buildBottleneck(data([]), period)
    expect(none.status).toBe('none')
    expect(none.kpi.worst).toBeNull()
    expect(none.kpi.avgWait).toBeNull()
    expect(none.heat.rows).toEqual([])
    expect(none.longest).toEqual([])

    // 기간 밖(전날) 도착은 세지 않는다
    const old = base().map((v) => ({
      ...v,
      steps: v.steps.map((s) => ({
        ...s,
        attempts: s.attempts.map((a) => ({
          ...a,
          arrivedAt: a.arrivedAt - 24 * 60 * MIN,
          startedAt: a.startedAt - 24 * 60 * MIN,
          endedAt: a.endedAt - 24 * 60 * MIN,
        })),
      })),
    }))
    expect(buildBottleneck(data(old), period).status).toBe('none')

    // 공정마다 4건뿐이면 순위(가장 오래 기다린 공정)는 정하지 않는다
    const few = buildBottleneck(data(base().slice(0, 4)), period)
    expect(few.kpi.worst).toBeNull()
    expect(few.stack[0]).toMatchObject({ id: 'M3', wait: 10, nWait: 4 })
    // 대기 기록이 전체 5건 미만이면 보고서 전체가 표본 부족
    expect(buildBottleneck(data(base().slice(0, 2)), period).status).toBe('insufficient')
  })

  it('대기열: 도착했지만 시작하지 않은 차량 수의 시간대별 최댓값', () => {
    // M3: 08:10~08:40, 08:20~08:50, 08:30~09:10 → 08:30~08:40에 3대
    const vs = [
      veh(1, [att('M3', 10, 30, 5)]),
      veh(2, [att('M3', 20, 30, 5)]),
      veh(3, [att('M3', 30, 40, 5)]),
    ]
    const r = buildBottleneck(data(vs), period)
    expect(r.queue.peak).toMatchObject({ stepId: 'M3', n: 3 })
    expect(r.queue.steps.M3.map((q) => q.n)).toEqual([3, 1, 0, 0])
    expect(r.kpi.peakQueue.n).toBe(3)
  })

  it('지금도 기다리는 차량(시작·종료 없음)은 지금까지 대기열에 센다', () => {
    const vs = [veh(1, [att('M3', 200, null, null)], { status: 'IN_PROGRESS', finishedAt: null })]
    const r = buildBottleneck(data(vs), period)
    expect(r.queue.steps.M3[3].n).toBe(1) // 11시 칸 (도착 11:20)
    expect(r.status).toBe('none') // 대기 시간은 아직 못 잼
  })

  it('부하율 = 처리 횟수 × 사이클 시간 ÷ 기간, BF는 칸 점유율, 사이클 시간이 숫자가 아닌 공정은 뺀다', () => {
    const vs = base() // M1·M3 각 6회, 기간 4시간
    vs.push(veh(8, [att('BF', 30, 0, 60), att('S4', 100, 2, 10)]))
    const r = buildBottleneck(data(vs), period)
    const m3 = r.load.find((l) => l.id === 'M3')
    expect(m3.kind).toBe('cycle')
    expect(m3.pct).toBeCloseTo(((6 * 124) / (4 * 3600)) * 100, 1) // 5.2
    expect(m3.warn).toBe(false)
    const bf = r.load.find((l) => l.id === 'BF')
    expect(bf).toMatchObject({ kind: 'buffer', basis: '2칸' })
    expect(bf.pct).toBeCloseTo((60 / (2 * 240)) * 100, 1) // 12.5
    expect(r.load.find((l) => l.id === 'S4')).toBeUndefined()
    expect(LOAD_WARN_PCT).toBe(85)
  })

  it('부하율이 주의 기준 이상이면 warn', () => {
    // 1시간 기간에 M3를 29회 처리 → 29 × 124 / 3600 = 99.9%
    const hour = { from: T0, to: T0 + 60 * MIN, label: '직접 입력' }
    const vs = Array.from({ length: 29 }, (_, i) => veh(i + 1, [att('M3', i, 0.5, 1)]))
    const r = buildBottleneck({ ...data(vs), fetchedAt: hour.to }, hour)
    expect(r.load[0]).toMatchObject({ id: 'M3', warn: true })
    expect(r.load[0].pct).toBeGreaterThanOrEqual(85)
  })

  it('가장 오래 기다린 차량 5대는 긴 순서', () => {
    const vs = Array.from({ length: 7 }, (_, i) => veh(i + 1, [att('M3', 10 + i, i + 1, 5)]))
    const r = buildBottleneck(data(vs), period)
    expect(r.longest).toHaveLength(5)
    expect(r.longest.map((x) => x.waitMin)).toEqual([7, 6, 5, 4, 3])
    expect(r.longest[0]).toMatchObject({ stepId: 'M3', bodyNo: 'PV5-261120-0007' })
  })

  it('차량 원천이 실패하면 error, 기준정보만 실패하면 공정 번호로 보여 주고 부하율은 뺀다', () => {
    const err = buildBottleneck(data([], { vehicles: { ok: false, error: '503 서버' } }), period)
    expect(err.status).toBe('error')
    expect(err.error).toBe('503 서버')
    expect(err.coverage.find((c) => c.key === 'vehicles').ok).toBe(false)

    const part = buildBottleneck(data(base(), { master: { ok: false, error: '404' } }), period)
    expect(part.status).toBe('ok')
    expect(part.load).toEqual([])
    expect(part.stack[0].label).toBe('M3')
    expect(part.limits.some((l) => l.includes('기준정보를 받지 못해'))).toBe(true)
  })

  it('7일을 넘지 않는 긴 기간은 6시간 칸으로 묶는다', () => {
    const week = { from: T0, to: T0 + 3 * 24 * 60 * MIN, label: '직접 입력' }
    const r = buildBottleneck({ ...data(base()), fetchedAt: week.to }, week)
    expect(r.bucketHours).toBe(6)
    expect(r.buckets.length).toBeLessThanOrEqual(13)
  })

  it('AI 요약에는 차체 번호·사번이 없다', () => {
    const json = JSON.stringify(bottleneckForAi(buildBottleneck(data(base()), period)))
    expect(json).not.toMatch(/PV5-\d{6}-\d+/)
    expect(json).not.toMatch(/(?<!\d)\d{8}(?!\d)/)
    expect(json).toContain('"report":"bottleneck"')
  })

  it('AI 요약에 순위를 말할 최소 건수(min_sample)와 주의 기준을 실어, 서버 지시가 같은 값을 쓴다', () => {
    const ai = bottleneckForAi(buildBottleneck(data(base()), period))
    expect(ai.min_sample).toBe(MIN_SAMPLE)
    expect(ai.load_warn_pct).toBe(LOAD_WARN_PCT)
  })
})
