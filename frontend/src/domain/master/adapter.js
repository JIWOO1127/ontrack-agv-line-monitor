// 기준정보(MasterSheets: { zones: {sheet, columns, rows}, ... }) → 3D·화면 배치(layout)로 바꾸는 순수 함수.
// vue를 쓰지 않는다. 전역 값을 바꾸지 않고 새 객체를 돌려준다 (목업 masterAdapter.js에서 옮김).
//
// 좌표계: 단위 m, 원점 = 공장 좌상단, x → 동, y → 남 (기준정보 구역 시트와 같음)
//
// 규칙 요약
// - 구역 kind: zone_type + 그 구역 설비 equip_type으로 정한다 (ID 하드코딩 없음)
//     셀→cell, 창고→rack, 키팅→manual, 충전→pad, 버퍼·입출→conveyor
//     컨베이어·검사 구역은 설비로: 로봇·갠트리→cell, 리프터·프레임·비전→lift, 사람(작업대·부스)→manual, 그 외 conveyor
// - 기준정보 구역의 h는 y방향 깊이(d). 높이 h는 kind별 기본값
// - 통로망 '부품'→PART, '차체'→BODY. 교통 통제 구역은 edges.traffic_zone으로 묶고 rect는 노드 경계 + 여백
// - 설비 단위: slot = 구역 안 순서, signal = 셀 구역이면 STATUS 그 외 PASS,
//   stdSec = 셀 구역 cycle_sec ÷ 설비 수 (없으면 null)
//   PLC·충전기, 여러 구역에 걸친 설비(Q-CV1)는 3D 설비 단위가 아니라 OTHER_DEVICES로 따로 둔다

import { NETWORK_OF } from './sheetDefs.js'
import { buildAdj, dijkstra } from './graph.js'

const rowsOf = (sheets, key) => (Array.isArray(sheets?.[key]?.rows) ? sheets[key].rows : [])
export const num = (v) => {
  if (typeof v === 'number') return Number.isFinite(v) ? v : null
  if (typeof v === 'string' && v.trim() !== '' && Number.isFinite(Number(v))) return Number(v)
  return null
}
const str = (v) => (v == null ? '' : String(v).trim())
const round = (v, d = 2) => Math.round(v * 10 ** d) / 10 ** d

const LINE_OF = { 트림: 'TRIM', 섀시: 'CHASSIS', 파이널: 'FINAL' }

// 사양 → 부품 계열 (운송물 색). 모르는 사양은 사양 코드를 계열 키로 쓰고 예비 색을 차례로 쓴다
const SPEC_FAMILY = { PASSENGER: 'SEAT', CARGO: 'CARGO', WAV: 'WAV' }
const FAMILY_COLOR = { SEAT: '#13A08B', CARGO: '#C8357E', WAV: '#8C9B1C', BODY: '#A08ED0' }
const SPARE_COLORS = ['#B5651D', '#4E8F3A', '#9C4FB0', '#2E8FA3', '#7A6A2E', '#C2493A']

// 운영 기준 항목 → SETTINGS 키
const SETTING_KEYS = {
  '정격 택트': 'taktSec',
  '현재 택트 (약)': 'taktNowSec',
  '정격 시간당 생산': 'targetUph',
  '현재 시간당 생산': 'currentUph',
  'BF 버퍼 칸 수': 'bufferSlots',
  '차체 AGV 이동 1회 시간': 'bodyMoveSec',
  '차 1대당 AGV 이동': 'movesPerVehicle',
  'AGV 가용률': 'agvAvailability',
  'AGV 목표 가동률': 'agvTargetUtil',
  '직행률 목표': 'fpyTarget', // T3-67, #79 (0.95)
  'AGV 무적재 속도': 'speedEmpty',
  'AGV 적재 속도': 'speedLoaded',
  '교차로 저속': 'speedZone',
  '도킹 접근 속도': 'speedDock',
  '충전 진입 기준': 'batteryLow',
  '충전 완료 기준': 'batteryFull',
  '이동 소모율': 'batMovePerM',
  '대기 소모율': 'batIdlePerSec',
  '충전 속도': 'batChargePerSec',
  'AGV 상태 발행 주기': 'agvPublishSec',
  '설비 수집 주기': 'equipPollSec',
  '목표 공급 여유': 'targetMarginSec',
  '통신 끊김 판정 시간': 'commLostSec',
  근무조: 'shift',
  '손실 단가': 'lossPerMin',
  '시간 배속': 'timeScale',
  '정지 권고 판정 주기': 'stopEvalSec',
  '정지 권고 주의 기준': 'stopWarnSec',
  '정지 권고 기준': 'stopCritSec',
  '정지 권고 해제 기준': 'stopClearSec',
  '검사 라인 대기 정지 기준': 'inspectIdleSec',
  '검사 라인 재가동 여유': 'inspectRestartSec',
}
const TEXT_SETTINGS = new Set(['shift'])

