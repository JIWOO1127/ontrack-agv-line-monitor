// 3D 배치 계산 (순수 함수, three 없이 시험 가능). layout(buildLayout 결과) → 씬이 쓰는 값.
//
// 좌표계 (레이아웃 좌표)
//   단위 m, 원점 = 공장 좌상단, x → 동, y → 남 (기준정보와 같음)
//   three.js 변환: X = x - FACTORY.width / 2,  Z = y - FACTORY.depth / 2,  Y = 높이
//   방향 theta(rad) = atan2(dy, dx) (레이아웃 좌표). three.js 회전은 rotation.y = -theta

import { agvBatteryLow, unitsOfZone, zonesOfEquipment } from '@/domain/master/adapter'
import { taskEta } from '@/domain/plantItems'
import { shortestPath, nearestNode } from '@/domain/master/graph'
import { stateTone, worstState } from './colors'
import { ALERT_KIND_LABEL, hms, mss, sinceText } from '../control/format'
import { MAIN_BLOCKED_ID, MAIN_LINE_ZONES } from '@/domain/lineBlocked'
import { useControlLocale } from '@/domain/controlLocale'
import { uiText } from '../control/displayText'

const { t } = useControlLocale()

// 지도 경보 글자: 제목 → 없으면 종류 이름(한국어) + 대상. 서버 기본 경보는 title이 비어 올 수 있다(COMM_LOST 등)
function markText(a) {
  if (a.title) return a.title
  const kind = ALERT_KIND_LABEL[a.kind] || a.kind || '경보'
  return a.target ? `${kind} · ${a.target}` : kind
}

export const BED_W = 3.0 // 라인 컨베이어 폭
export const BED_H = 0.5 // 라인 컨베이어 높이 (차체가 올라가는 높이)
export const JIG_H = 0.6 // 셀 차체 받침 높이

// 기준정보가 없을 때 그리는 빈 바닥
export const EMPTY_FACTORY = { name: '', width: 120, depth: 60, aisleWidth: 4 }

// 흐름 순서 중 컨베이어가 아닌 구역(공정·검사)을 같은 줄끼리 묶는다 → 연속 컨베이어 구간
function lineRuns(flow, zoneById) {
  const runs = []
  let cur = null
  for (const id of flow) {
    const e = zoneById[id]
    if (!e || e.kind === 'conveyor') {
      cur = null
      continue
    }
    const cy = e.y + e.d / 2
    if (cur && Math.abs(cur.cy - cy) < 0.5) cur.items.push(e)
    else {
      cur = { cy, items: [e] }
      runs.push(cur)
    }
  }
  return runs
}

// layout → 씬 배치 S. layout이 없으면 빈 바닥만
export function createSceneLayout(layout) {
  const L = layout || null
  const FACTORY = L?.FACTORY || EMPTY_FACTORY
  const zoneById = L?.zoneById || {}
  const nodeById = L?.nodeById || {}
  const MAIN_FLOW = L?.MAIN_FLOW || []
  const INSPECTION_FLOW = L?.INSPECTION_FLOW || []
  const CELL_IDS = L?.CELL_IDS || []
  const runs = [...lineRuns(MAIN_FLOW, zoneById), ...lineRuns(INSPECTION_FLOW, zoneById)]
  const RUN_OF = new Map(runs.flatMap((r) => r.items.map((e) => [e.id, r])))
  const units = {}
  for (const z of L?.ZONES || []) units[z.id] = unitsOfZone(L, z.id)

  // 통로망별 간선 선분 (AGV 차선 판정용, T3-109). 한 번만 만든다
  const EDGE_SEGS = { BODY: [], PART: [] }
  for (const [a, b, oneWay] of L?.EDGES || []) {
    const A = nodeById[a]
    const B = nodeById[b]
    if (!A || !B || !EDGE_SEGS[A.network]) continue
    EDGE_SEGS[A.network].push({ ax: A.x, ay: A.y, bx: B.x, by: B.y, oneWay: !!oneWay })
  }

  return {
    layout: L,
    FACTORY,
    ZONES: L?.ZONES || [],
    NODES: L?.NODES || [],
    EDGES: L?.EDGES || [],
    EDGE_SEGS,
    TRAFFIC_ZONES: L?.TRAFFIC_ZONES || [],
    CELL_KIT_DOCK: L?.CELL_KIT_DOCK || {},
    MAIN_FLOW,
    INSPECTION_FLOW,
    CELL_IDS,
    zoneById,
    nodeById,
    runs,
    RUN_OF,
    // 클릭·상태 표시 대상 생산 구역 (차체가 지나는 곳)
    PRODUCTION_ZONES: [...MAIN_FLOW, ...CELL_IDS, ...INSPECTION_FLOW],
    unitsOfZone: (zoneId) => units[zoneId] || [],
    toWorld: (x, y, h = 0) => ({ x: x - FACTORY.width / 2, y: h, z: y - FACTORY.depth / 2 }),
  }
}

