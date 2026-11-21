import { describe, expect, it } from 'vitest'
import { buildQuality, qualityForAi, FEW_JUDGMENTS } from '../quality'

const MIN = 60_000
const T0 = Date.parse('2026-11-20T08:00:00+09:00')
const NOW = T0 + 4 * 60 * MIN // 12:00
const period = { from: T0, to: NOW, label: '직접 입력' }
const at = (min) => T0 + min * MIN

// 판정 회차: 종료 시각 endMin(분)
const judge = (stepId, round, result, ngCode, endMin) => ({
  stepId,
  attempts: [
    {
      round,
      arrivedAt: at(endMin - 10),
      startedAt: at(endMin - 5),
      endedAt: at(endMin),
      result,
      ngCode,
    },
  ],
})
const veh = (n, steps, extra = {}) => ({
  bodyNo: `PV5-261120-${String(n).padStart(4, '0')}`,
  spec: 'CARGO',
  status: 'DONE',
  createdAt: at(0),
  finishedAt: at(100),
  reworkCount: 0,
  steps,
  ...extra,
})
// 한 단계에 회차가 둘 이상인 차량: NG 후 재작업
const reworkVeh = (n, codes, extra = {}) =>
  veh(
    n,
    [
      {
        stepId: 'Q1',
        attempts: codes.map((c, i) => ({
          round: i + 1,
          arrivedAt: at(20 + i * 10),
          startedAt: at(25 + i * 10),
          endedAt: at(30 + i * 10),
          result: c ? 'NG' : 'OK',
          ngCode: c,
        })),
      },
    ],
    { reworkCount: codes.length - 1, finishedAt: at(150), ...extra },
  )

const MASTER = [
  {
    name: 'zones',
    rows: [
      { zone_id: 'S1', zone_name: '패신저 셀', zone_type: '셀', seq: 8 },
      { zone_id: 'Q1', zone_name: '갭·단차 측정', zone_type: '검사', seq: 12 },
    ],
  },
  {
    name: 'codes',
    rows: [
      { code_group: 'NG 사유', code: 'NG05', code_name: '갭·단차 초과' },
      { code_group: 'NG 사유', code: 'NG01', code_name: '체결 불량' },
      { code_group: '판정', code: 'NG', code_name: '불합격' },
    ],
  },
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
    master: { ok: true, items: MASTER },
    ...over,
  },
})

// 완료 8대: 합격 5대(Q1 OK) + 재작업 3대(NG05→OK, NG05→NG01→OK, NG01→OK)
const fleet = () => [
  ...[1, 2, 3, 4, 5].map((n) => veh(n, [judge('Q1', 1, 'OK', null, 30 + n)])),
  reworkVeh(6, ['NG05', null], { spec: 'PASSENGER' }),
  reworkVeh(7, ['NG05', 'NG01', null]),
  reworkVeh(8, ['NG01', null]),
]

