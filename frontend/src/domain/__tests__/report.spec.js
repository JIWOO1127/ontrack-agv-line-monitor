import { describe as group, expect, it } from 'vitest'
import {
  MIN_SAMPLE,
  STANDING_MS,
  boxStats,
  buildReport,
  describe,
  formatKst,
  histogram,
  hourlyBuckets,
  pareto,
  parseKstInput,
  quantile,
  reportForAi,
  resolvePeriod,
  startOfKstDay,
  upperFence,
} from '../report'
import { mapAlert, mapEquipment, mapVehicle } from '@/api/mappers'

const at = (s) => Date.parse(`${s}+09:00`) // KST 벽시계 → ms
const iso = (s) => `${s}+09:00`
const kst = (ms) => `${formatKst(ms).replace(' ', 'T')}:00` // ms → KST 벽시계 문자열
const NOW = at('2026-11-18T10:30:00')
const MIN = 60_000
const ok = (items) => ({ ok: true, items })
const fail = (error) => ({ ok: false, error })

// 서버 응답(snake_case)을 실제 매퍼로 바꾼 값만 쓴다
const alert = (id, o = {}) =>
  mapAlert({
    id,
    type: o.type ?? 'EQUIP_FAULT',
    level: o.level ?? 'WARNING',
    status: o.status ?? 'OPEN',
    target: o.target ?? 'M1-EQ1',
    target_kind: 'EQUIPMENT',
    opened_at: o.opened,
    updated_at: o.updated ?? o.acked ?? o.cleared ?? o.opened,
    acked_at: o.acked ?? null,
    cleared_at: o.cleared ?? null,
  })
const equip = (id, events, zone = 'M1') =>
  mapEquipment({
    equip_id: id,
    zone_id: zone,
    state: 'RUN',
    recent_events: events.map(([from, to, t]) => ({ from, to, at: iso(t) })),
  })
const vehicle = (no, o = {}) =>
  mapVehicle({
    body_no: no,
    spec: o.spec ?? 'CARGO',
    status: o.done ? 'DONE' : 'IN_PROGRESS',
    registered_at: o.registered ? iso(o.registered) : null,
    completed_at: o.done ? iso(o.done) : null,
    steps: o.steps ?? [],
  })
// 10:00 등록, m분 뒤 완료
const done = (no, m, steps) =>
  vehicle(no, {
    registered: '2026-11-18T10:00:00',
    done: kst(at('2026-11-18T10:00:00') + m * MIN),
    steps,
  })

function data(sources, fetchedAt = NOW) {
  return {
    fetchedAt,
    sources: { vehicles: ok([]), alerts: ok([]), equipments: ok([]), ...sources },
  }
}
const period1h = () => resolvePeriod({ preset: '1h' }, NOW) // 09:30 ~ 10:30

group('KST 시각', () => {
  it('입력 문자열을 브라우저 시간대와 상관없이 KST로 읽는다', () => {
    expect(parseKstInput('2026-11-18T09:00')).toBe(Date.parse('2026-11-18T00:00:00Z'))
    expect(formatKst(Date.parse('2026-11-17T15:00:00Z'))).toBe('2026-11-18 00:00')
  })
  it('없는 날짜·형식은 거부한다', () => {
    expect(parseKstInput('2026-02-30T10:00')).toBeNull()
    expect(parseKstInput('2026-11-18 10:00')).toBeNull()
    expect(parseKstInput('')).toBeNull()
  })
  it('KST 자정은 UTC 15시다', () => {
    expect(startOfKstDay(at('2026-11-18T00:10:00'))).toBe(Date.parse('2026-11-17T15:00:00Z'))
    expect(startOfKstDay(at('2026-11-17T23:59:00'))).toBe(Date.parse('2026-11-16T15:00:00Z'))
  })
})

