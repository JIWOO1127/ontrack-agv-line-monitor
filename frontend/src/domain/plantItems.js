// 서버에서 받은 값을 기준정보 배치(layout)로 채운다. 순수 함수 (스토어가 넣기 전에 부른다).
// - 차량: 서버는 기록된 공정만 준다(docs/api/tracking.md). 카드가 12단계(샤시캡 11)를 다 보이도록
//   라우팅 틀에 받은 회차를 끼워 넣는다.
// - AGV: 한 번도 받지 못한 AGV(위치 null)는 기준정보의 홈 스테이션에 둔다.

// 사양별 작업지시서 단계 틀: [{ seq, stepId, label, hasResult }]
export function routeStepsFor(layout, spec) {
  const steps = []
  for (const r of layout?.ROUTE_STEPS || []) {
    let stepId = r.zoneId
    if (stepId === 'CELL') {
      stepId = layout.SPEC_CELL?.[spec] || null
      if (!stepId) continue // 샤시캡은 셀 단계 없음
    }
    steps.push({
      seq: steps.length + 1,
      stepId,
      label: r.label || stepId,
      hasResult: Boolean(r.result),
    })
  }
  return steps
}

// 차량 → 라우팅 틀에 회차를 채운 차량. 틀에 없는 공정 기록은 뒤에 붙인다
// - 셀 단계: 라우팅 시트 8번 "S4로 배차되면 zone_id를 S4로 바꿈". 사양의 기본 셀 기록이 없고 다른 셀(S1~S4)
//   기록이 있으면 그 셀을 이 자리에 쓴다 (기본 셀은 빈 채로 남고 실제 셀이 13번째 행으로 붙는 것을 막음)
// - 첫 단계 IN(바디번호 등록)은 시작 시각·결과가 없어 서버가 공정으로 기록하지 않는다. 차량 등록 시각이 있으면
//   그 시각에 끝난 것으로 채운다 (출고 완료 차량이 11/12로 보이는 것을 막음). 등록 시각을 모르면 비워 둔다
export function withRouteSteps(vehicle, layout) {
  if (!vehicle || !layout?.ROUTE_STEPS?.length) return vehicle
  const got = new Map()
  for (const s of vehicle.steps || []) {
    if (!got.has(s.stepId)) got.set(s.stepId, s)
    else
      got.set(s.stepId, {
        ...got.get(s.stepId),
        attempts: [...got.get(s.stepId).attempts, ...s.attempts],
      })
  }
  const defaultCell = layout.SPEC_CELL?.[vehicle.spec] || null
  const actualCell =
    defaultCell && !got.has(defaultCell)
      ? ((layout.CELL_IDS || []).find((id) => got.has(id)) ?? null)
      : null
  const steps = routeStepsFor(layout, vehicle.spec).map((t) => {
    const stepId = actualCell && t.stepId === defaultCell ? actualCell : t.stepId
    const s = got.get(stepId)
    got.delete(stepId)
    let attempts = s?.attempts || []
    if (t.seq === 1 && !attempts.length && vehicle.createdAt != null)
      attempts = [
        {
          round: 1,
          arrivedAt: vehicle.createdAt,
          startedAt: null,
          endedAt: vehicle.createdAt,
          result: null,
          ngCode: null,
        },
      ]
    return {
      ...t,
      stepId,
      label: t.label || s?.label || stepId,
      hasResult: t.hasResult || Boolean(s?.hasResult),
      attempts,
    }
  })
  for (const s of got.values()) steps.push({ ...s, seq: steps.length + 1 })
  return { ...vehicle, steps }
}

// 설비 구역이 없으면(서버 설비 응답에는 zone_id가 없다, docs/api/tracking.md) 기준정보 설비 단위에서 채운다
export function withEquipmentZone(equipment, layout) {
  if (!equipment || equipment.zoneId) return equipment
  const unit = (layout?.EQUIPMENT_UNITS || []).find((u) => u.id === equipment.equipId)
  if (unit) return { ...equipment, zoneId: unit.zoneId }
  // 3D 설비 단위가 아닌 실물 설비(PLC·인버터): 기준정보 구역 그대로 (여러 구역이면 'Q1~Q3')
  const dev = (layout?.OTHER_DEVICES || []).find((d) => d.id === equipment.equipId)
  return dev?.zoneId ? { ...equipment, zoneId: dev.zoneId } : equipment
}

// AGV 위치가 없으면(받은 적 없음) 앞의 값 → 홈 스테이션 → 원점
export function withAgvPosition(agv, layout, prev) {
  if (!agv || (Number.isFinite(agv.x) && Number.isFinite(agv.y))) return agv
  if (prev && Number.isFinite(prev.x) && Number.isFinite(prev.y))
    return { ...agv, x: prev.x, y: prev.y, theta: agv.theta ?? prev.theta ?? 0 }
  const home = (layout?.AGV_FLEET || []).find((a) => a.id === agv.agvId)?.homeNode
  const node = home ? layout.nodeById?.[home] : null
  return { ...agv, x: node?.x ?? 0, y: node?.y ?? 0, theta: agv.theta ?? 0 }
}

// AGV가 작업 중인지 (docs/api/tracking.md remaining_nodes·remaining_edges, VDA 5050은 일을 끝내도 order_id를 남김).
// 남은 노드·엣지가 있으면 작업 중, 0이면 대기. 모르면(null: 필드 없음·서버 재시작 직후, 가짜 모드) 작업 번호나 주행 여부로 본다
export function agvBusy(a) {
  if (!a || a.comm === 'LOST' || a.comm === 'NONE') return false
  if (a.remainingNodes != null || a.remainingEdges != null)
    return (a.remainingNodes ?? 0) > 0 || (a.remainingEdges ?? 0) > 0
  return Boolean(a.taskId || a.driving)
}

// 작업 끝(내릴 곳) 도착 예상. eta_s = 남은 작업 시간(빈 차로 출발지까지 + 실어서 도착지까지, FMS 계산).
// FMS는 배정 때 계산하고 AGV가 노드를 지날 때마다 다시 계산해 보낸다(5초 이상 바뀌면 다시 발행, fms FmsMessages)
// → 그 task를 받은 시각(updatedAt) + eta_s. 받은 시각을 모르면 남은 초만 돌려준다.
// 값 없음·0, 내려놓는 중·끝난 작업은 이미 도착했으므로 null
const TASK_ARRIVED = new Set(['UNLOADING', 'COMPLETED', 'CANCELLED', 'FAILED'])
export function taskEta(task, now = Date.now()) {
  if (!task || !(task.etaS > 0) || TASK_ARRIVED.has(task.status)) return null
  const base = task.updatedAt
  if (typeof base !== 'number' || !Number.isFinite(base)) return { at: null, leftS: task.etaS }
  const at = base + task.etaS * 1000
  return { at, late: at < now }
}