// 구역 안 설비 배치 x (구역 가운데 기준, 설비 2대면 ① 서쪽 · ② 동쪽)
export function unitLocalX(e, slot, count) {
  if (count < 2) return 0
  return (slot === 0 ? -1 : 1) * (e.w / 2 - 2.8)
}

// 구역 안 클릭 위치(구역 가운데 기준 x)로 설비 고르기. 설비가 없으면 null
export function unitAtLocalX(S, zoneId, localX) {
  const list = S.unitsOfZone(zoneId)
  if (list.length < 2) return list[0]?.id || null
  const e = S.zoneById[zoneId]
  const x0 = unitLocalX(e, 0, list.length)
  const x1 = unitLocalX(e, 1, list.length)
  const slot = Math.abs(localX - x0) <= Math.abs(localX - x1) ? 0 : 1
  return list.find((u) => u.slot === slot)?.id || list[0].id
}

// 노드 ID 또는 구역 ID → 바닥 점 (레이아웃 좌표). 구역은 남쪽 가장자리 바로 안쪽 (가운데는 설비·태그에 가려짐)
export function pointOf(S, id) {
  const n = S.nodeById[id]
  if (n) return { x: n.x, y: n.y }
  const e = S.zoneById[id]
  return e ? { x: e.x + e.w / 2, y: e.y + e.d - 1.2 } : null
}

// ---------------------------------------------------------------- 구역 상태

// 구역별 상태: 그 구역 설비 상태 + 구역(라인) 상태 중 가장 나쁜 것
// → Map zoneId → { state, tone, lineBlocked, plannedStop, units: { unitId: state }, bufferUsed, bufferCapacity }
// 계획 정지(T3-59): 컨베이어 설비(Q-CV1 등)의 STOP은 권고에 따라 작업자가 일부러 멈춘 것이라 이상이 아니다.
//   상태 글자는 '정지'로 두되 색(tone)은 칠하지 않는다. 컨베이어가 흰색·멈춤으로 바뀌는 것이 잘 보이게.
//   고장(DOWN)·통신 끊김·모름은 지금처럼 색을 칠한다.
// 라인 막힘(T3-81): 그 구역에 LINE_BLOCKED 경보가 열려 있으면(확인해도, 해제 전까지) 빨강(critical).
//   배너가 위험(빨강)인데 지도만 주황이면 헷갈린다. 경보가 구역 상태보다 먼저 와도 '막힘'으로 보인다.
//   경보 없는 BLOCKED(설비 막힘 등)는 지금처럼 주황. alerts = 정규화 Alert의 배열 또는 id → Alert
export function zoneStates(S, equipments, zones, alerts) {
  const out = new Map()
  const get = (zid) => {
    let z = out.get(zid)
    if (!z) {
      z = {
        states: [],
        units: {},
        bufferUsed: null,
        bufferCapacity: null,
        plannedStop: false,
        lineBlocked: false,
      }
      out.set(zid, z)
    }
    return z
  }
  const conveyorIds = new Set(
    (S.layout?.OTHER_DEVICES || []).filter((d) => /컨베이어/.test(d.type || '')).map((d) => d.id),
  )
  for (const q of Object.values(equipments || {})) {
    if (!q?.equipId) continue
    const planned = q.state === 'STOP' && conveyorIds.has(q.equipId)
    for (const zid of zonesOfEquipment(S.layout, q.equipId, q.zoneId)) {
      const z = get(zid)
      if (planned) z.plannedStop = true
      else if (q.state) z.states.push(q.state)
      z.units[q.equipId] = q.state || null
    }
  }
  for (const zs of Object.values(zones || {})) {
    if (!zs?.zoneId || !S.zoneById[zs.zoneId]) continue
    const z = get(zs.zoneId)
    if (zs.state) z.states.push(zs.state)
    z.bufferUsed = zs.bufferUsed ?? null
    z.bufferCapacity = zs.bufferCapacity ?? null
  }
  const alertList = Array.isArray(alerts) ? alerts : Object.values(alerts || {})
  for (const a of alertList) {
    if (a?.kind !== 'LINE_BLOCKED' || a.state === 'CLEARED' || !S.zoneById[a.target]) continue
    const z = get(a.target)
    z.lineBlocked = true
    z.states.push('BLOCKED')
  }
  for (const [zid, z] of out) {
    const worst = worstState(z.states)
    // 더 나쁜 상태(고장 등)가 없을 때만 계획 정지를 글자로 보인다. 색은 worst를 따른다
    const planned = z.plannedStop && !stateTone(worst)
    out.set(zid, {
      state: planned ? 'STOP' : worst,
      tone: z.lineBlocked ? 'critical' : stateTone(worst),
      lineBlocked: z.lineBlocked,
      plannedStop: planned,
      units: z.units,
      bufferUsed: z.bufferUsed,
      bufferCapacity: z.bufferCapacity,
    })
  }
  return out
}