group('기간', () => {
  it('최근 1시간·8시간·오늘', () => {
    expect(resolvePeriod({ preset: '1h' }, NOW)).toMatchObject({ from: NOW - 3600_000, to: NOW })
    expect(resolvePeriod({ preset: '8h' }, NOW).from).toBe(NOW - 8 * 3600_000)
    expect(resolvePeriod({ preset: 'today' }, NOW)).toMatchObject({
      from: at('2026-11-18T00:00:00'),
      to: NOW,
    })
  })
  it('직접 입력: 끝이 지금보다 뒤면 지금까지로 자른다', () => {
    const p = resolvePeriod(
      { preset: 'custom', from: '2026-11-18T09:00', to: '2026-11-18T12:00' },
      NOW,
    )
    expect(p).toMatchObject({ ok: true, from: at('2026-11-18T09:00:00'), to: NOW })
  })
  it('직접 입력: 순서가 틀리거나 7일을 넘거나 형식이 틀리거나 미래면 오류', () => {
    const bad = (from, to) => resolvePeriod({ preset: 'custom', from, to }, NOW)
    expect(bad('2026-11-18T10:00', '2026-11-18T09:00').ok).toBe(false)
    expect(bad('2026-11-18T10:00', '2026-11-18T10:00').ok).toBe(false)
    expect(bad('2026-11-01T00:00', '2026-11-18T00:00').error).toMatch('7일')
    expect(bad('어제', '2026-11-18T00:00').ok).toBe(false)
    expect(bad('2026-11-19T00:00', '2026-11-19T01:00').ok).toBe(false)
  })
})

group('분포 도구', () => {
  it('quantile은 선형 보간, 빈 배열은 null', () => {
    expect(quantile([1, 2, 3, 4], 0.5)).toBe(2.5)
    expect(quantile([10], 0.9)).toBe(10)
    expect(quantile([], 0.5)).toBeNull()
  })
  it(`describe: ${MIN_SAMPLE}건 미만이면 p90 없음, 숫자 아닌 값은 뺀다`, () => {
    expect(describe([3, 1, NaN, 2])).toEqual({ n: 3, median: 2, p90: null, min: 1, max: 3 })
    expect(describe([1, 2, 3, 4, 5, 6, 7, 8, 9, 10])).toEqual({
      n: 10,
      median: 5.5,
      p90: 9.1,
      min: 1,
      max: 10,
    })
    expect(describe([])).toEqual({ n: 0, median: null, p90: null, min: null, max: null })
  })
  it('upperFence = Q3 + 1.5·IQR, 표본이 적으면 null', () => {
    // [1..8]: Q1 2.75, Q3 6.25, IQR 3.5 → 11.5
    expect(upperFence([1, 2, 3, 4, 5, 6, 7, 8])).toBe(11.5)
    expect(upperFence([1, 2, 3])).toBeNull()
  })
  it('histogram: 8칸 안팎이 되는 보기 좋은 폭으로 나누고 모든 값을 담는다', () => {
    const h = histogram([3, 7, 12, 18, 25, 41]) // 범위 38분 → 5분 폭
    expect(h[0]).toMatchObject({ from: 0, to: 5 })
    expect(h.length).toBeLessThanOrEqual(9)
    expect(h.reduce((n, b) => n + b.count, 0)).toBe(6)
    expect(histogram([1, 2])).toEqual([])
  })
  it('pareto: 많은 순(같으면 이름순), 비중·누적 %, 위에서 limit개', () => {
    expect(pareto({ b: 2, a: 2, c: 6 }, 2)).toEqual([
      { key: 'c', count: 6, pct: 60, cumPct: 60 },
      { key: 'a', count: 2, pct: 20, cumPct: 80 },
    ])
  })
  it('hourlyBuckets: KST 정시로 나누고 [from, to)만 센다', () => {
    const p = { from: at('2026-11-18T08:30:00'), to: at('2026-11-18T10:15:00') }
    const b = hourlyBuckets(
      [at('2026-11-18T08:45:00'), at('2026-11-18T09:00:00'), at('2026-11-18T10:15:00')],
      p,
    )
    expect(b.map((x) => formatKst(x.hour))).toEqual([
      '2026-11-18 08:00',
      '2026-11-18 09:00',
      '2026-11-18 10:00',
    ])
    expect(b.map((x) => x.count)).toEqual([1, 1, 0])
  })
})

