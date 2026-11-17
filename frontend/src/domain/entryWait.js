// 입구 대기 (T3-34): 새 메시지 없이 이미 받는 두 값의 차이로 본다.
// 그 차의 가장 최근 차체 운반 task(fms/task)가 COMPLETED(AGV가 내려놓음)인데
// 목적지 스테이션 구역의 공정 ARRIVE가 아직 없으면 → 입구에서 기다리는 중.
// 주로 두 번째 구간(셀 → 검사)이 겹쳐 Q1이 차 있을 때 생긴다. 보통은 COMPLETED와 ARRIVE가 같은 순간에 온다.

// FMS 시계와 라인 시계가 조금 다를 수 있어, 완료보다 이만큼 이른 ARRIVE도 이번 도착으로 본다.
// (재작업으로 같은 구역에 다시 갈 때의 옛 ARRIVE는 이보다 훨씬 이르다)
export const ARRIVE_SLACK_MS = 30_000

// vehicle: mapVehicle 결과(steps[].stepId = 구역 ID), tasks: { taskId: mapTask 결과 }, stations: layout.STATIONS
// → { zoneId, taskId, since(ms|null) } | null
export function entryWait(vehicle, tasks, stations) {
  if (!vehicle || vehicle.status === 'DONE') return null
  let last = null
  for (const t of Object.values(tasks || {})) {
    if (!t || t.bodyNo !== vehicle.bodyNo) continue
    if (t.type && t.type !== 'BODY_TRANSFER') continue
    if (!last || (t.updatedAt ?? 0) > (last.updatedAt ?? 0)) last = t
  }
  if (!last || last.status !== 'COMPLETED') return null
  const zoneId = stations?.[last.toStation]?.zoneId || null
  if (!zoneId) return null
  const since = Number.isFinite(last.updatedAt) ? last.updatedAt : null
  const step = (vehicle.steps || []).find((s) => s.stepId === zoneId)
  const arrived = (step?.attempts || []).some((a) => {
    const at = a.arrivedAt ?? a.startedAt
    return at != null && (since == null || at >= since - ARRIVE_SLACK_MS)
  })
  return arrived ? null : { zoneId, taskId: last.taskId, since }
}