// ---------------------------------------------------------------- 차체(제품) 위치

// 구역 안 차체 위치. i = 그 구역 안 몇 번째 차, n = 그 구역 차 수. 모르는 구역이면 null
export function placeInZone(S, zoneId, i = 0, n = 1) {
  const e = S.zoneById[zoneId]
  if (!e) return null
  const p = n > 1 ? (n - 1 - i) / (n - 1) : 0.5 // 먼저 들어온 차(i = 0)가 동쪽(앞)
  const run = S.RUN_OF.get(e.id)
  if (run) return { x: e.x + 1.5 + p * (e.w - 3), y: run.cy, h: BED_H } // 컨베이어 위, 서 → 동
  const cy = e.y + e.d / 2
  if (e.zoneType === '버퍼') return { x: e.x + e.w * (i === 0 ? 0.68 : 0.32), y: cy, h: e.h } // 0번 칸 = 동쪽(먼저 나갈 차)
  if (e.kind === 'conveyor') return { x: e.x + 1.5 + p * (e.w - 3), y: cy, h: e.h }
  if (e.kind === 'cell') return { x: e.x + e.w / 2, y: cy, h: JIG_H }
  return { x: e.x + e.w / 2, y: cy, h: 0.05 }
}

// 진행 중 차량 → 그릴 차체 목록 [{ bodyNo, agvId|null, x, y, h }].
// AGV 위 차체(AGV loads에 같은 바디번호)는 agvId만 채운다 (위치는 AGV를 따라감)
export function placeVehicles(S, vehicles, agvs) {
  const onAgv = new Map()
  for (const a of Object.values(agvs || {})) {
    for (const l of a?.loads || [])
      if (l?.loadType === 'BODY' && l.loadId) onAgv.set(l.loadId, a.agvId)
  }
  const list = Object.values(vehicles || {})
    .filter((v) => v?.bodyNo && v.status !== 'DONE')
    .sort(
      (a, b) =>
        (a.createdAt ?? 0) - (b.createdAt ?? 0) || String(a.bodyNo).localeCompare(String(b.bodyNo)),
    )
  const byZone = new Map()
  for (const v of list) {
    if (onAgv.has(v.bodyNo) || !v.currentZone || !S.zoneById[v.currentZone]) continue
    if (!byZone.has(v.currentZone)) byZone.set(v.currentZone, [])
    byZone.get(v.currentZone).push(v.bodyNo)
  }
  const out = []
  for (const v of list) {
    if (onAgv.has(v.bodyNo)) {
      out.push({ bodyNo: v.bodyNo, agvId: onAgv.get(v.bodyNo), x: null, y: null, h: null })
      continue
    }
    const same = byZone.get(v.currentZone)
    if (!same) continue
    const p = placeInZone(S, v.currentZone, same.indexOf(v.bodyNo), same.length)
    if (p) out.push({ bodyNo: v.bodyNo, agvId: null, ...p })
  }
  return out
}

// ---------------------------------------------------------------- AGV