group('경보·정지 권고', () => {
  it('기간 안 발생만 세고 위험 수·시간당·가장 많은 시간을 낸다', () => {
    const al = [
      alert('1', { level: 'CRITICAL', opened: iso('2026-11-18T09:30:00') }), // 시작 정각: 포함
      alert('2', { opened: iso('2026-11-18T10:05:00') }),
      alert('3', { opened: iso('2026-11-18T10:10:00') }),
      alert('4', { opened: iso('2026-11-18T10:30:00') }), // 끝 정각: 제외
      alert('5', { opened: iso('2026-11-18T09:29:59') }), // 기간 앞: 제외
    ]
    const s = buildReport(data({ alerts: ok(al) }), period1h()).sections.alerts
    expect(s).toMatchObject({ status: 'ok', count: 3, critical: 1, perHour: 3 })
    expect(formatKst(s.peak.hour)).toBe('2026-11-18 10:00')
    expect(s.peak.count).toBe(2)
  })
  it('반복 경보: 같은 종류·같은 대상끼리 묶어 상위와 누적 %', () => {
    const t = iso('2026-11-18T10:00:00')
    const al = [
      alert('1', { opened: t, target: 'S2-EQ1' }),
      alert('2', { opened: t, target: 'S2-EQ1' }),
      alert('3', { opened: t, target: 'S2-EQ1' }),
      alert('4', { opened: t, type: 'COMM_LOST', target: 'AGV-B01' }),
    ]
    const s = buildReport(data({ alerts: ok(al) }), period1h()).sections.alerts
    expect(s.repeat).toEqual([
      {
        key: 'EQUIP_FAULT|S2-EQ1',
        kind: 'EQUIP_FAULT',
        target: 'S2-EQ1',
        count: 3,
        pct: 75,
        cumPct: 75,
      },
      {
        key: 'COMM_LOST|AGV-B01',
        kind: 'COMM_LOST',
        target: 'AGV-B01',
        count: 1,
        pct: 25,
        cumPct: 100,
      },
    ])
    expect(s.top5Pct).toBe(100)
  })
  it(`확인까지 시간: 중앙값은 계산하되 p90은 ${MIN_SAMPLE}건 이상만, 해제까지 시간(분)`, () => {
    const mk = (i, ackSec) =>
      alert(String(i), {
        status: 'CLEARED',
        opened: iso('2026-11-18T10:00:00'),
        acked: new Date(at('2026-11-18T10:00:00') + ackSec * 1000).toISOString(),
        cleared: iso('2026-11-18T10:12:00'),
      })
    const few = buildReport(data({ alerts: ok([mk(1, 10), mk(2, 30)]) }), period1h()).sections
      .alerts
    expect(few.ackSec).toMatchObject({ n: 2, median: 20, p90: null })
    const many = buildReport(
      data({ alerts: ok([10, 20, 30, 40, 50].map((s, i) => mk(i, s))) }),
      period1h(),
    ).sections.alerts
    expect(many.ackSec).toMatchObject({ n: 5, median: 30, p90: 46 })
    expect(many.clearMin).toMatchObject({ n: 5, median: 12 })
  })
  it('지금 미확인과 30분 넘게 열린 경보는 기간과 무관한 현재 값', () => {
    const al = [
      alert('old', { status: 'OPEN', opened: iso('2026-11-18T07:00:00') }), // 기간 밖, 210분 열림
      alert('acked', { status: 'ACKED', opened: iso('2026-11-18T09:59:00') }), // 31분
      alert('new', { status: 'OPEN', opened: iso('2026-11-18T10:20:00') }), // 10분
      alert('done', { status: 'CLEARED', opened: iso('2026-11-18T06:00:00') }),
    ]
    const s = buildReport(data({ alerts: ok(al) }), period1h()).sections.alerts
    expect(s.unackedNow).toBe(2)
    expect(s.standing.map((x) => x.openMin)).toEqual([210, 31])
    expect(s.standing[1]).toMatchObject({ state: 'ACKED', kind: 'EQUIP_FAULT' })
    expect(NOW - at('2026-11-18T10:20:00')).toBeLessThan(STANDING_MS)
  })
  it('해제 경보가 50건 꽉 찼고 가장 오래된 것이 기간 뒤면 잘렸다고 알린다', () => {
    const cleared = Array.from({ length: 50 }, (_, i) =>
      alert(`c${i}`, {
        status: 'CLEARED',
        opened: iso(`2026-11-18T10:${String(i % 30).padStart(2, '0')}:00`),
      }),
    )
    const r = buildReport(data({ alerts: ok(cleared) }), period1h())
    expect(r.sections.alerts.partial).toBe(true)
    expect(r.limits.some((l) => l.includes('50건'))).toBe(true)
    const r49 = buildReport(data({ alerts: ok(cleared.slice(0, 49)) }), period1h())
    expect(r49.sections.alerts.partial).toBe(false)
  })
})

