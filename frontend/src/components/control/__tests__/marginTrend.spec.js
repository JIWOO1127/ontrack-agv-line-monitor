// @vitest-environment node
import { describe, expect, it } from 'vitest'
import {
  PRIMARY_CAUSE_LABEL,
  Y_MAX,
  Y_MIN,
  buildTrend,
  primaryCauseLabel,
  splitPrimaryCause,
} from '../marginTrend'
import { kstDayRange, kstIso } from '@/api/kstTime'

const T0 = Date.parse('2026-11-21T10:00:00+09:00')
const row = (sec, o = {}) => ({
  at: T0 + sec * 1000,
  marginS: 56,
  marginState: 'NUMBER',
  ...o,
})
const opts = { fromMs: T0, toMs: T0 + 60_000, width: 120, height: 100 }

describe('원인 이름 (운영 기준 "정지 권고 원인 후보" 문구)', () => {
  it('7가지 결정 원인을 한국어 이름으로, AGV 쪽 세 가지는 서로 다르게', () => {
    expect(PRIMARY_CAUSE_LABEL).toEqual({
      CELL_FULL: '목적 셀 만차',
      CELL_FAULT: '셀 고장',
      KIT_SHORTAGE: '셀 키트 결품',
      AGV_SHORTAGE: '차체 AGV 부족',
      AGV_STALLED: 'AGV 진행 없음',
      AGV_COMM_LOST: 'AGV 통신 끊김',
      UNKNOWN: '판단 불가',
    })
    expect(primaryCauseLabel('모르는값')).toBeNull()
    expect(primaryCauseLabel(null)).toBeNull()
  })
})

describe('결정 원인 줄 고르기 splitPrimaryCause', () => {
  const entries = [
    { c: 'S2 셀 작업 중', i: 0 },
    { c: '쉬는 차체 AGV 없음', i: 1 },
    { c: 'S3 셀 키트 결품', i: 2 },
  ]
  const codes = ['CELL_FULL', 'BODY_AGV_SHORTAGE', 'KIT_SHORTAGE']

  it('AGV 쪽 결정 원인은 BODY_AGV_SHORTAGE 줄을 맨 위로', () => {
    for (const pc of ['AGV_SHORTAGE', 'AGV_STALLED', 'AGV_COMM_LOST', 'UNKNOWN']) {
      const r = splitPrimaryCause(pc, entries, codes)
      expect(r.label).toBe(PRIMARY_CAUSE_LABEL[pc])
      expect(r.primary).toEqual(entries[1])
      expect(r.rest).toEqual([entries[0], entries[2]])
    }
  })

  it('셀 쪽은 같은 코드 줄. 여러 줄이 맞으면 첫 줄(서버가 영향 큰 순서로 보냄)', () => {
    const two = [...entries, { c: 'S4 셀 키트 결품', i: 3 }]
    const r = splitPrimaryCause('KIT_SHORTAGE', two, [...codes, 'KIT_SHORTAGE'])
    expect(r.primary).toEqual(entries[2])
    expect(r.rest.map((e) => e.i)).toEqual([0, 1, 3])
  })

  it('맞는 줄이 없으면 이름만, 줄 순서는 그대로', () => {
    const r = splitPrimaryCause('CELL_FAULT', entries, codes)
    expect(r).toEqual({ label: '셀 고장', primary: null, rest: entries })
  })

  it('결정 원인이 없거나 모르는 값이면 강조하지 않음(label null)', () => {
    expect(splitPrimaryCause(null, entries, codes)).toEqual({
      label: null,
      primary: null,
      rest: entries,
    })
    expect(splitPrimaryCause('NEW_CAUSE', entries, codes).label).toBeNull()
    expect(splitPrimaryCause(undefined, entries, undefined).rest).toEqual(entries)
  })
})