// 차체를 어떤 모양으로 그릴까 (T3-60). 늘 모양 코드를 돌려준다(공통 밴은 쓰지 않음)
// - 셀 작업 전 공통 차체 = 운전석 + 프레임(샤시캡 모양, BASE_SHAPE). 메인 라인·BF·BF → 셀 운반이 모두 이 모양
// - 셀에서 사양별 뒷부분을 단 뒤 검사로 갈 때부터 그 사양 모양:
//   AGV가 싣고 가는 중이면 그 task 목적지 스테이션이 검사 흐름 구역(Q1 투입구)일 때,
//   라인 위면 지금 구역이 검사 흐름(Q1~Q3) 안일 때
// - 샤시캡 사양은 셀을 거치지 않으므로(BF → Q1) 끝까지 샤시캡. 사양을 모르면 공통 차체
export const BASE_SHAPE = 'CHASSIS'
export function bodyShapeSpec(layout, vehicle, task = null) {
  const spec = vehicle?.spec
  if (!spec || spec === BASE_SHAPE) return BASE_SHAPE
  const flow = layout?.INSPECTION_FLOW || []
  const zid = task ? layout?.STATIONS?.[task.toStation]?.zoneId : vehicle.currentZone
  return zid && flow.includes(zid) ? spec : BASE_SHAPE
}

// AGV 운송물 → { family: 'BODY'|'SEAT'|'CARGO'|'WAV'|…|'KIT', color, spec? } | null
// ctx = { vehicles, task } 를 주면 차체 운반물에 사양(spec)을 붙인다 (bodyShapeSpec 규칙)
export function cargoOf(layout, loads, ctx = null) {
  const l = (loads || []).find((x) => x && x.loadType)
  if (!l) return null
  const fam = layout?.PART_FAMILIES || {}
  if (l.loadType === 'BODY') {
    const v = ctx?.vehicles?.[l.loadId] ?? null
    const spec = bodyShapeSpec(layout, v, ctx?.task ?? null)
    return { family: 'BODY', color: fam.BODY?.color || '#A08ED0', ...(spec ? { spec } : {}) }
  }
  const parts = layout?.PARTS || {}
  const id = String(l.loadId || '')
  const code = parts[id] ? id : Object.keys(parts).find((k) => k !== 'BIW' && id.startsWith(k))
  const part = code ? parts[code] : null
  if (part) return { family: part.family, color: fam[part.family]?.color || '#9A9A94' }
  return { family: 'KIT', color: '#9A9A94' }
}

const fmtPct = (v) => `${Math.round(v)}%`

// AGV 태그 글자(ID 뒤)와 상태 클래스.
// stalled = 열린 AGV_STALLED 경보(T3-76) → '진행 없음 N분째'. 색만으로 구분하지 않게 글자도 같이.
// issue = AGV 이상(control/agvIssues, T3-76) → 위험이면 빨강(is-danger)과 '위험' 글자, 주의면 주황(is-stalled).
// 통신 끊김(회색)이 먼저: 끊기면 진행 여부를 알 수 없다
export function agvTag(agv, layout, stalled = null, now = Date.now(), issue = null) {
  if (!agv) return { text: '', cls: '' }
  const danger = issue?.severity === 'CRITICAL'
  if (agv.comm === 'LOST')
    return danger
      ? { text: '통신 끊김 · 위험', cls: 'is-lost is-danger' }
      : { text: '통신 끊김', cls: 'is-lost' }
  if (agv.comm === 'NONE') return { text: '수신 전', cls: 'is-lost' }
  const parts = []
  let cls = ''
  if (stalled) {
    const since = sinceText(stalled.since ?? stalled.openedAt, now)
    parts.push(since ? `진행 없음 ${since}` : '진행 없음')
    cls = 'is-stalled'
  }
  const err = (agv.errors || [])[0]
  if (err) {
    parts.push(err.text || err.code || '오류')
    if (!cls) cls = 'is-fault'
  }
  const low = agvBatteryLow(layout, agv.agvId)
  if (Number.isFinite(agv.batteryPct) && agv.batteryPct <= low)
    parts.push(`배터리 ${fmtPct(agv.batteryPct)}`)
  if (agv.mode === 'MANUAL') parts.push('수동')
  // 이유 제목을 맨 앞에 (진행 없음이면 'N분째'가 이미 있다). 같은 글자는 한 번만
  if (issue && issue.severity !== 'INFO' && !stalled) parts.unshift(issue.title)
  if (danger) {
    parts.unshift('위험')
    cls = 'is-danger'
  } else if (issue?.severity === 'WARNING') cls = 'is-stalled'
  return { text: [...new Set(parts)].join(' · '), cls }
}