group('설비', () => {
  it('고장 구간은 다음 기록까지, 기간 밖 부분은 자르고, 횟수는 기간 안 시작만', () => {
    const e = equip('S2-EQ1', [
      [null, 'RUN', '2026-11-18T08:00:00'],
      ['RUN', 'FAULT', '2026-11-18T09:20:00'], // 09:30~09:40 10분만 기간 안, 횟수 제외
      ['FAULT', 'RUN', '2026-11-18T09:40:00'],
      ['RUN', 'FAULT', '2026-11-18T10:00:00'], // 10:00~10:05 5분
      ['FAULT', 'RUN', '2026-11-18T10:05:00'],
    ])
    const s = buildReport(data({ equipments: ok([e]) }), period1h()).sections.equipment
    expect(s).toMatchObject({ status: 'ok', downTotalMin: 15, downEquip: 1, downCount: 1 })
    expect(s.downTop).toEqual([
      { equipId: 'S2-EQ1', zoneId: 'M1', minutes: 15, count: 1, pct: 100, cumPct: 100 },
    ])
  })
  it('마지막 기록이 고장이면 지금(조회 시각)까지로 센다', () => {
    const e = equip('M3-EQ1', [['RUN', 'FAULT', '2026-11-18T10:10:00']])
    const s = buildReport(data({ equipments: ok([e]) }), period1h()).sections.equipment
    expect(s.downTotalMin).toBe(20)
  })
  it('설비가 여럿이면 정지 시간 많은 순, 통신 끊김은 따로 센다', () => {
    const a = equip('A-EQ', [
      ['RUN', 'FAULT', '2026-11-18T10:00:00'],
      ['FAULT', 'RUN', '2026-11-18T10:30:00'],
    ])
    const b = equip('B-EQ', [
      ['RUN', 'FAULT', '2026-11-18T10:00:00'],
      ['FAULT', 'RUN', '2026-11-18T10:10:00'],
      ['RUN', 'COMM_LOST', '2026-11-18T10:15:00'],
      ['COMM_LOST', 'RUN', '2026-11-18T10:16:00'],
    ])
    const s = buildReport(data({ equipments: ok([b, a]) }), period1h()).sections.equipment
    expect(s.downTop.map((x) => [x.equipId, x.minutes, x.pct, x.cumPct])).toEqual([
      ['A-EQ', 30, 75, 75],
      ['B-EQ', 10, 25, 100],
    ])
    expect(s.commLost).toBe(1)
    expect(s.commTop).toEqual([{ key: 'B-EQ', count: 1, pct: 100, cumPct: 100 }])
  })
  it('설비 기록 20개가 꽉 찼고 가장 오래된 것이 기간 뒤면 잘렸다고 알린다', () => {
    const evs = Array.from({ length: 20 }, (_, i) => [
      'RUN',
      i % 2 ? 'RUN' : 'IDLE',
      `2026-11-18T10:${String(i).padStart(2, '0')}:00`,
    ])
    const r = buildReport(data({ equipments: ok([equip('X', evs)]) }), period1h())
    expect(r.sections.equipment.partial).toBe(true)
    expect(r.limits.some((l) => l.includes('20개'))).toBe(true)
  })
  it('고장·통신 끊김이 없으면 집계 없음', () => {
    const e = equip('Y', [['RUN', 'IDLE', '2026-11-18T10:00:00']])
    expect(buildReport(data({ equipments: ok([e]) }), period1h()).sections.equipment.status).toBe(
      'none',
    )
  })
})

