// 충전소 카드 계산 (순수 함수). 기준정보(충전 구역·충전 스테이션·충전기) + 실시간 AGV·작업.
// 충전 중 판단: 서버 AGV 값에 charging이 오면 그것(AgvResponse.charging, 서버 T3-64),
// 없으면 충전 자리(노드)에 서서 달리지 않는 AGV를 충전 중으로 본다. 가짜 모드는 오류 코드 CHARGING도 본다.
import { agvBatteryLow } from './master/adapter'

export const ON_SLOT_M = 1.0 // 충전 노드에서 이 거리(m) 안이면 그 자리에 있다고 본다
const DONE_TASK = new Set(['COMPLETED', 'CANCELLED', 'FAILED'])
const list = (o) => (Array.isArray(o) ? o : Object.values(o || {})).filter(Boolean)

// 충전 구역 ID 목록 (기준정보 구역 종류 pad)
export function chargerZoneIds(layout) {
  return (layout?.ZONES || []).filter((z) => z.kind === 'pad').map((z) => z.id)
}

function onSlot(agv, node) {
  if (!agv || !node) return false
  if (agv.lastNodeId === node.id && !agv.driving) return true
  return (
    Number.isFinite(agv.x) &&
    Number.isFinite(agv.y) &&
    Math.hypot(agv.x - node.x, agv.y - node.y) <= ON_SLOT_M
  )
}

export function isCharging(agv) {
  if (typeof agv?.charging === 'boolean') return agv.charging
  return (agv?.errors || []).some((e) => e.code === 'CHARGING')
}

/**
 * @returns {null | {
 *   zoneId, name, agvKind, chargers: [{id,name,qty,dataSource}],
 *   slots: [{stationId, name, nodeId, agv: {agvId, battery, charging, low}|null}],
 *   coming: [{agvId, taskId, stationId, battery}],
 *   batteryLow, batteryFull, chargeRate
 * }}
 */
export function chargerInfo(layout, zoneId, agvs, tasks) {
  const zone = layout?.zoneById?.[zoneId]
  if (!zone || zone.kind !== 'pad') return null
  const all = list(agvs)
  const stations = Object.values(layout.STATIONS || {}).filter(
    (s) => s.zoneId === zoneId && /충전/.test(s.type || ''),
  )
  const stationIds = new Set(stations.map((s) => s.id))
  const agvKind = stations.find((s) => s.agvKind)?.agvKind ?? null
  const view = (a) => ({
    agvId: a.agvId,
    battery: Number.isFinite(a.batteryPct) ? Math.round(a.batteryPct) : null,
    charging: isCharging(a) || (a.charging == null && !a.driving),
    low: Number.isFinite(a.batteryPct) && a.batteryPct <= agvBatteryLow(layout, a.agvId),
  })
  const slots = stations
    .sort((a, b) => a.id.localeCompare(b.id))
    .map((s) => {
      const node = layout.nodeById?.[s.nodeId] || null
      const a = all.find((x) => x.comm !== 'LOST' && onSlot(x, node))
      return { stationId: s.id, name: s.name || s.id, nodeId: s.nodeId, agv: a ? view(a) : null }
    })
  const parked = new Set(slots.map((s) => s.agv?.agvId).filter(Boolean))
  // 충전하러 오는 중: 이 구역 충전 스테이션으로 가는 CHARGE 작업
  const coming = list(tasks)
    .filter(
      (t) =>
        t.type === 'CHARGE' &&
        !DONE_TASK.has(t.status) &&
        stationIds.has(t.toStation) &&
        !parked.has(t.agvId),
    )
    .map((t) => {
      const a = all.find((x) => x.agvId === t.agvId)
      return {
        agvId: t.agvId || null,
        taskId: t.taskId,
        stationId: t.toStation,
        battery: Number.isFinite(a?.batteryPct) ? Math.round(a.batteryPct) : null,
      }
    })
  const S = layout.SETTINGS || {}
  return {
    zoneId,
    name: zone.name || zoneId,
    agvKind,
    chargers: (layout.OTHER_DEVICES || [])
      .filter((d) => d.zoneId === zoneId)
      .map((d) => ({ id: d.id, name: d.name, qty: d.qty, dataSource: d.dataSource })),
    slots,
    coming,
    // 충전 중을 서버 신호로 아는지 (자리에 있는 AGV가 charging 참·거짓을 보냄). 아니면 위치로 판단
    chargingKnown: all.some((a) => typeof a.charging === 'boolean'),
    batteryLow: Number.isFinite(S.batteryLow) ? S.batteryLow : null,
    batteryFull: Number.isFinite(S.batteryFull) ? S.batteryFull : null,
    chargeRate: Number.isFinite(S.batChargePerSec) ? S.batChargePerSec : null,
  }
}