// 이 AGV의 현재 task (agv.taskId 우선, 없으면 agvId가 같은 진행 중 task)
// agv.taskId는 VDA 5050 orderId라 작업이 끝나도 남는다 → 끝난 task면 진행 중인 새 task를 먼저 찾는다 (T3-80)
const DONE_TASK = new Set(['DONE', 'COMPLETED', 'CANCELLED', 'FAILED'])
export function taskOfAgv(agv, tasks) {
  if (!agv) return null
  const all = tasks || {}
  const byId = agv.taskId ? all[agv.taskId] : null
  if (byId && !DONE_TASK.has(byId.status)) return byId
  const active = Object.values(all).find((t) => t?.agvId === agv.agvId && !DONE_TASK.has(t.status))
  return active || byId || null
}

// 싣으러 가는 단계: 목적지는 출발지(from_station). LOADING부터는 도착지(to_station) (T3-80)
const PICKUP_STAGE = new Set(['PLANNED', 'REQUESTED', 'ASSIGNED', 'TO_PICKUP'])

// task 단계 → 지금 향하는 스테이션. { stationId, leg: 'PICKUP'|'DROPOFF' } | null
export function routeTarget(task) {
  if (!task || DONE_TASK.has(task.status)) return null
  if (PICKUP_STAGE.has(task.status) && task.fromStation)
    return { stationId: task.fromStation, leg: 'PICKUP' }
  return { stationId: task.toStation || null, leg: 'DROPOFF' }
}

const noRoute = () =>
  t(
    '경로 정보 없음',
    'No route information',
    '経路情報なし',
    '无路线信息',
    'Không có thông tin tuyến',
  )
// FMS 충전 주문 번호(FmsMqttHandler: "CHG-{agv}-{ms}-{seq}"). 운반 작업이 아니라 작업 목록에 없다. 계약에는 없는 FMS 규칙
const CHARGE_ORDER = /^CHG-/
// 경로를 못 그리는 이유. 그 밖(쉬는 중, 작업 없이 복귀, 충전 이동, 끝난 작업 번호만 남음)은 null → 아무것도 안 그린다
function missingRoute(agv, task, target) {
  if (task) {
    if (!target) return null
    return target.stationId
      ? `${noRoute()}: ${t(
          `목적지 ${target.stationId} 기준정보에 없음`,
          `destination ${target.stationId} is not in master data`,
          `目的地 ${target.stationId} がマスターデータにありません`,
          `目的地 ${target.stationId} 不在主数据中`,
          `đích ${target.stationId} không có trong dữ liệu gốc`,
        )}`
      : `${noRoute()}: ${t('작업에 목적지 없음', 'the task has no destination', 'タスクに目的地がありません', '任务没有目的地', 'tác vụ không có đích')}`
  }
  // 작업 번호(order_id)는 있는데 화면이 그 작업을 모르고, 갈 길이 남았다(= 일하는 중) → 작업 메시지를 기다린다.
  // 번호는 AGV 카드 "현재 task"에 나오므로 이름표에는 안 쓴다
  if (agv.taskId && !CHARGE_ORDER.test(agv.taskId) && agv.remainingNodes > 0)
    return `${noRoute()}: ${t('작업 정보 대기 중', 'waiting for task information', 'タスク情報を待機中', '等待任务信息', 'đang chờ thông tin tác vụ')}`
  return null
}

// 선택 AGV의 남은 경로·목적지 (레이아웃 좌표). pos = 지금 그리는 위치 {x,y}
// → { points: [{x,y}], destNodeId, destLabel, etaS, etaAt, leg }
//   | { points: [], missing: '경로 정보 없음: 이유' } (일하는 중인데 목적지를 모름)
//   | null (쉬는 중, 그릴 것 없음)
export function agvRoute(S, agv, task, pos = agv) {
  if (!agv) return null
  const target = routeTarget(task)
  const sid = target?.stationId
  const st = sid ? S.layout?.STATIONS?.[sid] : null
  const destNodeId = st?.nodeId || (sid && S.nodeById[sid] ? sid : null)
  if (!destNodeId || !pos) {
    const missing = missingRoute(agv, task, target)
    return missing ? { points: [], missing } : null
  }
  const dest = S.nodeById[destNodeId]
  const net = dest.network
  const startNode =
    (agv.lastNodeId && S.nodeById[agv.lastNodeId]?.network === net && agv.lastNodeId) ||
    nearestNode(S.NODES, pos.x, pos.y, net)?.id
  // 방향 있는 최단 경로: 단방향 간선은 화살표 방향으로만 (T3-109, graph.buildAdj)
  let path = startNode ? shortestPath(S.NODES, S.EDGES, startNode, destNodeId) : []
  // 이미 첫 노드를 지나 다음 노드 쪽에 있으면 첫 노드는 뺀다 (뒤로 가는 선 방지)
  if (path.length > 1) {
    const a = S.nodeById[path[0]]
    const b = S.nodeById[path[1]]
    if (Math.hypot(b.x - pos.x, b.y - pos.y) < Math.hypot(b.x - a.x, b.y - a.y))
      path = path.slice(1)
  }
  const points = [
    { x: pos.x, y: pos.y },
    ...path.map((id) => ({ x: S.nodeById[id].x, y: S.nodeById[id].y })),
  ]
  if (!path.length) points.push({ x: dest.x, y: dest.y })
  return {
    points,
    destNodeId,
    destLabel: st?.name || dest.label || destNodeId,
    ...routeEta(task, target.leg),
    leg: target.leg,
  }
}