group('차량 흐름', () => {
  it('기간 안 완료 대수·리드타임 분포·IQR 이상치', () => {
    const vs = [5, 6, 7, 8, 9, 10, 28].map((m, i) => done(`PV5-261118-000${i}`, m))
    vs.push(vehicle('PV5-261118-0099', { registered: '2026-11-18T10:00:00' })) // 진행 중
    const fl = buildReport(data({ vehicles: ok(vs) }), period1h()).sections.flow
    expect(fl).toMatchObject({ status: 'ok', completed: 7, started: 8, wipNow: 1, perHour: 7 })
    expect(fl.lead).toMatchObject({ n: 7, median: 8, min: 5, max: 28 })
    expect(fl.fenceMin).toBe(14) // Q1 6.5, Q3 9.5 → 9.5 + 1.5×3
    expect(fl.outliers).toEqual([{ bodyNo: 'PV5-261118-0006', spec: 'CARGO', min: 28 }])
    expect(fl.histogram.reduce((n, b) => n + b.count, 0)).toBe(7)
  })
  it(`완료가 ${MIN_SAMPLE}대 미만이면 표본 부족, 이상치를 말하지 않는다`, () => {
    const fl = buildReport(data({ vehicles: ok([done('A', 5), done('B', 10)]) }), period1h())
      .sections.flow
    expect(fl.status).toBe('insufficient')
    expect(fl.fenceMin).toBeNull()
    expect(fl.outliers).toEqual([])
    expect(fl.histogram).toEqual([])
  })
  it('공정별 머문 시간(도착~끝, 끝이 기간 안)과 재작업(회차 2 이상)', () => {
    const steps = [
      {
        step_id: 'S2',
        round: 1,
        arrived_at: iso('2026-11-18T10:00:00'),
        started_at: iso('2026-11-18T10:01:00'),
        ended_at: iso('2026-11-18T10:10:00'),
        result: 'NG',
      },
      {
        step_id: 'S2',
        round: 2,
        started_at: iso('2026-11-18T10:11:00'),
        ended_at: iso('2026-11-18T10:15:00'),
        result: 'OK',
      },
      {
        step_id: 'Q1',
        round: 1,
        arrived_at: iso('2026-11-18T10:16:00'),
        ended_at: iso('2026-11-18T10:18:00'),
        result: 'OK',
      },
      {
        step_id: 'IN',
        round: 1,
        arrived_at: iso('2026-11-18T08:00:00'),
        ended_at: iso('2026-11-18T08:10:00'), // 기간 밖
      },
    ]
    const fl = buildReport(data({ vehicles: ok([vehicle('V', { steps })]) }), period1h()).sections
      .flow
    // S2: 10분(도착~끝), 4분(재작업 회차, 도착 없음 → 시작~끝) → 중앙값 7
    expect(fl.steps.map((x) => [x.stepId, x.median, x.n, x.rework])).toEqual([
      ['S2', 7, 2, 1],
      ['Q1', 2, 1, 0],
    ])
    expect(fl.reworkTotal).toBe(1)
  })
})