// ---------------------------------------------------------------- 구역
export function zoneKind(zoneType, equipTypes = []) {
  switch (zoneType) {
    case '셀':
      return 'cell'
    case '창고':
      return 'rack'
    case '키팅':
      return 'manual'
    case '충전':
      return 'pad'
    case '버퍼':
    case '입출':
      return 'conveyor'
    default:
      break
  }
  const has = (re) => equipTypes.some((t) => re.test(t))
  if (has(/로봇|갠트리/)) return 'cell'
  if (has(/리프터|프레임|비전/)) return 'lift'
  if (has(/사람|작업대|부스/)) return 'manual'
  return 'conveyor'
}

function zoneHeight(kind, z) {
  switch (kind) {
    case 'cell':
      return z.line ? 4.5 : z.zoneType === '검사' ? 3.5 : 4
    case 'lift':
      return z.zoneType === '검사' ? 4 : 3
    case 'manual':
      return z.zoneType === '키팅' ? 1.1 : 2.2
    case 'rack':
      return 7
    case 'pad':
      return 0.3
    default:
      return z.d < 5 ? 0.6 : 1.2
  }
}

const isDeviceOnly = (type) => /PLC|충전기/.test(str(type))

// 정차 지점(aisle이 아닌 노드)끼리 최단 경로가 지나는 횟수 = 한산함의 반대
function pathUsage(stopIds, adj) {
  const use = {}
  for (let i = 0; i < stopIds.length; i++) {
    const { prev } = dijkstra(stopIds[i], adj)
    for (let j = i + 1; j < stopIds.length; j++) {
      let v = prev[stopIds[j]]
      while (v != null && v !== stopIds[i]) {
        use[v] = (use[v] || 0) + 1
        v = prev[v]
      }
    }
  }
  return use
}

// 대기 위치: 대기(park) 노드 먼저, 모자라면 같은 통로망 aisle 노드 중 한산한 곳
// (정차 지점끼리 최단 경로가 덜 지나는 곳 → 도킹 자리 옆이 아닌 곳 → 첫 대기 노드에 가까운 곳)
export function pickParks(net, need, nodes, edges, avoid = new Set()) {
  const inNet = nodes.filter((n) => n.network === net)
  const parks = inNet.filter((n) => n.kind === 'park').map((n) => n.id)
  if (parks.length >= need) return parks
  const ids = new Set(inNet.map((n) => n.id))
  const { byId, adj } = buildAdj(
    inNet,
    edges.filter(([a, b]) => ids.has(a) && ids.has(b)),
  )
  const stops = inNet.filter((n) => n.kind !== 'aisle').map((n) => n.id)
  const use = pathUsage(stops, adj)
  const ref = byId[parks[0]] || byId[stops[0]] || inNet[0]
  const cands = inNet
    .filter((n) => n.kind === 'aisle' && !avoid.has(n.id))
    .map((n) => ({
      id: n.id,
      use: use[n.id] || 0,
      nearDock: adj[n.id].some(({ to }) => byId[to].kind === 'dock' || byId[to].kind === 'park')
        ? 1
        : 0,
      dist: ref ? Math.hypot(n.x - ref.x, n.y - ref.y) : 0,
    }))
    .sort((a, b) => a.use - b.use || a.nearDock - b.nearDock || a.dist - b.dist)
  const out = [...parks]
  for (const c of cands) {
    if (out.length >= need) break
    out.push(c.id)
  }
  return out
}