// 도착 예상: AGV 카드와 같은 값(taskEta = task를 받은 시각 + eta_s).
// eta_s는 작업 끝(내릴 곳)까지 남은 시간(fms FmsMessages) → 싣는 곳으로 갈 때는 붙이지 않는다
function routeEta(task, leg) {
  const e = leg === 'DROPOFF' ? taskEta(task) : null
  return { etaS: e && e.at == null ? e.leftS : null, etaAt: e?.at ?? null }
}

// 목적지 이름표 뒤에 붙는 도착 글자. now(ms)가 예상 시각을 지났으면 '지남'
export function etaLabel(route, now) {
  if (route?.etaAt != null) {
    const at = hms(route.etaAt)
    const text = t(`도착 ${at}`, `ETA ${at}`, `到着 ${at}`, `预计到达 ${at}`, `Dự kiến đến ${at}`)
    return route.etaAt < now ? `${text} ${uiText('지남')}` : text
  }
  if (route?.etaS != null) {
    const left = mss(route.etaS)
    return t(
      `도착까지 ${left}`,
      `ETA in ${left}`,
      `到着まで ${left}`,
      `距到达 ${left}`,
      `Còn ${left} nữa đến`,
    )
  }
  return ''
}

// ---------------------------------------------------------------- 경보 표시

const LEVEL_RANK = { CRITICAL: 0, WARNING: 1 }

// 메인 라인(IN·M1~M5) 전체의 가운데 바닥 점. 막힘 경보는 첫 구역이 아니라 라인 전체를 대표해 여기에 하나만 둔다.
// 구역이 하나도 없으면 null
export const MAIN_LINE_KEY = 'MAIN_LINE'
function mainLinePoint(S) {
  const line = MAIN_LINE_ZONES.map((id) => S.zoneById[id]).filter(Boolean)
  if (!line.length) return null
  const x0 = Math.min(...line.map((e) => e.x))
  const x1 = Math.max(...line.map((e) => e.x + e.w))
  return { x: (x0 + x1) / 2, y: Math.max(...line.map((e) => e.y + e.d)) - 1.2 }
}

// 열린 경보(WARNING·CRITICAL) → 바닥 표시 [{ key, x, y, level, rows: [title] }]. 대상이 구역·설비·노드인 것만
// 경보 위치 표시. focusId = 이름표를 눌렀을 때 서랍에서 보여 줄 경보(그 자리의 가장 심각한 것, 같으면 먼저 온 것)
export function alertMarks(S, alerts) {
  const byPoint = new Map()
  const focusRank = new Map() // key → focusId 경보의 단계 순위
  for (const a of Object.values(alerts || {})) {
    if (!a || a.state === 'CLEARED' || !(a.level in LEVEL_RANK) || !a.target) continue
    const isMain = a.id === MAIN_BLOCKED_ID
    const key = isMain
      ? MAIN_LINE_KEY
      : S.zoneById[a.target] || S.nodeById[a.target]
        ? a.target
        : zonesOfEquipment(S.layout, a.target)[0] || null
    const p = key && (isMain ? mainLinePoint(S) : pointOf(S, key))
    if (!p) continue
    const m = byPoint.get(key) || { key, x: p.x, y: p.y, level: 'WARNING', rows: [], focusId: null }
    if (LEVEL_RANK[a.level] < LEVEL_RANK[m.level]) m.level = a.level
    if (m.focusId == null || LEVEL_RANK[a.level] < focusRank.get(key)) {
      m.focusId = a.id == null ? null : String(a.id)
      focusRank.set(key, LEVEL_RANK[a.level])
    }
    m.rows.push(markText(a))
    byPoint.set(key, m)
  }
  return [...byPoint.values()]
}