group('부분·오류 응답과 빈 데이터', () => {
  it('원천 하나가 실패해도 나머지는 집계하고, 실패한 칸은 조회 실패', () => {
    const al = [alert('1', { opened: iso('2026-11-18T10:00:00') })]
    const r = buildReport(data({ vehicles: fail('권한이 없습니다.'), alerts: ok(al) }), period1h())
    expect(r.sections.flow).toEqual({ status: 'error', error: '권한이 없습니다.' })
    expect(r.sections.alerts.count).toBe(1)
    expect(r.coverage.find((c) => c.key === 'vehicles')).toMatchObject({ ok: false, count: null })
    expect(r.coverage.map((c) => c.key)).toEqual(['alerts', 'equipments', 'vehicles'])
  })
  it('모두 실패해도 보고서는 만들어지고 요약은 비어 있다', () => {
    const r = buildReport(
      data({ vehicles: fail('x'), alerts: fail('y'), equipments: fail('z') }),
      period1h(),
    )
    for (const k of ['alerts', 'equipment', 'flow']) expect(r.sections[k].status).toBe('error')
    expect(r.findings).toEqual([])
    expect(reportForAi(r).alerts).toEqual({ status: 'error' })
  })
  it('모두 비면 집계 없음, 요약 없음, 최신·처음 시각 없음', () => {
    const r = buildReport(data({}), period1h())
    for (const k of ['alerts', 'equipment', 'flow']) expect(r.sections[k].status).toBe('none')
    expect(r.findings).toEqual([])
    expect(r.latestDataAt).toBeNull()
    expect(r.firstDataAt).toBeNull()
  })
  it('기록이 기간 시작보다 1시간 넘게 늦게 시작하면 한계에 적는다', () => {
    const p = resolvePeriod({ preset: '8h' }, NOW) // 02:30 ~ 10:30
    const al = [alert('1', { opened: iso('2026-11-18T09:00:00') })]
    const r = buildReport(data({ alerts: ok(al) }), p)
    expect(formatKst(r.firstDataAt)).toBe('2026-11-18 09:00')
    expect(r.limits.some((l) => l.includes('기록은 2026-11-18 09:00부터'))).toBe(true)
    const r1 = buildReport(data({ alerts: ok(al) }), period1h())
    expect(r1.limits.some((l) => l.includes('부터 있습니다'))).toBe(false)
  })
  it('데이터 최신 시각은 조회 시각 이전 사건 중 가장 늦은 것', () => {
    const al = [
      alert('1', { opened: iso('2026-11-18T10:20:00') }),
      alert('2', { opened: iso('2026-11-18T11:00:00') }), // 조회 시각 뒤 → 뺀다
    ]
    expect(buildReport(data({ alerts: ok(al) }), period1h()).latestDataAt).toBe(
      at('2026-11-18T10:20:00'),
    )
  })
  it('같은 입력이면 같은 보고서 (결정론)', () => {
    const d = data({
      alerts: ok([alert('1', { opened: iso('2026-11-18T10:00:00') })]),
      vehicles: ok([done('A', 5)]),
    })
    expect(buildReport(d, period1h())).toEqual(buildReport(d, period1h()))
  })
})