describe('buildQuality', () => {
  it('정상: 1차 합격률·NG 건수·재작업·가장 많은 NG 사유', () => {
    const r = buildQuality(data(fleet()), period)
    expect(r.status).toBe('ok')
    expect(r.kpi).toMatchObject({
      done: 8,
      clean: 5,
      firstPassPct: 62.5,
      ngTotal: 4, // NG05 ×2, NG01 ×2
      reworkVehicles: 3,
      reworkTotal: 4, // 1 + 2 + 1
    })
    expect(r.kpi.judged).toBe(5 + 2 + 3 + 2) // OK 5건 + 재작업 차량 판정 7건 = 12
    expect(r.kpi.topCode).toMatchObject({ code: 'NG01', count: 2 }) // 같은 건수면 코드 이름순
    expect(r.findings[0]).toContain('62.5%')
  })

  it('파레토: 사유별 건수·비중·누적, 이름은 기준정보', () => {
    const r = buildQuality(data(fleet()), period)
    expect(r.pareto.rows.map((x) => [x.code, x.label, x.count, x.pct, x.cumPct])).toEqual([
      ['NG01', '체결 불량', 2, 50, 50],
      ['NG05', '갭·단차 초과', 2, 50, 100],
    ])
    expect(r.pareto.top3Pct).toBe(100)
  })

  it('판정 공정별 NG율: 높은 순, 판정 20건 미만은 few', () => {
    const r = buildQuality(data(fleet()), period)
    expect(r.steps).toHaveLength(1)
    expect(r.steps[0]).toMatchObject({ id: 'Q1', n: 12, ng: 4, pct: 33.3, few: true })
    expect(FEW_JUDGMENTS).toBe(20)
  })

  it('시간대별 NG와 평균', () => {
    const r = buildQuality(data(fleet()), period)
    // 재작업 차량 NG 종료: 30분·40분(칸 0), 30분(칸 0), 30분 → 4건 모두 08시 칸
    expect(r.hourly.map((h) => h.ng)).toEqual([4, 0, 0, 0])
    expect(r.avgNg).toBe(1)
  })

  it('재작업 분포는 재작업 없는 차량을 뺀다, 리드타임 영향은 중앙값 차이', () => {
    const r = buildQuality(data(fleet()), period)
    expect(r.reworkDist).toEqual([
      { times: 1, vehicles: 2 },
      { times: 2, vehicles: 1 },
    ])
    expect(r.lead.clean).toMatchObject({ n: 5, median: 100 })
    expect(r.lead.rework).toMatchObject({ n: 3, median: 150 })
    expect(r.lead.delta).toBe(50)
  })

  it('사양 × NG 사유: 열은 파레토 순서, 완료 대비 비율', () => {
    const r = buildQuality(data(fleet()), period)
    expect(r.matrix.cols.map((c) => c.code)).toEqual(['NG01', 'NG05'])
    const cargo = r.matrix.rows.find((x) => x.spec === 'CARGO')
    expect(cargo).toMatchObject({ cells: [2, 1], total: 3, done: 7 })
    expect(cargo.pct).toBe(42.9)
    const pass = r.matrix.rows.find((x) => x.spec === 'PASSENGER')
    expect(pass).toMatchObject({ label: '패신저', cells: [0, 1], total: 1, done: 1, pct: 100 })
  })

  it('재작업이 많은 차량: NG 사유를 회차 순서로 이어 붙인다', () => {
    const r = buildQuality(data(fleet()), period)
    expect(r.reworkTable[0]).toMatchObject({
      bodyNo: 'PV5-261120-0007',
      times: 2,
      codes: ['NG05', 'NG01'],
      leadMin: 150,
    })
    expect(r.reworkTable).toHaveLength(3)
  })

  it('같은 입력을 두 번 넣거나 차체 번호가 중복돼도 결과가 같다', () => {
    const once = buildQuality(data(fleet()), period)
    const twice = buildQuality(data([...fleet(), ...fleet()]), period)
    expect(twice.kpi).toEqual(once.kpi)
    expect(twice.pareto).toEqual(once.pareto)
  })

  it('빈 값·범위 밖·진행 중·표본 부족', () => {
    const none = buildQuality(data([]), period)
    expect(none.status).toBe('none')
    expect(none.kpi.firstPassPct).toBeNull()
    expect(none.kpi.topCode).toBeNull()
    expect(none.kpi.leadDelta).toBeNull()
    expect(none.pareto.rows).toEqual([])
    expect(none.steps).toEqual([])

    // 완료 시각이 기간 밖, 진행 중인 차량은 합격률에서 뺀다. 진행 중 차량의 NG 판정은 센다
    const vs = [
      veh(1, [], { finishedAt: at(-100), createdAt: at(-200) }),
      veh(2, [judge('Q1', 1, 'NG', 'NG05', 40)], { status: 'IN_PROGRESS', finishedAt: null }),
    ]
    const r = buildQuality(data(vs), period)
    expect(r.kpi.done).toBe(0)
    expect(r.kpi.firstPassPct).toBeNull()
    expect(r.kpi.ngTotal).toBe(1)

    // 완료 4대뿐이면 표본 부족
    expect(buildQuality(data(fleet().slice(0, 4)), period).status).toBe('insufficient')
  })

  it('판정 시각이 기간 밖이거나 결과가 비어 있으면 세지 않는다', () => {
    const vs = [
      veh(1, [judge('Q1', 1, 'NG', 'NG05', -30)]), // 기간 앞
      veh(2, [
        {
          stepId: 'Q1',
          attempts: [{ round: 1, endedAt: at(40), result: null, ngCode: null }],
        },
      ]),
    ]
    const r = buildQuality(data(vs), period)
    expect(r.kpi.judged).toBe(0)
    expect(r.kpi.ngTotal).toBe(0)
  })

  it('NG인데 사유 코드가 없으면 "코드 없음"으로 센다', () => {
    const r = buildQuality(data([veh(1, [judge('S1', 1, 'NG', null, 40)])]), period)
    expect(r.pareto.rows[0]).toMatchObject({ code: '코드 없음', count: 1 })
    expect(r.matrix.cols[0].label).toBe('코드 없음')
  })

  it('원천 실패: 차량은 error, 기준정보만 실패하면 코드·공정 번호 그대로', () => {
    const err = buildQuality(data([], { vehicles: { ok: false, error: '503' } }), period)
    expect(err.status).toBe('error')
    const part = buildQuality(data(fleet(), { master: { ok: false, error: '404' } }), period)
    expect(part.pareto.rows[0].label).toBe('NG01')
    expect(part.steps[0].label).toBe('Q1')
  })

  it('AI 요약에는 차체 번호·사번이 없다', () => {
    const json = JSON.stringify(qualityForAi(buildQuality(data(fleet()), period)))
    expect(json).not.toMatch(/PV5-\d{6}-\d+/)
    expect(json).not.toMatch(/(?<!\d)\d{8}(?!\d)/)
    expect(json).toContain('"report":"quality"')
  })

  it('AI 요약에 NG율을 비교할 최소 판정 수(min_judged)를 실어, 서버 지시가 같은 값을 쓴다', () => {
    const ai = qualityForAi(buildQuality(data(fleet()), period))
    expect(ai.min_judged).toBe(FEW_JUDGMENTS)
  })
})