describe('KST 시각 문자열', () => {
  it('오프셋 +09:00 을 붙인 ISO (실행 PC 시간대와 무관)', () => {
    expect(kstIso(Date.parse('2026-11-21T00:30:05Z'))).toBe('2026-11-21T09:30:05+09:00')
    expect(kstIso(Date.parse('2026-11-21T15:00:00Z'))).toBe('2026-11-22T00:00:00+09:00')
  })

  it('오늘 = KST 00:00 ~ 다음 날 00:00', () => {
    // UTC 로는 11/20 16:00 이지만 KST 로는 11/21 01:00
    const [from, to] = kstDayRange(Date.parse('2026-11-20T16:00:00Z'))
    expect(kstIso(from)).toBe('2026-11-21T00:00:00+09:00')
    expect(kstIso(to)).toBe('2026-11-22T00:00:00+09:00')
  })
})

describe('여유시간 추이 buildTrend', () => {
  it('기준선: 0초(위험)·124초(주의)의 y 위치', () => {
    const t = buildTrend([], opts)
    const y = (v) => ((Y_MAX - v) / (Y_MAX - Y_MIN)) * 100
    expect(t.refs.critical).toBeCloseTo(y(0))
    expect(t.refs.warning).toBeCloseTo(y(124))
    expect(t.refs.warning).toBeLessThan(t.refs.critical) // 위가 여유 많음
  })

  it('5초 칸이 이어지면 한 선, 빈칸(행 없음)에서 끊는다', () => {
    const t = buildTrend([row(0), row(5), row(10), row(25), row(30)], opts)
    expect(t.segments).toHaveLength(2)
    expect(t.segments[0]).toHaveLength(3)
    expect(t.segments[1]).toHaveLength(2)
    expect(t.segments[0][0].x).toBe(0)
    expect(t.segments[1][0].x).toBe(50) // 25초 / 60초 × 120
  })

  it('숫자가 아닌 상태는 점이 아니라 구간. 같은 상태가 이어지면 한 구간', () => {
    const items = [
      row(0),
      row(5, { marginS: null, marginState: 'CANNOT_CLEAR' }),
      row(10, { marginS: null, marginState: 'CANNOT_CLEAR' }),
      row(15, { marginS: null, marginState: 'NO_RISK' }),
      row(20, { marginS: null, marginState: 'UNKNOWN' }),
      row(30, { marginS: null, marginState: 'UNKNOWN' }), // 25초 빈칸 → 따로
      row(35),
    ]
    const t = buildTrend(items, opts)
    expect(t.bands).toEqual([
      { state: 'CANNOT_CLEAR', x: 10, w: 20 },
      { state: 'NO_RISK', x: 30, w: 10 },
      { state: 'UNKNOWN', x: 40, w: 10 },
      { state: 'UNKNOWN', x: 60, w: 10 },
    ])
    // 구간 앞뒤의 숫자 점은 서로 잇지 않는다
    expect(t.segments).toHaveLength(2)
    expect(t.segments.every((s) => s.length === 1)).toBe(true)
  })

  it('기간 밖 행·모르는 상태는 버리고, 범위를 넘는 값은 위아래 끝에 붙인다', () => {
    const t = buildTrend(
      [
        row(-5),
        row(0, { marginS: 9999 }),
        row(5, { marginS: -9999 }),
        row(10, { marginState: '이상' }),
        row(60),
      ],
      opts,
    )
    expect(t.segments).toEqual([
      [
        { x: 0, y: 0 },
        { x: 10, y: 100 },
      ],
    ])
  })

  it('같은 응답을 두 번 넣어도 결과가 같다', () => {
    const items = [row(0), row(5, { marginS: -10 }), row(15, { marginState: 'NO_RISK' })]
    expect(buildTrend(items, opts)).toEqual(buildTrend(structuredClone(items), opts))
  })

  it('순서가 섞여 와도 시각 순으로 그린다', () => {
    const t = buildTrend([row(10), row(0), row(5)], opts)
    expect(t.segments[0].map((p) => p.x)).toEqual([0, 10, 20])
  })
})