group('요약(findings)', () => {
  it('경보·반복·확인·현재·설비·리드타임·공정을 수치로 적는다', () => {
    const t = iso('2026-11-18T10:05:00')
    const al = [
      alert('1', { opened: t, target: 'S2-EQ1', level: 'CRITICAL' }),
      alert('2', { opened: t, target: 'S2-EQ1' }),
    ]
    const e = equip('S2-EQ1', [
      ['RUN', 'FAULT', '2026-11-18T10:00:00'],
      ['FAULT', 'RUN', '2026-11-18T10:06:00'],
    ])
    const steps = [
      {
        step_id: 'S2',
        round: 1,
        arrived_at: iso('2026-11-18T10:00:00'),
        ended_at: iso('2026-11-18T10:04:00'),
      },
    ]
    const vs = [5, 6, 7, 8, 9].map((m, i) => done(`V${i}`, m, i === 0 ? steps : []))
    const f = buildReport(
      data({ alerts: ok(al), equipments: ok([e]), vehicles: ok(vs) }),
      period1h(),
    ).findings
    expect(f).toContain('경보 2건(위험 1건), 시간당 2건, 가장 많은 시간 10:00(2건).')
    expect(f).toContain('반복 경보 1위는 설비 고장 · S2-EQ1 2건(100%).')
    expect(f).toContain('지금 미확인 2건, 30분 넘게 열린 경보 0건.')
    expect(f).toContain('설비 고장 정지 합계 6분(1대), 가장 긴 설비 S2-EQ1 6분.')
    expect(f).toContain('차량 리드타임 중앙값 7분(p90 8.6분), 이상치 0대.')
    expect(f).toContain('머문 시간이 가장 긴 공정 S2(중앙값 4분).')
  })
})

group('AI 해석에 보낼 요약', () => {
  it('수치·종류 이름·한계만 담고 차체 번호·설비 ID·경보 대상·8자리 숫자는 없다', () => {
    const t = iso('2026-11-18T10:05:00') // 25분 전: 아직 '오래 열린 경보' 아님
    const al = [
      alert('1', { opened: t, target: 'S2-EQ1' }),
      alert('2', { opened: t, target: 'AGV-B01', type: 'COMM_LOST' }),
      alert('3', { status: 'ACKED', opened: iso('2026-11-18T09:00:00'), target: 'M4-EQ2' }),
    ]
    const e = equip('M3-EQ1', [
      ['RUN', 'FAULT', '2026-11-18T10:00:00'],
      ['FAULT', 'RUN', '2026-11-18T10:06:00'],
    ])
    const vs = [5, 6, 7, 8, 25].map((m, i) => done(`PV5-261118-000${i}`, m))
    const r = buildReport(
      data({ alerts: ok(al), equipments: ok([e]), vehicles: ok(vs) }),
      period1h(),
    )
    const ai = reportForAi(r)
    const text = JSON.stringify(ai)
    for (const id of ['PV5-261118', 'S2-EQ1', 'AGV-B01', 'M4-EQ2', 'M3-EQ1'])
      expect(text).not.toContain(id)
    expect(text).not.toMatch(/(?<!\d)\d{8}(?!\d)/)
    expect(ai).not.toHaveProperty('findings')
    expect(ai.report).toBe('ops') // 서버가 이 값으로 보고서에 맞는 지시를 고른다
    expect(ai.period).toEqual({
      from: '2026-11-18T09:30:00+09:00',
      to: '2026-11-18T10:30:00+09:00',
      hours: 1,
    })
    expect(ai.alerts.repeat_top.map((x) => x.kind)).toEqual(['통신 끊김', '설비 고장'])
    expect(ai.equipment).toMatchObject({ down_total_min: 6, down_equipment_count: 1 })
    expect(ai.vehicle_flow).toMatchObject({ completed: 5, outlier_count: 1 })
    expect(ai.now_snapshot).toEqual({
      unacked_alerts: 2,
      standing_alerts: 1,
      vehicles_in_progress: 0,
    })
    expect(ai.limits).toEqual(r.limits)
  })
  it('조회 실패한 영역은 status만, 현재 값은 null', () => {
    const ai = reportForAi(buildReport(data({ vehicles: fail('끊김') }), period1h()))
    expect(ai.vehicle_flow).toEqual({ status: 'error' })
    expect(ai.now_snapshot.vehicles_in_progress).toBeNull()
  })
})