export function aisleSegments(nodes, edges) {
  const byId = Object.fromEntries(nodes.map((n) => [n.id, n]))
  return edges
    .filter(([a, b]) => byId[a]?.kind === 'aisle' && byId[b]?.kind === 'aisle')
    .map(([a, b]) => ({
      network: byId[a].network,
      a: { x: byId[a].x, y: byId[a].y },
      b: { x: byId[b].x, y: byId[b].y },
    }))
}

// 통로망 aisle 노드 중 가장 흔한 y
function commonAisleY(nodes, net) {
  const count = new Map()
  for (const n of nodes)
    if (n.network === net && n.kind === 'aisle') count.set(n.y, (count.get(n.y) || 0) + 1)
  let best = null
  for (const [y, c] of count) if (best == null || c > count.get(best)) best = y
  return best
}

// ---------------------------------------------------------------- 메인
// → layout (아래 return 참고). 경고는 layout.issues = [{ sheet, message }]
export function buildLayout(sheets) {
  const issues = []
  const warn = (sheet, message) => issues.push({ sheet, message })

  const zonesRaw = rowsOf(sheets, 'zones')
  const stations = rowsOf(sheets, 'stations')
  const equipRaw = rowsOf(sheets, 'equipment')
  const tags = rowsOf(sheets, 'tags')
  const agvRows = rowsOf(sheets, 'agvs')
  const specs = rowsOf(sheets, 'specs')
  const routing = [...rowsOf(sheets, 'routing')].sort(
    (a, b) => (num(a.seq) ?? 0) - (num(b.seq) ?? 0),
  )
  const kits = rowsOf(sheets, 'kits')
  const inv = rowsOf(sheets, 'inventory_policy')
  const settingRows = rowsOf(sheets, 'settings')
  const nodeRows = rowsOf(sheets, 'nodes')
  const edgeRows = rowsOf(sheets, 'edges')

  const zoneRowById = Object.fromEntries(zonesRaw.map((z) => [str(z.zone_id), z]))
  const kitByCode = Object.fromEntries(kits.map((k) => [str(k.kit_code), k]))
  const stationRowById = Object.fromEntries(stations.map((s) => [str(s.station_id), s]))

  // ---- 설비 (구역별)
  const equipOfZone = {}
  const OTHER_DEVICES = []
  for (const e of equipRaw) {
    const zid = str(e.zone_id)
    const dev = {
      id: str(e.equip_id),
      zoneId: zid,
      name: str(e.equip_name),
      type: str(e.equip_type),
      qty: num(e.qty) ?? 1,
      job: str(e.task),
      material: e.material ?? null,
      dataSource: e.data_source ?? null,
      signals: e.signals ?? null,
      protocol: e.protocol ?? null,
      endpoint: e.endpoint ?? null,
      tbd: e.tbd ?? null,
      tags: tags.filter((t) => str(t.equip_id) === str(e.equip_id)),
    }
    if (!zoneRowById[zid] || isDeviceOnly(e.equip_type)) {
      OTHER_DEVICES.push({
        ...dev,
        reason: !zoneRowById[zid] ? '여러 구역에 걸침' : '제어반·충전기 (3D 설비 단위 아님)',
      })
      continue
    }
    ;(equipOfZone[zid] ||= []).push(dev)
  }
  const chargerQty = (zid) =>
    equipRaw
      .filter((e) => str(e.zone_id) === zid && /충전기/.test(str(e.equip_type)))
      .reduce((s, e) => s + (num(e.qty) ?? 1), 0)

  // ---- 구역
  const ZONES = []
  for (const z of zonesRaw) {
    const id = str(z.zone_id)
    const x = num(z.x)
    const y = num(z.y)
    const w = num(z.w)
    const d = num(z.h)
    if (!id || x == null || y == null || w == null || d == null) {
      warn('zones', `구역 ${id || '(ID 없음)'} 좌표·크기가 숫자가 아니라 3D에서 뺌`)
      continue
    }
    const zoneType = str(z.zone_type)
    const kind = zoneKind(
      zoneType,
      (equipOfZone[id] || []).map((u) => u.type),
    )
    const line = LINE_OF[str(z.line_group)] || undefined
    const note = str(z.note)
    const actor = str(z.actor)
    let sub
    if (zoneType === '충전') {
      const kinds = [
        ...new Set(
          stations
            .filter((s) => str(s.zone_id) === id)
            .map((s) => str(s.agv_kind))
            .filter(Boolean),
        ),
      ]
      const q = chargerQty(id)
      sub = [kinds.length ? `${kinds.join('·')} AGV` : '', q ? `충전기 ${q}기` : '']
        .filter(Boolean)
        .join(' · ')
    } else if (zoneType === '셀') sub = note || actor
    else if (zoneType === '컨베이어' || zoneType === '검사') sub = actor
    else sub = note && note.length <= 20 ? note : actor
    const e = {
      id,
      name: str(z.zone_name),
      label: `${id} ${str(z.zone_name)}`.trim(),
      sub: sub || '',
      kind,
      x,
      y,
      w,
      d,
      zoneType,
    }
    if (line) e.line = line
    e.h = zoneHeight(kind, e)
    if (str(z.source) === '가정') e.assumed = true
    e.seq = num(z.seq)
    e.cycleSec = num(z.cycle_sec)
    ZONES.push(e)
  }
  const zoneById = Object.fromEntries(ZONES.map((e) => [e.id, e]))

  // ---- 공정 흐름 (라우팅에서)
  const isCellStep = (zid) => !zoneById[zid] || zoneById[zid].zoneType === '셀'
  const cellStepIdx = routing.findIndex((r) => isCellStep(str(r.zone_id)))
  let MAIN_FLOW
  let INSPECTION_FLOW
  if (cellStepIdx >= 0) {
    MAIN_FLOW = routing
      .slice(0, cellStepIdx)
      .map((r) => str(r.zone_id))
      .filter((z) => zoneById[z])
    INSPECTION_FLOW = routing
      .slice(cellStepIdx + 1)
      .map((r) => str(r.zone_id))
      .filter((z) => zoneById[z] && !isCellStep(z))
  } else {
    warn('routing', '라우팅에 셀 단계가 없음 → 버퍼 구역까지를 메인 라인으로 봄')
    const ids = routing.map((r) => str(r.zone_id)).filter((z) => zoneById[z])
    const bf = ids.findIndex((z) => zoneById[z].zoneType === '버퍼')
    MAIN_FLOW = bf >= 0 ? ids.slice(0, bf + 1) : ids
    INSPECTION_FLOW = bf >= 0 ? ids.slice(bf + 1) : []
  }
  const CELL_IDS = ZONES.filter((e) => e.zoneType === '셀')
    .sort((a, b) => (a.seq ?? 0) - (b.seq ?? 0) || a.x - b.x)
    .map((e) => e.id)

  // ---- 설비 단위
  const EQUIPMENT_UNITS = []
  for (const zid of Object.keys(equipOfZone)) {
    const list = equipOfZone[zid]
    const isCell = zoneById[zid]?.zoneType === '셀'
    const cyc = zoneById[zid]?.cycleSec
    list.forEach((u, slot) => {
      const mat = str(u.material)
      const kit = kitByCode[mat]
      EQUIPMENT_UNITS.push({
        id: u.id,
        zoneId: zid,
        slot,
        name: u.qty > 1 ? `${u.name} ${u.qty}대` : u.name,
        job: u.job,
        needs: kit ? str(kit.kit_name) : mat || '-',
        signal: isCell ? 'STATUS' : 'PASS',
        stdSec: isCell && cyc != null ? Math.round(cyc / list.length) : null,
        type: u.type,
        qty: u.qty,
        kitCode: kit ? str(kit.kit_code) : null,
        dataSource: u.dataSource,
        signals: u.signals,
        protocol: u.protocol,
        endpoint: u.endpoint,
        tags: u.tags,
      })
    })
  }

  // ---- 노드·간선
  const NODES = []
  for (const n of nodeRows) {
    const x = num(n.x)
    const y = num(n.y)
    const network = NETWORK_OF[str(n.network)]
    if (!str(n.node_id) || x == null || y == null || !network) {
      warn('nodes', `노드 ${str(n.node_id) || '(ID 없음)'} 좌표·통로망이 올바르지 않아 뺌`)
      continue
    }
    const node = { id: str(n.node_id), x, y, kind: str(n.kind) || 'aisle', network }
    if (n.label) node.label = str(n.label)
    if (n.station_id) node.stationId = str(n.station_id)
    NODES.push(node)
  }
  const nodeById = Object.fromEntries(NODES.map((n) => [n.id, n]))
  // 라벨 없는 dock·park·charge 노드는 스테이션 이름으로 채움
  for (const n of NODES) {
    if (!n.label && n.stationId && stationRowById[n.stationId])
      n.label = str(stationRowById[n.stationId].station_name)
  }

  const EDGES = []
  const edgeTz = []
  for (const e of edgeRows) {
    const a = str(e.from_node)
    const b = str(e.to_node)
    if (!nodeById[a] || !nodeById[b]) {
      warn('edges', `간선 ${a} - ${b}: 없는 노드라 뺌`)
      continue
    }
    // 방향을 버리지 않는다: [from, to, 단방향 여부]. 양방향은 false (T3-109)
    EDGES.push([a, b, str(e.direction) === '단방향'])
    edgeTz.push(str(e.traffic_zone))
  }

  // ---- 스테이션 (task의 fromStation·toStation → 노드)
  const STATIONS = {}
  for (const s of stations) {
    const id = str(s.station_id)
    if (!id) continue
    STATIONS[id] = {
      id,
      name: str(s.station_name),
      type: str(s.station_type),
      zoneId: str(s.zone_id) || null,
      nodeId: nodeById[str(s.node_id)] ? str(s.node_id) : null,
      agvKind: NETWORK_OF[str(s.agv_kind)] || null,
      equipId: str(s.equip_id) || null,
    }
  }

  // ---- 셀 도킹
  const CELL_BODY_DOCK = {}
  const CELL_KIT_DOCK = {}
  const nearDock = (zid, net) => {
    const z = zoneById[zid]
    return NODES.find(
      (n) =>
        n.network === net &&
        n.kind === 'dock' &&
        n.x >= z.x - 1 &&
        n.x <= z.x + z.w + 1 &&
        n.y >= z.y - 4 &&
        n.y <= z.y + z.d + 4,
    )?.id
  }
  for (const c of CELL_IDS) {
    const st = stations.filter((s) => str(s.zone_id) === c && nodeById[str(s.node_id)])
    const body =
      st.find((s) => NETWORK_OF[str(s.agv_kind)] === 'BODY' && /차체/.test(str(s.station_type))) ||
      st.find((s) => NETWORK_OF[str(s.agv_kind)] === 'BODY')
    const kit =
      st.find((s) => NETWORK_OF[str(s.agv_kind)] === 'PART' && /키트/.test(str(s.station_type))) ||
      st.find((s) => NETWORK_OF[str(s.agv_kind)] === 'PART')
    const b = body ? str(body.node_id) : nearDock(c, 'BODY')
    const k = kit ? str(kit.node_id) : nearDock(c, 'PART')
    if (b) CELL_BODY_DOCK[c] = b
    if (k) CELL_KIT_DOCK[c] = k
  }

  // ---- 교통 통제 구역
  const TRAFFIC_ZONES = []
  const tzIds = [...new Set(edgeTz.filter(Boolean))]
  for (const id of tzIds) {
    const es = EDGES.filter((_, i) => edgeTz[i] === id)
    const cnt = {}
    for (const [a, b] of es) {
      cnt[a] = (cnt[a] || 0) + 1
      cnt[b] = (cnt[b] || 0) + 1
    }
    const ids = Object.keys(cnt)
    const nodeId = ids.reduce(
      (best, k) =>
        best == null ||
        cnt[k] > cnt[best] ||
        (cnt[k] === cnt[best] && nodeById[k].kind === 'aisle' && nodeById[best].kind !== 'aisle')
          ? k
          : best,
      null,
    )
    const label =
      nodeById[nodeId]?.label && nodeById[nodeId].label.includes(id)
        ? nodeById[nodeId].label
        : `${id} 교통 통제 구역`
    const PAD = 1.5
    const xs = ids.map((k) => nodeById[k].x)
    const ys = ids.map((k) => nodeById[k].y)
    let x0 = Math.min(...xs) - PAD
    let x1 = Math.max(...xs) + PAD
    let y0 = Math.min(...ys) - PAD
    let y1 = Math.max(...ys) + PAD
    if (x1 - x0 < 4) {
      const m = (x0 + x1) / 2
      x0 = m - 2
      x1 = m + 2
    }
    if (y1 - y0 < 4) {
      const m = (y0 + y1) / 2
      y0 = m - 2
      y1 = m + 2
    }
    TRAFFIC_ZONES.push({
      id,
      label,
      nodeId,
      edges: es.map((e) => [...e]),
      rect: { x: round(x0), y: round(y0), w: round(x1 - x0), d: round(y1 - y0) },
    })
  }

  // ---- 공장 크기
  const maxX = Math.max(0, ...ZONES.map((e) => e.x + e.w), ...NODES.map((n) => n.x))
  const maxY = Math.max(0, ...ZONES.map((e) => e.y + e.d), ...NODES.map((n) => n.y))
  const minXY = Math.min(
    0,
    ...ZONES.map((e) => Math.min(e.x, e.y)),
    ...NODES.map((n) => Math.min(n.x, n.y)),
  )
  if (minXY < 0) warn('zones', '좌표에 음수가 있음 → 공장 바닥 밖으로 나감')
  const FACTORY = {
    name: '의장공장',
    width: Math.ceil(maxX + 3),
    depth: Math.ceil(maxY + 3),
    aisleWidth: 4,
  }

  // ---- 운영 기준
  const SETTINGS = { items: [] }
  for (const r of settingRows) {
    const item = str(r.item)
    SETTINGS.items.push({
      item,
      value: r.value ?? null,
      unit: r.unit ?? null,
      basis: r.basis ?? null,
      tbd: r.tbd ?? null,
    })
    const key = SETTING_KEYS[item]
    if (!key) continue
    SETTINGS[key] = TEXT_SETTINGS.has(key) ? (r.value ?? null) : num(r.value)
  }
  for (const k of Object.values(SETTING_KEYS)) if (!(k in SETTINGS)) SETTINGS[k] = null

  // ---- AGV
  const AGV_FLEET = agvRows.map((a) => {
    const st = stationRowById[str(a.home_station)]
    return {
      id: str(a.agv_id),
      kind: NETWORK_OF[str(a.agv_kind)] || null,
      homeNode: st && nodeById[str(st.node_id)] ? str(st.node_id) : null,
      chargeZone: str(a.charge_zone) || null,
      batteryLow: num(a.battery_low_pct) ?? SETTINGS.batteryLow,
      batteryFull: num(a.battery_full_pct) ?? SETTINGS.batteryFull,
      speedEmpty: num(a.speed_empty_mps) ?? SETTINGS.speedEmpty,
      speedLoaded: num(a.speed_loaded_mps) ?? SETTINGS.speedLoaded,
      maxLoadKg: num(a.max_load_kg),
      comm: a.comm ?? null,
      job: a.job ?? null,
    }
  })
  const firstBody = AGV_FLEET.find((a) => a.kind === 'BODY')
  SETTINGS.bodySpeedEmpty = firstBody?.speedEmpty ?? SETTINGS.speedEmpty
  SETTINGS.bodySpeedLoaded = firstBody?.speedLoaded ?? SETTINGS.speedLoaded

  // ---- AGV 거점 (픽업·검사·대기·충전)
  const stNode = (pred) => {
    const s = stations.find((x) => pred(x) && nodeById[str(x.node_id)])
    return s ? str(s.node_id) : null
  }
  const kindOf = (s) => NETWORK_OF[str(s.agv_kind)]
  const pick =
    stNode((s) => kindOf(s) === 'PART' && /키트 적재/.test(str(s.station_type))) ||
    stNode((s) => kindOf(s) === 'PART' && zoneById[str(s.zone_id)]?.zoneType === '키팅')
  const pickup =
    stNode((s) => kindOf(s) === 'BODY' && /차체 적재/.test(str(s.station_type))) ||
    stNode((s) => kindOf(s) === 'BODY' && zoneById[str(s.zone_id)]?.zoneType === '버퍼')
  const inspect =
    stNode((s) => kindOf(s) === 'BODY' && str(s.zone_id) === INSPECTION_FLOW[0]) ||
    stNode((s) => kindOf(s) === 'BODY' && zoneById[str(s.zone_id)]?.zoneType === '검사')
  if (!pick) warn('stations', '부품 AGV 키트 적재 스테이션이 없음')
  if (!pickup) warn('stations', '차체 AGV 차체 적재(BF 출구) 스테이션이 없음')
  if (!inspect) warn('stations', '차체 AGV 검사 투입 스테이션이 없음')
  const avoid = new Set(TRAFFIC_ZONES.map((z) => z.nodeId))
  const nAgv = (k) => AGV_FLEET.filter((a) => a.kind === k).length
  const chargersOf = (net) =>
    NODES.filter((n) => n.network === net && n.kind === 'charge').map((n) => n.id)
  const FLEET_SITES = {
    PART: {
      pick,
      parks: pickParks('PART', nAgv('PART'), NODES, EDGES, avoid),
      chargers: chargersOf('PART'),
    },
    BODY: {
      pickup,
      inspect,
      parks: pickParks('BODY', nAgv('BODY'), NODES, EDGES, avoid),
      chargers: chargersOf('BODY'),
    },
  }
  for (const a of AGV_FLEET)
    if (!a.homeNode && a.kind) a.homeNode = FLEET_SITES[a.kind].parks[0] || null

  // ---- 키트 재고 기준
  const KIT_STOCK = inv.map((i) => ({
    zoneId: str(i.zone_id),
    kitCode: str(i.kit_code) || null,
    init: num(i.init_stock) ?? 0,
    max: num(i.max_stock) ?? 0,
    reorder: num(i.reorder_point) ?? 0,
    supplyQty: num(i.supply_qty) ?? 1,
  }))

  // ---- 사양·키트
  const SPEC_CODES = specs.map((s) => str(s.spec_code)).filter(Boolean)
  const SPEC_LABEL = {}
  const SPEC_CELL = {}
  const SPEC_OVERFLOW_CELL = {}
  const SPEC_KIT = {}
  const SPEC_MIX = []
  for (const s of specs) {
    const c = str(s.spec_code)
    if (!c) continue
    SPEC_LABEL[c] = str(s.spec_name) || c
    SPEC_CELL[c] = zoneById[str(s.default_cell)] ? str(s.default_cell) : null
    SPEC_OVERFLOW_CELL[c] = zoneById[str(s.overflow_cell)] ? str(s.overflow_cell) : null
    SPEC_KIT[c] = str(kits.find((k) => str(k.spec_code) === c)?.kit_code) || null
    SPEC_MIX.push([c, round((num(s.ratio) ?? 0) * 100, 4)])
  }
  const PART_FAMILIES = {}
  const PARTS = {}
  let spare = 0
  for (const k of kits) {
    const code = str(k.kit_code)
    if (!code) continue
    const spec = str(k.spec_code)
    const fam = SPEC_FAMILY[spec] || spec || code
    if (!PART_FAMILIES[fam]) {
      PART_FAMILIES[fam] = {
        label: str(k.kit_name) || code,
        color: FAMILY_COLOR[fam] || SPARE_COLORS[spare++ % SPARE_COLORS.length],
      }
    }
    const cells = str(k.cells)
      .split(/[,\s/]+/)
      .filter((c) => zoneById[c])
    PARTS[code] = {
      label: str(k.kit_name) || code,
      family: fam,
      unit: '세트',
      cell: cells[0] || null,
      cells,
      spec: spec || null,
      perVehicle: num(k.per_vehicle) ?? 1,
    }
  }
  PART_FAMILIES.BODY = { label: '도장 차체', color: FAMILY_COLOR.BODY }
  PARTS.BIW = { label: '도장 차체', family: 'BODY', unit: '대', cell: null, spec: null }

  // 작업지시서 단계 (라우팅). 셀 단계 zoneId = 'CELL' (사양에 따라 S1~S4)
  const ROUTE_STEPS = routing.map((r) => {
    const z = str(r.zone_id)
    return {
      seq: num(r.seq),
      zoneId: isCellStep(z) ? 'CELL' : z,
      label: str(r.task_name),
      result: str(r.has_result).startsWith('예'),
      hasStart: str(r.has_start_time).startsWith('예'),
    }
  })

  const unitById = Object.fromEntries(EQUIPMENT_UNITS.map((u) => [u.id, u]))

  return {
    FACTORY,
    BODY_AISLE_Y: commonAisleY(NODES, 'BODY'),
    PART_AISLE_Y: commonAisleY(NODES, 'PART'),
    ZONES,
    MAIN_FLOW,
    INSPECTION_FLOW,
    CELL_IDS,
    EQUIPMENT_UNITS,
    OTHER_DEVICES,
    NODES,
    EDGES,
    STATIONS,
    CELL_BODY_DOCK,
    CELL_KIT_DOCK,
    TRAFFIC_ZONES,
    AISLE_SEGMENTS: aisleSegments(NODES, EDGES),
    FLEET_SITES,
    AGV_FLEET,
    KIT_STOCK,
    SETTINGS,
    SPEC_CODES,
    SPEC_LABEL,
    SPEC_CELL,
    SPEC_OVERFLOW_CELL,
    SPEC_KIT,
    SPEC_MIX,
    PART_FAMILIES,
    PARTS,
    ROUTE_STEPS,
    // 찾기용
    zoneById,
    nodeById,
    unitById,
    issues,
  }
}

