import { describe, expect, it } from 'vitest'
import { buildLayout } from '../master/adapter'
import { loadGithubSheets } from '../master/__tests__/loadMaster'
import { chargerInfo, chargerZoneIds, isCharging } from '../chargers'

const L = buildLayout(loadGithubSheets())
const slotsOf = (zoneId) =>
  Object.values(L.STATIONS)
    .filter((s) => s.zoneId === zoneId && /충전/.test(s.type))
    .sort((a, b) => a.id.localeCompare(b.id))

describe('충전소 카드 계산', () => {
  it('충전 구역은 CH-A·CH-B, 충전소가 아니면 null', () => {
    expect(chargerZoneIds(L).sort()).toEqual(['CH-A', 'CH-B'])
    expect(chargerInfo(L, 'S1', {}, {})).toBeNull()
    expect(chargerInfo(null, 'CH-A', {}, {})).toBeNull()
  })

  it('자리별 AGV·충전 중·오는 중, 기준은 기준정보', () => {
    const [s1, s2] = slotsOf('CH-A')
    const n1 = L.nodeById[s1.nodeId]
    const agvs = {
      'AGV-P01': { agvId: 'AGV-P01', x: n1.x + 0.3, y: n1.y, driving: false, batteryPct: 18.4 },
      'AGV-P02': { agvId: 'AGV-P02', x: 0, y: 0, driving: true, batteryPct: 19 },
    }
    const tasks = {
      T9: {
        taskId: 'T9',
        type: 'CHARGE',
        status: 'TO_DROPOFF',
        agvId: 'AGV-P02',
        toStation: s2.id,
      },
      T8: { taskId: 'T8', type: 'CHARGE', status: 'COMPLETED', agvId: 'AGV-P03', toStation: s2.id },
    }
    const info = chargerInfo(L, 'CH-A', agvs, tasks)
    expect(info.agvKind).toBe('PART')
    expect(info.slots.map((s) => s.stationId)).toEqual([s1.id, s2.id])
    expect(info.slots[0].agv).toMatchObject({
      agvId: 'AGV-P01',
      battery: 18,
      charging: true,
      low: true,
    })
    expect(info.slots[1].agv).toBeNull()
    expect(info.coming).toEqual([{ agvId: 'AGV-P02', taskId: 'T9', stationId: s2.id, battery: 19 }])
    expect(info.batteryLow).toBe(L.SETTINGS.batteryLow)
    expect(info.batteryFull).toBe(L.SETTINGS.batteryFull)
    expect(info.chargers.length).toBeGreaterThan(0)
  })

  it('서버 charging 값이 오면 그것을 따른다, 끊긴 AGV는 자리에 안 보임', () => {
    expect(isCharging({ charging: false, errors: [{ code: 'CHARGING' }] })).toBe(false)
    expect(isCharging({ charging: null, errors: [{ code: 'CHARGING' }] })).toBe(true)
    const [s1] = slotsOf('CH-A')
    const n1 = L.nodeById[s1.nodeId]
    const at = { x: n1.x, y: n1.y, driving: false, batteryPct: 50 }
    const off = chargerInfo(L, 'CH-A', { a: { agvId: 'a', ...at, charging: false } }, {})
    expect(off.slots[0].agv.charging).toBe(false)
    expect(off.chargingKnown).toBe(true) // 서버 신호가 있으면 위치 추정 안내를 숨김
    expect(chargerInfo(L, 'CH-A', { a: { agvId: 'a', ...at } }, {}).chargingKnown).toBe(false)
    const lost = chargerInfo(L, 'CH-A', { a: { agvId: 'a', ...at, comm: 'LOST' } }, {})
    expect(lost.slots[0].agv).toBeNull()
  })
})