group('차트용 값', () => {
  it('boxStats: 다섯 수 요약, 5건 미만이면 null', () => {
    expect(boxStats([1, 2, 3, 4, 5])).toEqual({ min: 1, q1: 2, median: 3, q3: 4, max: 5 })
    expect(boxStats([1, 2, 3, 4])).toBeNull()
    expect(boxStats([])).toBeNull()
  })

  it('경보: 시간대별 위험/그 밖 건수는 hourly와 합이 같다', () => {
    const al = [
      alert('a', { level: 'CRITICAL', opened: iso('2026-11-18T09:40:00') }),
      alert('b', { level: 'WARNING', opened: iso('2026-11-18T09:50:00') }),
      alert('c', { level: 'CRITICAL', opened: iso('2026-11-18T10:05:00') }),
    ]
    const s = buildReport(data({ alerts: ok(al) }), period1h()).sections.alerts
    expect(s.hourlyByLevel.map((h) => [formatKst(h.hour).slice(11), h.critical, h.other])).toEqual([
      ['09:00', 1, 1],
      ['10:00', 1, 0],
    ])
    s.hourly.forEach((h, i) =>
      expect(s.hourlyByLevel[i].critical + s.hourlyByLevel[i].other).toBe(h.count),
    )
    expect(s.ackBox).toBeNull() // 확인 표본 0건
  })

  it('경보: 확인까지 5건 이상이면 상자 그림 값', () => {
    const al = [60, 120, 180, 240, 300].map((sec, i) =>
      alert(`k${i}`, {
        status: 'ACKED',
        opened: iso('2026-11-18T10:00:00'),
        acked: iso(kst(at('2026-11-18T10:00:00') + sec * 1000)),
      }),
    )
    const s = buildReport(data({ alerts: ok(al) }), period1h()).sections.alerts
    expect(s.ackBox).toEqual({ min: 60, q1: 120, median: 180, q3: 240, max: 300 })
  })

  it('설비: 타임라인은 정지 긴 순, 기간으로 자른 고장 구간', () => {
    const eqs = [
      equip('A', [
        ['RUN', 'FAULT', '2026-11-18T09:00:00'], // 기간 시작(09:30) 앞에서 시작 → 09:30부터
        ['FAULT', 'RUN', '2026-11-18T09:40:00'],
      ]),
      equip('B', [
        ['RUN', 'FAULT', '2026-11-18T10:00:00'],
        ['FAULT', 'RUN', '2026-11-18T10:20:00'],
      ]),
    ]
    const eq = buildReport(data({ equipments: ok(eqs) }), period1h()).sections.equipment
    expect(eq.timeline.map((r) => [r.equipId, r.minutes])).toEqual([
      ['B', 20],
      ['A', 10],
    ])
    expect(eq.timeline[1].intervals).toEqual([
      { from: at('2026-11-18T09:30:00'), to: at('2026-11-18T09:40:00') },
    ])
  })

  it('차량 흐름: 공정별 상자 그림은 5회 이상일 때만', () => {
    const step = (m) => [
      {
        step_id: 'S2',
        round: 1,
        arrived_at: iso('2026-11-18T10:00:00'),
        ended_at: iso(kst(at('2026-11-18T10:00:00') + m * MIN)),
        result: 'OK',
      },
    ]
    const vs = [4, 6, 8, 10, 12].map((m, i) => done(`V${i}`, 20, step(m)))
    const fl = buildReport(data({ vehicles: ok(vs) }), period1h()).sections.flow
    expect(fl.steps[0].box).toEqual({ min: 4, q1: 6, median: 8, q3: 10, max: 12 })
    expect(fl.leadBox).toEqual({ min: 20, q1: 20, median: 20, q3: 20, max: 20 })
    const one = buildReport(data({ vehicles: ok(vs.slice(0, 1)) }), period1h()).sections.flow
    expect(one.steps[0].box).toBeNull()
  })
})