// ---------------------------------------------------------------- 도우미 (layout을 받는 순수 함수)

// 구역 안 설비 단위 (slot 순)
export function unitsOfZone(layout, zoneId) {
  return (layout?.EQUIPMENT_UNITS || [])
    .filter((u) => u.zoneId === zoneId)
    .sort((a, b) => a.slot - b.slot)
}

// 배터리 주의 기준(%): AGV 행 battery_low_pct → 운영 기준 '충전 진입 기준' → 기본값.
// AGV 카드·AGV 목록·3D 표지가 모두 이 값을 쓴다
export const BATTERY_LOW_DEFAULT = 20
export function agvBatteryLow(layout, agvId) {
  const f = (layout?.AGV_FLEET || []).find((a) => a.id === agvId)
  const v = f?.batteryLow ?? layout?.SETTINGS?.batteryLow
  return Number.isFinite(v) ? v : BATTERY_LOW_DEFAULT
}

// 구역 가운데 (레이아웃 좌표)
export function zoneCenter(layout, zoneId) {
  const e = layout?.zoneById?.[zoneId]
  return e ? { x: e.x + e.w / 2, y: e.y + e.d / 2 } : null
}

// 설비 ID → 그 설비가 있는 구역 ID 목록.
// 3D 설비 단위면 그 구역 하나, 여러 구역에 걸친 설비(예: Q-CV1 'Q1~Q3')면 구역 시트 순서로 펼친다. 모르면 []
export function zonesOfEquipment(layout, equipId, zoneIdHint = null) {
  if (!layout) return []
  const unit = layout.unitById?.[equipId]
  if (unit) return [unit.zoneId]
  const dev = (layout.OTHER_DEVICES || []).find((d) => d.id === equipId)
  const raw = str(dev?.zoneId || zoneIdHint)
  if (!raw) return []
  if (layout.zoneById[raw]) return [raw]
  const m = raw.match(/^(.+?)\s*~\s*(.+)$/)
  if (!m) return []
  const order = layout.ZONES.map((z) => z.id)
  const i = order.indexOf(m[1].trim())
  const j = order.indexOf(m[2].trim())
  if (i < 0 || j < 0) return []
  return order.slice(Math.min(i, j), Math.max(i, j) + 1)
}
