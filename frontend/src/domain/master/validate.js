// 기준정보 검사 (목업 masterValidate.js에서 옮김). tools/master-data/test_master_data.py 규칙(KNOWN_GAPS 포함)을 JS로 옮기고,
// 화면 자동 구성에 꼭 필요한 검사를 더했다. vue 없이 쓰는 순수 모듈.
//
// validateMaster(sheets) → { errors: [{ sheet, row, field, message }], warnings: [...] }
//   sheet: 파일 키(zones …), row: 시트 줄 번호(머리글 = 1행, 첫 데이터 = 2행, 시트 전체 문제면 null), field: 열 이름 또는 null

import { SHEET_KEYS, PUBLIC_NAMES, NETWORK_OF } from './sheetDefs.js'
import { buildLayout, num } from './adapter.js'
import { networkComponents } from './graph.js'

// 시트에서 아직 정리하지 않은 칸. 여기 있는 빈틈은 오류가 아니다 (test_master_data.py와 같음)
export const KNOWN_GAPS = {
  'equipment.zone_id': new Set(['Q-CV1:Q1~Q3']),
  'tags.equip_id': new Set([
    'S2~S4-EQ1/EQ2',
    'S1~S4 (도킹 자리)',
    '메인 라인 (M1~M5)',
    'BF, S1~S4, Q1~Q3, M1~M5',
    'IN',
    'S1~S4 설비 ②',
    'Q1~Q3',
  ]),
  'routes.station': new Set(['R-C01', 'R-C02']),
  'routing.zone_id': new Set(['사양 시트의 셀 (S1~S4)']),
  'specs.cell': new Set(['CHASSIS']),
}

const ID_KEYS = [
  ['zones', 'zone_id'],
  ['stations', 'station_id'],
  ['nodes', 'node_id'],
  ['equipment', 'equip_id'],
  ['agvs', 'agv_id'],
  ['routes', 'route_id'],
  ['specs', 'spec_code'],
  ['kits', 'kit_code'],
]

// 꼭 있어야 하는 열. 없으면 그 시트 참조 검사는 건너뛰고 오류 1건
const NEED = {
  zones: ['zone_id', 'zone_type', 'x', 'y', 'w', 'h'],
  stations: ['station_id', 'zone_id', 'node_id', 'equip_id', 'agv_kind', 'station_type'],
  nodes: ['node_id', 'x', 'y', 'kind', 'network', 'station_id'],
  edges: ['from_node', 'to_node', 'network', 'length_m', 'traffic_zone'],
  equipment: ['equip_id', 'zone_id', 'equip_type'],
  tags: ['equip_id'],
  agvs: [
    'agv_id',
    'agv_kind',
    'home_station',
    'charge_zone',
    'battery_low_pct',
    'battery_full_pct',
  ],
  specs: ['spec_code', 'ratio', 'default_cell', 'overflow_cell'],
  routing: ['seq', 'zone_id'],
  kits: ['kit_code', 'spec_code'],
  inventory_policy: ['zone_id', 'kit_code', 'init_stock', 'max_stock', 'reorder_point'],
  production_plan: ['spec', 'qty'],
  codes: ['code_group', 'code'],
  route_matrix: ['from_station', 'to_station', 'node_path'],
  routes: ['route_id', 'from_station', 'to_station'],
  settings: ['item', 'value'],
}

const str = (v) => (v == null ? '' : String(v).trim())
const DIRECTIONS = new Set(['양방향', '단방향']) // 간선 방향 (ADR-0023)

