import { describe, expect, it } from 'vitest'
import {
  durText,
  equipZoneMap,
  filterAlerts,
  filterEquipEvents,
  filterVehicles,
  flattenEquipEvents,
  resolveSec,
  resolveSummary,
  sortAlerts,
  sortVehicles,
  vehicleReworks,
} from '../history'

const T = Date.parse('2026-11-16T10:00:00+09:00')
const alert = (o) => ({
  id: '1',
  kind: 'EQUIP_FAULT',
  level: 'CRITICAL',
  state: 'CLEARED',
  target: 'Q-CV1',
  openedAt: T,
  updatedAt: T,
  clearedAt: null,
  ...o,
})

describe('해소 시간', () => {
  it('해제 − 발생(초)', () => {
    expect(resolveSec(alert({ clearedAt: T + 95_000 }))).toBe(95)
  })
  it('열려 있거나 시각이 없으면 null', () => {
    expect(resolveSec(alert({ state: 'OPEN' }))).toBeNull()
    expect(resolveSec(alert({ openedAt: null, clearedAt: T }))).toBeNull()
    expect(resolveSec(null)).toBeNull()
  })
  it('시계가 어긋나 해제가 발생보다 앞이면 0', () => {
    expect(resolveSec(alert({ clearedAt: T - 1000 }))).toBe(0)
  })
  it('글자: 초·분·시간', () => {
    expect(durText(45.9)).toBe('45초')
    expect(durText(185)).toBe('3분 05초')
    expect(durText(3720)).toBe('1시간 02분')
    expect(durText(null)).toBe('—')
  })
  it('요약은 해제된 것만 센다, 비면 null', () => {
    const s = resolveSummary([
      alert({ clearedAt: T + 60_000 }),
      alert({ clearedAt: T + 120_000 }),
      alert({ state: 'OPEN' }),
    ])
    expect(s).toEqual({ count: 2, avgSec: 90, maxSec: 120 })
    expect(resolveSummary([])).toEqual({ count: 0, avgSec: null, maxSec: null })
  })
})

describe('경보 정렬·거르기', () => {
  const list = [
    alert({ id: 'a', openedAt: T, target: 'BF', kind: 'LINE_STOP_RISK', state: 'OPEN' }),
    alert({ id: 'b', openedAt: T + 5000, target: 'Q-CV1', kind: 'INV_TRIP' }),
    alert({ id: 'c', openedAt: null, updatedAt: T + 1000, target: 'AGV-B01', kind: 'COMM_LOST' }),
  ]
  it('발생 최신순, 발생 시각이 없으면 마지막 변경 시각', () => {
    expect(sortAlerts(list).map((a) => a.id)).toEqual(['b', 'c', 'a'])
  })
  it('상태·종류·대상(대소문자 무시)', () => {
    expect(filterAlerts(list, { state: 'OPEN' }).map((a) => a.id)).toEqual(['a'])
    expect(filterAlerts(list, { kind: 'INV_TRIP' }).map((a) => a.id)).toEqual(['b'])
    expect(filterAlerts(list, { text: ' agv ' }).map((a) => a.id)).toEqual(['c'])
    expect(filterAlerts(list, {})).toHaveLength(3)
    expect(filterAlerts(null, {})).toEqual([])
  })
})

describe('설비 이벤트', () => {
  const eq = [
    {
      equipId: 'M1-EQ1',
      zoneId: 'M1',
      recentEvents: [
        { ts: T + 2000, type: 'FAULT', detail: 'RUN → FAULT · E-102' },
        { ts: T, type: 'RUN', detail: '처음 RUN' },
      ],
    },
    { equipId: 'Q-CV1', zoneId: 'Q', recentEvents: [{ ts: T + 1000, type: 'STOP', detail: '' }] },
    { equipId: 'CHA-EQ1', zoneId: 'CHA', recentEvents: [] },
  ]
  it('설비를 펼쳐 최신순 한 표로', () => {
    const rows = flattenEquipEvents(eq)
    expect(rows.map((r) => [r.equipId, r.type])).toEqual([
      ['M1-EQ1', 'FAULT'],
      ['Q-CV1', 'STOP'],
      ['M1-EQ1', 'RUN'],
    ])
    expect(new Set(rows.map((r) => r.key)).size).toBe(3)
  })
  it('설비·구역·고장만', () => {
    const rows = flattenEquipEvents(eq)
    expect(filterEquipEvents(rows, { equipId: 'Q-CV1' })).toHaveLength(1)
    expect(filterEquipEvents(rows, { zoneId: 'M1' })).toHaveLength(2)
    expect(filterEquipEvents(rows, { faultOnly: true }).map((r) => r.type)).toEqual(['FAULT'])
  })
  it('빈 목록', () => {
    expect(flattenEquipEvents(null)).toEqual([])
  })
  it('서버 응답에 구역이 없으면 기준정보 설비 시트에서 채운다', () => {
    const zoneOf = equipZoneMap({
      equipment: { rows: [{ equip_id: 'X-EQ1', zone_id: 'M3' }, { equip_id: '' }] },
    })
    expect(zoneOf).toEqual({ 'X-EQ1': 'M3' })
    const rows = flattenEquipEvents(
      [{ equipId: 'X-EQ1', recentEvents: [{ ts: T, type: 'RUN' }] }],
      zoneOf,
    )
    expect(rows[0].zoneId).toBe('M3')
    expect(equipZoneMap(null)).toEqual({})
  })
})

describe('차량', () => {
  const v = (o) => ({
    bodyNo: 'PV5-1',
    spec: 'CARGO',
    status: 'IN_PROGRESS',
    planId: null,
    createdAt: T,
    steps: [],
    reworkCount: null,
    ...o,
  })
  it('재작업 횟수: 서버 값이 먼저, 없으면 회차로', () => {
    expect(vehicleReworks(v({ reworkCount: 2 }))).toBe(2)
    expect(vehicleReworks(v({ steps: [{ attempts: [{}, {}] }, { attempts: [{}] }] }))).toBe(1)
    expect(vehicleReworks(v())).toBe(0)
  })
  it('투입 최신순, 투입 시각 없는 차는 뒤로', () => {
    const list = [
      v({ bodyNo: 'A', createdAt: T }),
      v({ bodyNo: 'B', createdAt: null }),
      v({ bodyNo: 'C', createdAt: T + 1 }),
    ]
    expect(sortVehicles(list).map((x) => x.bodyNo)).toEqual(['C', 'A', 'B'])
  })
  it('상태·사양·검색(차체 번호·계획 ID)·재작업만', () => {
    const list = [
      v({ bodyNo: 'PV5-261116-0001', planId: 'PLAN-01', status: 'DONE' }),
      v({ bodyNo: 'PV5-261116-0002', spec: 'WAV', reworkCount: 1 }),
    ]
    expect(filterVehicles(list, { status: 'DONE' })).toHaveLength(1)
    expect(filterVehicles(list, { spec: 'WAV' })[0].bodyNo).toBe('PV5-261116-0002')
    expect(filterVehicles(list, { text: 'plan-01' })[0].bodyNo).toBe('PV5-261116-0001')
    expect(filterVehicles(list, { text: '0002' })).toHaveLength(1)
    expect(filterVehicles(list, { reworkOnly: true })[0].bodyNo).toBe('PV5-261116-0002')
  })
})