// opts.optional: 없어도 되는 시트 키 (없으면 경고). opts.strict = false면 열 순서·꼭 필요한 열 검사를 경고로 낮춘다
// (서버 응답 {items}처럼 열 목록을 행 키에서 만든 경우. 화면 표시용 확인에 씀)
export function validateMaster(sheets, opts = {}) {
  const optional = new Set(opts.optional || [])
  const strict = opts.strict !== false
  const errors = []
  const warnings = []
  const err = (sheet, row, field, message) => errors.push({ sheet, row, field, message })
  const wrn = (sheet, row, field, message) => warnings.push({ sheet, row, field, message })
  const R = (i) => i + 2 // 시트 줄 번호

  if (!sheets || typeof sheets !== 'object') {
    err(null, null, null, '기준정보가 비어 있습니다')
    return { errors, warnings }
  }

  // ---------- 형식
  const ok = {}
  for (const key of SHEET_KEYS) {
    const body = sheets[key]
    if (!body) {
      if (optional.has(key)) wrn(key, null, null, '시트가 없습니다 (없어도 됨)')
      else err(key, null, null, '시트가 없습니다')
      continue
    }
    if (!Array.isArray(body.columns) || !Array.isArray(body.rows)) {
      err(key, null, null, '{sheet, columns, rows} 형식이 아닙니다')
      continue
    }
    if (!body.rows.length) err(key, null, null, '행이 없습니다')
    const cols = body.columns.join('\u0001')
    body.rows.forEach((r, i) => {
      if (!r || typeof r !== 'object') err(key, R(i), null, '행이 객체가 아닙니다')
      else if (strict && Object.keys(r).join('\u0001') !== cols)
        err(key, R(i), null, '열 이름·순서가 시트 머리글과 다릅니다')
    })
    ok[key] = true
  }
  const rows = (k) => (ok[k] ? sheets[k].rows.filter((r) => r && typeof r === 'object') : [])
  const has = (k, col) => ok[k] && sheets[k].columns.includes(col)
  for (const [k, cols] of Object.entries(NEED)) {
    if (!ok[k]) continue
    const miss = cols.filter((c) => !has(k, c))
    if (!miss.length) continue
    if (strict) {
      err(k, 1, miss.join(', '), `꼭 필요한 열이 없습니다: ${miss.join(', ')}`)
      ok[k] = false
    } else {
      wrn(k, 1, miss.join(', '), `열이 없어 빈 값으로 봅니다: ${miss.join(', ')}`)
    }
  }

  // ---------- ID
  for (const [k, col] of ID_KEYS) {
    const seen = new Map()
    rows(k).forEach((r, i) => {
      const id = str(r[col])
      if (!id) err(k, R(i), col, 'ID가 비어 있습니다')
      else if (seen.has(id)) err(k, R(i), col, `ID ${id}가 ${seen.get(id)}행과 겹칩니다`)
      else seen.set(id, R(i))
    })
  }
  {
    const seen = new Map()
    rows('codes').forEach((r, i) => {
      const k = `${str(r.code_group)}/${str(r.code)}`
      if (seen.has(k)) err('codes', R(i), 'code', `코드 ${k}가 ${seen.get(k)}행과 겹칩니다`)
      else seen.set(k, R(i))
    })
  }
  rows('routing').forEach((r, i) => {
    if (num(r.seq) !== i + 1)
      err('routing', R(i), 'seq', `순번은 1부터 차례로여야 합니다 (기대 ${i + 1}, 실제 ${r.seq})`)
  })
  for (const k of SHEET_KEYS) {
    if (!ok[k]) continue
    const text = JSON.stringify(sheets[k])
    for (const [original] of PUBLIC_NAMES)
      if (text.includes(original)) err(k, null, null, `상용 제품명 "${original}"이 남아 있습니다`)
  }

  const idx = (k, col) => Object.fromEntries(rows(k).map((r) => [str(r[col]), r]))
  const zones = idx('zones', 'zone_id')
  const stations = idx('stations', 'station_id')
  const nodes = idx('nodes', 'node_id')
  const equipment = idx('equipment', 'equip_id')
  const specs = idx('specs', 'spec_code')
  const kits = idx('kits', 'kit_code')

  // 빈틈 비교: 목록에 없는 새 빈틈 = 오류, 목록에 있는데 고쳐진 것 = 경고(목록에서 지울 것)
  const gaps = (gap, missing, sheet, field, rowOf) => {
    const known = KNOWN_GAPS[gap] || new Set()
    for (const m of missing)
      if (!known.has(m)) err(sheet, rowOf(m), field, `참조 대상이 없습니다: ${m}`)
    for (const k of known)
      if (!missing.has(k) && ok[sheet])
        wrn(sheet, null, field, `알려진 빈틈 "${k}"이 고쳐졌습니다 (KNOWN_GAPS에서 지울 것)`)
  }
  const rowWhere = (k, pred) => {
    const i = rows(k).findIndex(pred)
    return i >= 0 ? R(i) : null
  }

  // ---------- 참조
  rows('stations').forEach((s, i) => {
    if (!zones[str(s.zone_id)]) err('stations', R(i), 'zone_id', `없는 구역: ${s.zone_id}`)
    if (!nodes[str(s.node_id)]) err('stations', R(i), 'node_id', `없는 노드: ${s.node_id}`)
    if (s.equip_id && !equipment[str(s.equip_id)])
      err('stations', R(i), 'equip_id', `없는 설비: ${s.equip_id}`)
  })
  rows('nodes').forEach((n, i) => {
    if (!n.station_id) return
    const st = stations[str(n.station_id)]
    if (!st) err('nodes', R(i), 'station_id', `없는 스테이션: ${n.station_id}`)
    else if (str(st.node_id) !== str(n.node_id)) {
      err(
        'nodes',
        R(i),
        'station_id',
        `스테이션 ${n.station_id}의 node_id(${st.node_id})가 이 노드를 가리키지 않습니다`,
      )
    }
  })
  if (ok.nodes) {
    const linked = new Set(
      rows('nodes')
        .map((n) => str(n.station_id))
        .filter(Boolean),
    )
    rows('stations').forEach((s, i) => {
      if (!linked.has(str(s.station_id)))
        err(
          'stations',
          R(i),
          'station_id',
          `이 스테이션을 가리키는 노드가 없습니다: ${s.station_id}`,
        )
    })
  }
  rows('edges').forEach((e, i) => {
    const a = nodes[str(e.from_node)]
    const b = nodes[str(e.to_node)]
    if (!a) err('edges', R(i), 'from_node', `없는 노드: ${e.from_node}`)
    if (!b) err('edges', R(i), 'to_node', `없는 노드: ${e.to_node}`)
    if (a && str(a.network) !== str(e.network))
      err('edges', R(i), 'network', `${e.from_node}의 통로망(${a.network})과 다릅니다`)
    if (b && str(b.network) !== str(e.network))
      err('edges', R(i), 'network', `${e.to_node}의 통로망(${b.network})과 다릅니다`)
    if (!(num(e.length_m) > 0))
      err('edges', R(i), 'length_m', `길이는 0보다 커야 합니다: ${e.length_m}`)
    if (!DIRECTIONS.has(str(e.direction)))
      err('edges', R(i), 'direction', `방향은 양방향/단방향만 됩니다: ${e.direction}`)
  })
  {
    // 갈 수 있는 방향 'a|b'. 단방향은 from→to만 넣는다 (T3-109)
    const edgeSet = new Set(
      rows('edges').flatMap((e) => {
        const a = str(e.from_node)
        const b = str(e.to_node)
        return str(e.direction) === '단방향' ? [`${a}|${b}`] : [`${a}|${b}`, `${b}|${a}`]
      }),
    )
    rows('route_matrix').forEach((r, i) => {
      const path = str(r.node_path)
        .split('→')
        .map((p) => p.trim())
        .filter(Boolean)
      const fs = stations[str(r.from_station)]
      const ts = stations[str(r.to_station)]
      if (!fs) err('route_matrix', R(i), 'from_station', `없는 스테이션: ${r.from_station}`)
      else if (str(fs.node_id) !== path[0]) {
        err(
          'route_matrix',
          R(i),
          'node_path',
          `경로 시작(${path[0]})이 ${r.from_station} 노드(${fs.node_id})와 다릅니다`,
        )
      }
      if (!ts) err('route_matrix', R(i), 'to_station', `없는 스테이션: ${r.to_station}`)
      else if (str(ts.node_id) !== path[path.length - 1]) {
        err(
          'route_matrix',
          R(i),
          'node_path',
          `경로 끝(${path[path.length - 1]})이 ${r.to_station} 노드(${ts.node_id})와 다릅니다`,
        )
      }
      for (let j = 0; j + 1 < path.length; j++) {
        if (edgeSet.has(`${path[j]}|${path[j + 1]}`)) continue
        if (edgeSet.has(`${path[j + 1]}|${path[j]}`))
          err(
            'route_matrix',
            R(i),
            'node_path',
            `${path[j]} → ${path[j + 1]}: 단방향 간선을 거꾸로 지납니다`,
          )
        else err('route_matrix', R(i), 'node_path', `${path[j]} - ${path[j + 1]} 간선 없음`)
      }
    })
  }
  if (ok.equipment) {
    const missing = new Set(
      Object.entries(equipment)
        .filter(([, e]) => !zones[str(e.zone_id)])
        .map(([k, e]) => `${k}:${e.zone_id}`),
    )
    gaps('equipment.zone_id', missing, 'equipment', 'zone_id', (m) =>
      rowWhere('equipment', (e) => `${str(e.equip_id)}:${e.zone_id}` === m),
    )
  }
  if (ok.tags) {
    const missing = new Set(
      rows('tags')
        .filter((t) => !equipment[str(t.equip_id)])
        .map((t) => str(t.equip_id)),
    )
    gaps('tags.equip_id', missing, 'tags', 'equip_id', (m) =>
      rowWhere('tags', (t) => str(t.equip_id) === m),
    )
  }
  rows('agvs').forEach((a, i) => {
    if (!stations[str(a.home_station)])
      err('agvs', R(i), 'home_station', `없는 스테이션: ${a.home_station}`)
    if (!zones[str(a.charge_zone)]) err('agvs', R(i), 'charge_zone', `없는 구역: ${a.charge_zone}`)
    const lo = num(a.battery_low_pct)
    const hi = num(a.battery_full_pct)
    if (lo == null || hi == null || !(lo < hi)) {
      err(
        'agvs',
        R(i),
        'battery_low_pct',
        `충전 진입(${a.battery_low_pct})은 충전 완료(${a.battery_full_pct})보다 작아야 합니다`,
      )
    }
    if (!NETWORK_OF[str(a.agv_kind)])
      err('agvs', R(i), 'agv_kind', `AGV 종류는 '부품' 또는 '차체'여야 합니다: ${a.agv_kind}`)
  })
  if (ok.routes) {
    const missing = new Set(
      rows('routes')
        .filter((r) => !stations[str(r.from_station)] || !stations[str(r.to_station)])
        .map((r) => str(r.route_id)),
    )
    gaps('routes.station', missing, 'routes', 'from_station', (m) =>
      rowWhere('routes', (r) => str(r.route_id) === m),
    )
  }
  if (ok.routing) {
    const missing = new Set(
      rows('routing')
        .filter((r) => !zones[str(r.zone_id)])
        .map((r) => str(r.zone_id)),
    )
    gaps('routing.zone_id', missing, 'routing', 'zone_id', (m) =>
      rowWhere('routing', (r) => str(r.zone_id) === m),
    )
  }
  if (ok.specs) {
    const missing = new Set(
      Object.entries(specs)
        .filter(([, s]) => !zones[str(s.default_cell)] || !zones[str(s.overflow_cell)])
        .map(([k]) => k),
    )
    gaps('specs.cell', missing, 'specs', 'default_cell', (m) =>
      rowWhere('specs', (s) => str(s.spec_code) === m),
    )
    const sum = rows('specs').reduce((s, r) => s + (num(r.ratio) ?? NaN), 0)
    if (!(Math.abs(sum - 1) < 1e-6)) {
      err(
        'specs',
        null,
        'ratio',
        `사양 비율 합이 1이 아닙니다 (${Number.isNaN(sum) ? '숫자 아님' : Math.round(sum * 1e6) / 1e6})`,
      )
    }
  }
  rows('kits').forEach((k, i) => {
    if (!specs[str(k.spec_code)]) err('kits', R(i), 'spec_code', `없는 사양: ${k.spec_code}`)
  })
  rows('inventory_policy').forEach((p, i) => {
    if (!zones[str(p.zone_id)]) err('inventory_policy', R(i), 'zone_id', `없는 구역: ${p.zone_id}`)
    if (!kits[str(p.kit_code)])
      err('inventory_policy', R(i), 'kit_code', `없는 키트: ${p.kit_code}`)
    const ro = num(p.reorder_point)
    const init = num(p.init_stock)
    const max = num(p.max_stock)
    if (ro == null || init == null || max == null)
      err('inventory_policy', R(i), 'init_stock', '재고 값이 숫자가 아닙니다')
    else if (!(ro <= init && init <= max))
      err(
        'inventory_policy',
        R(i),
        'init_stock',
        `재주문점(${ro}) ≤ 초기(${init}) ≤ 최대(${max})가 아닙니다`,
      )
  })
  rows('production_plan').forEach((p, i) => {
    if (!specs[str(p.spec)]) err('production_plan', R(i), 'spec', `없는 사양: ${p.spec}`)
    if (!(num(p.qty) > 0)) err('production_plan', R(i), 'qty', `수량은 0보다 커야 합니다: ${p.qty}`)
  })

  // ---------- 화면 구성에 꼭 필요한 것
  rows('zones').forEach((z, i) => {
    for (const c of ['x', 'y', 'w', 'h'])
      if (num(z[c]) == null) err('zones', R(i), c, `구역 ${z.zone_id}의 ${c}가 숫자가 아닙니다`)
    for (const c of ['w', 'h'])
      if (num(z[c]) != null && num(z[c]) <= 0)
        err('zones', R(i), c, `구역 ${z.zone_id}의 ${c}는 0보다 커야 합니다`)
  })
  rows('nodes').forEach((n, i) => {
    for (const c of ['x', 'y'])
      if (num(n[c]) == null) err('nodes', R(i), c, `노드 ${n.node_id}의 ${c}가 숫자가 아닙니다`)
    if (!NETWORK_OF[str(n.network)])
      err('nodes', R(i), 'network', `통로망은 '부품' 또는 '차체'여야 합니다: ${n.network}`)
    if (!['aisle', 'dock', 'charge', 'park'].includes(str(n.kind))) {
      err('nodes', R(i), 'kind', `노드 종류는 aisle·dock·charge·park 중 하나여야 합니다: ${n.kind}`)
    }
  })
  {
    const kinds = rows('agvs').map((a) => NETWORK_OF[str(a.agv_kind)])
    if (ok.agvs && !kinds.includes('BODY'))
      err('agvs', null, 'agv_kind', '차체 AGV가 1대 이상 있어야 합니다')
    if (ok.agvs && !kinds.includes('PART'))
      err('agvs', null, 'agv_kind', '부품 AGV가 1대 이상 있어야 합니다')
  }

  // 실제 배치를 만들어 보고 확인 (위에서 형식 오류가 있으면 건너뜀)
  const structural = errors.some((e) =>
    /시트가 없습니다|형식이 아닙니다|꼭 필요한 열/.test(e.message),
  )
  if (!structural) {
    let L = null
    try {
      L = buildLayout(sheets)
    } catch (e) {
      err(null, null, null, `화면 배치를 만들지 못했습니다: ${e.message}`)
    }
    if (L) {
      for (const is of L.issues) wrn(is.sheet, null, null, is.message)
      if (!L.CELL_IDS.length) err('zones', null, 'zone_type', "셀(zone_type '셀') 구역이 없습니다")
      for (const c of L.CELL_IDS) {
        if (!L.CELL_BODY_DOCK[c])
          err('stations', null, 'zone_id', `셀 ${c}에 차체 AGV 도킹(차체 스테이션)이 없습니다`)
        if (!L.CELL_KIT_DOCK[c])
          err('stations', null, 'zone_id', `셀 ${c}에 부품 AGV 키트 도킹(키트 스테이션)이 없습니다`)
      }
      if (!L.MAIN_FLOW.length)
        err('routing', null, 'zone_id', '메인 라인 단계(셀 단계 앞)가 없습니다')
      if (!L.INSPECTION_FLOW.length)
        err('routing', null, 'zone_id', '검사 단계(셀 단계 뒤)가 없습니다')
      if (!L.FLEET_SITES.PART.pick)
        err('stations', null, 'station_type', "부품 AGV 키트 적재 스테이션('키트 적재')이 없습니다")
      if (!L.FLEET_SITES.BODY.pickup)
        err('stations', null, 'station_type', "차체 AGV 적재 스테이션('차체 적재')이 없습니다")
      if (!L.FLEET_SITES.BODY.inspect)
        err('stations', null, 'zone_id', '차체 AGV 검사 투입 스테이션이 없습니다')
      for (const k of ['PART', 'BODY']) {
        const name = k === 'PART' ? '부품' : '차체'
        if (!L.FLEET_SITES[k].chargers.length)
          wrn('nodes', null, 'kind', `${name} 통로망에 충전(charge) 노드가 없습니다`)
        const n = L.AGV_FLEET.filter((a) => a.kind === k).length
        if (L.FLEET_SITES[k].parks.length < n)
          wrn(
            'nodes',
            null,
            'kind',
            `${name} AGV ${n}대인데 대기 자리가 ${L.FLEET_SITES[k].parks.length}곳뿐입니다`,
          )
      }
      const comps = networkComponents(L.NODES, L.EDGES)
      for (const [net, groups] of Object.entries(comps)) {
        if (groups.length > 1) {
          const small = groups.slice().sort((a, b) => a.length - b.length)[0]
          err(
            'edges',
            null,
            null,
            `${net === 'PART' ? '부품' : '차체'} 통로망이 ${groups.length}덩어리로 끊겨 있습니다 (예: ${small.slice(0, 5).join(', ')})`,
          )
        }
      }
      for (const k of L.KIT_STOCK) {
        if (k.zoneId && !L.CELL_IDS.includes(k.zoneId))
          wrn('inventory_policy', null, 'zone_id', `키트 재고 구역 ${k.zoneId}가 셀이 아닙니다`)
      }
    }
  }
  return { errors, warnings }
}
