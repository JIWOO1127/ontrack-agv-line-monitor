import { describe, it, expect } from 'vitest'
import {
  agvBatteryLow,
  buildLayout,
  zoneKind,
  unitsOfZone,
  zoneCenter,
  zonesOfEquipment,
} from '../adapter'
import { networkComponents, shortestPath, nearestNode } from '../graph'
import { loadGithubSheets, loadLoopSheets, clone } from './loadMaster'

const gh = loadGithubSheets()

describe('buildLayout — GitHub 기준정보 세트', () => {
  const L = buildLayout(gh)
  const nb = L.nodeById

  it('구역 19개, 공정 흐름, 셀 4개', () => {
    expect(L.ZONES).toHaveLength(19)
    expect(L.MAIN_FLOW).toEqual(['IN', 'M1', 'M2', 'M3', 'M4', 'M5', 'BF'])
    expect(L.INSPECTION_FLOW).toEqual(['Q1', 'Q2', 'Q3', 'OUT'])
    expect(L.CELL_IDS).toEqual(['S1', 'S2', 'S3', 'S4'])
    expect(L.zoneById['CH-A'].kind).toBe('pad')
    expect(L.zoneById.S1.kind).toBe('cell')
    expect(L.zoneById.BF.kind).toBe('conveyor')
  })

  it('노드·간선: 모든 간선 끝점이 있고 양 끝 통로망이 같음', () => {
    expect(L.NODES.length).toBe(46)
    expect(L.EDGES.every(([a, b]) => nb[a] && nb[b])).toBe(true)
    expect(L.EDGES.every(([a, b]) => nb[a].network === nb[b].network)).toBe(true)
    const comps = networkComponents(L.NODES, L.EDGES)
    expect(comps.PART).toHaveLength(1)
    expect(comps.BODY).toHaveLength(1)
    expect(L.AISLE_SEGMENTS.length).toBeGreaterThan(0)
  })

  it('셀마다 차체 도킹(BODY)·키트 도킹(PART)', () => {
    for (const c of L.CELL_IDS) {
      expect(nb[L.CELL_BODY_DOCK[c]]?.network).toBe('BODY')
      expect(nb[L.CELL_KIT_DOCK[c]]?.network).toBe('PART')
    }
  })

  it('AGV 거점: 대기 자리 ≥ 대수, 충전 노드, 적재·검사 투입', () => {
    for (const k of ['PART', 'BODY']) {
      const n = L.AGV_FLEET.filter((a) => a.kind === k).length
      expect(n).toBeGreaterThan(0)
      expect(L.FLEET_SITES[k].parks.length).toBeGreaterThanOrEqual(n)
      expect(L.FLEET_SITES[k].parks.every((id) => nb[id]?.network === k)).toBe(true)
      expect(L.FLEET_SITES[k].chargers.length).toBeGreaterThan(0)
      expect(L.FLEET_SITES[k].chargers.every((id) => nb[id]?.kind === 'charge')).toBe(true)
    }
    expect(nb[L.FLEET_SITES.PART.pick]).toBeTruthy()
    expect(nb[L.FLEET_SITES.BODY.pickup]).toBeTruthy()
    expect(nb[L.FLEET_SITES.BODY.inspect]).toBeTruthy()
    expect(L.AGV_FLEET.every((a) => nb[a.homeNode])).toBe(true)
  })

  it('AGV 대기 자리: AGV마다 서로 다른 대기(park) 노드, 같은 종류끼리 3 m 이상 떨어짐', () => {
    const homes = L.AGV_FLEET.map((a) => a.homeNode)
    expect(new Set(homes).size).toBe(homes.length)
    for (const a of L.AGV_FLEET) {
      expect(nb[a.homeNode].kind).toBe('park')
      expect(nb[a.homeNode].network).toBe(a.kind)
    }
    for (const k of ['PART', 'BODY']) {
      const ps = L.AGV_FLEET.filter((a) => a.kind === k).map((a) => nb[a.homeNode])
      for (let i = 0; i < ps.length; i++)
        for (let j = i + 1; j < ps.length; j++)
          expect(Math.hypot(ps[i].x - ps[j].x, ps[i].y - ps[j].y)).toBeGreaterThanOrEqual(3)
    }
  })

  it('설비 단위: 셀 설비(STATUS) 8대, PLC·충전기·Q-CV1은 따로', () => {
    expect(L.EQUIPMENT_UNITS.filter((u) => u.signal === 'STATUS')).toHaveLength(8)
    const other = L.OTHER_DEVICES.map((d) => d.id)
    expect(other).toContain('Q-CV1')
    expect(other).toContain('S1-PLC1')
    expect(L.unitById['S1-EQ1'].slot).toBe(0)
    expect(unitsOfZone(L, 'S4').map((u) => u.slot)).toEqual([0, 1])
  })

  it('스테이션 → 노드 (task 목적지용)', () => {
    expect(L.STATIONS['ST-BF-OUT'].nodeId).toBe('D_BF')
    expect(L.STATIONS['ST-BF-OUT'].agvKind).toBe('BODY')
  })

  it('구역·노드가 공장 바닥 안, 교통 통제 구역 노드 존재', () => {
    expect(L.ZONES.every((e) => e.x + e.w <= L.FACTORY.width && e.y + e.d <= L.FACTORY.depth)).toBe(
      true,
    )
    expect(L.NODES.every((n) => n.x <= L.FACTORY.width && n.y <= L.FACTORY.depth)).toBe(true)
    expect(
      L.TRAFFIC_ZONES.every((z) => nb[z.nodeId] && z.edges.every(([a, b]) => nb[a] && nb[b])),
    ).toBe(true)
  })

  it('운영 기준·사양·라우팅', () => {
    expect(L.SETTINGS.taktSec).toBe(124)
    expect(L.SETTINGS.items.length).toBeGreaterThan(0)
    expect(L.SPEC_CELL.CARGO).toBe('S2')
    expect(L.SPEC_KIT.CARGO).toBe('KIT-S2')
    expect(L.PARTS['KIT-S2'].family).toBe('CARGO')
    expect(L.ROUTE_STEPS).toHaveLength(12)
    expect(L.ROUTE_STEPS[7].zoneId).toBe('CELL')
  })

  it('같은 입력을 두 번 넣어도 같은 결과, 입력은 바뀌지 않음', () => {
    const before = JSON.stringify(gh)
    const a = buildLayout(gh)
    const b = buildLayout(gh)
    expect(JSON.stringify(a)).toBe(JSON.stringify(b))
    expect(JSON.stringify(gh)).toBe(before)
    expect(a.ZONES).not.toBe(b.ZONES) // 전역 공유 없이 새 객체
  })

  it('구역 가운데·여러 구역에 걸친 설비', () => {
    expect(zoneCenter(L, 'S1')).toEqual({ x: 2.9 + 8.2, y: 30 })
    expect(zoneCenter(L, 'NOPE')).toBeNull()
    expect(zonesOfEquipment(L, 'Q-CV1')).toEqual(['Q1', 'Q2', 'Q3'])
    expect(zonesOfEquipment(L, 'S2-EQ1')).toEqual(['S2'])
    expect(zonesOfEquipment(L, 'S1-PLC1')).toEqual(['S1'])
    expect(zonesOfEquipment(L, 'X-1')).toEqual([])
    expect(zonesOfEquipment(null, 'S2-EQ1')).toEqual([])
  })
})

describe('buildLayout — 빈 값·틀린 값', () => {
  it('빈 입력이면 빈 배치 (예외 없음)', () => {
    for (const input of [{}, null, undefined]) {
      const L = buildLayout(input)
      expect(L.ZONES).toEqual([])
      expect(L.NODES).toEqual([])
      expect(L.FACTORY.width).toBe(3)
    }
  })

  it('좌표가 숫자가 아닌 구역·노드는 빼고 경고', () => {
    const s = clone(gh)
    s.zones.rows[0].x = '가운데'
    s.nodes.rows[0].y = null
    const L = buildLayout(s)
    expect(L.ZONES).toHaveLength(18)
    expect(L.NODES).toHaveLength(45)
    expect(L.issues.some((i) => i.sheet === 'zones')).toBe(true)
    expect(L.issues.some((i) => i.sheet === 'nodes')).toBe(true)
  })

  it('없는 노드를 가리키는 간선은 뺌', () => {
    const s = clone(gh)
    s.edges.rows[0].to_node = 'N_NOPE'
    const L = buildLayout(s)
    expect(L.EDGES).toHaveLength(gh.edges.rows.length - 1)
    expect(L.issues.some((i) => i.sheet === 'edges')).toBe(true)
  })
})

describe('zoneKind', () => {
  it('zone_type과 설비 종류로 정함', () => {
    expect(zoneKind('셀')).toBe('cell')
    expect(zoneKind('충전')).toBe('pad')
    expect(zoneKind('컨베이어', ['로봇'])).toBe('cell')
    expect(zoneKind('컨베이어', ['리프터'])).toBe('lift')
    expect(zoneKind('검사', ['부스 (사람)'])).toBe('manual')
    expect(zoneKind('모름', [])).toBe('conveyor')
  })
})

describe('graph', () => {
  const L = buildLayout(gh)
  it('최단 경로: 같은 통로망 안에서 이어짐', () => {
    const p = shortestPath(L.NODES, L.EDGES, L.FLEET_SITES.BODY.pickup, L.CELL_BODY_DOCK.S1)
    expect(p[0]).toBe(L.FLEET_SITES.BODY.pickup)
    expect(p[p.length - 1]).toBe(L.CELL_BODY_DOCK.S1)
    const es = new Set(L.EDGES.map(([a, b]) => [a, b].sort().join('|')))
    for (let i = 1; i < p.length; i++) expect(es.has([p[i - 1], p[i]].sort().join('|'))).toBe(true)
  })
  it('다른 통로망·없는 노드면 빈 경로, 같은 노드면 [노드]', () => {
    expect(shortestPath(L.NODES, L.EDGES, L.CELL_BODY_DOCK.S1, L.CELL_KIT_DOCK.S1)).toEqual([])
    expect(shortestPath(L.NODES, L.EDGES, 'NOPE', 'D_BF')).toEqual([])
    expect(shortestPath(L.NODES, L.EDGES, 'D_BF', 'D_BF')).toEqual(['D_BF'])
  })
  it('가까운 노드', () => {
    const d = L.nodeById.D_BF
    expect(nearestNode(L.NODES, d.x + 0.1, d.y, 'BODY').id).toBe('D_BF')
    expect(nearestNode([], 0, 0)).toBeNull()
  })
})

describe('agvBatteryLow — 배터리 주의 기준 하나로', () => {
  it('AGV 행 → 운영 기준 → 기본 20', () => {
    const L = buildLayout(gh)
    const id = L.AGV_FLEET[0].id
    expect(agvBatteryLow(L, id)).toBe(L.AGV_FLEET[0].batteryLow)
    expect(
      agvBatteryLow(
        { AGV_FLEET: [{ id: 'A', batteryLow: 35 }], SETTINGS: { batteryLow: 25 } },
        'A',
      ),
    ).toBe(35)
    expect(agvBatteryLow({ AGV_FLEET: [], SETTINGS: { batteryLow: 25 } }, 'X')).toBe(25)
    expect(agvBatteryLow(null, 'X')).toBe(20)
  })
})

describe('buildLayout — 단방향 순환로 지도 (T3-109)', () => {
  const loop = loadLoopSheets()
  const L = buildLayout(loop)
  const rows = loop.edges.rows

  it('EDGES = [from, to, 단방향 여부]. 방향을 버리지 않는다', () => {
    expect(L.EDGES).toHaveLength(rows.length)
    expect(L.EDGES.filter((e) => e[2] === true)).toHaveLength(
      rows.filter((r) => r.direction === '단방향').length,
    )
    expect(L.EDGES).toContainEqual(['V_S1', 'VS0158', true])
    expect(L.EDGES.every((e) => typeof e[2] === 'boolean')).toBe(true)
  })

  it('옛 지도(전부 양방향)는 모두 false', () => {
    expect(buildLayout(gh).EDGES.every((e) => e[2] === false)).toBe(true)
  })

  it('최단 경로가 거리표(route_matrix) node_path와 같다 (방향 있는 그래프)', () => {
    const nodeOf = Object.fromEntries(loop.stations.rows.map((s) => [s.station_id, s.node_id]))
    for (const r of loop.route_matrix.rows) {
      const want = r.node_path.split('→').map((p) => p.trim())
      expect(shortestPath(L.NODES, L.EDGES, nodeOf[r.from_station], nodeOf[r.to_station])).toEqual(
        want,
      )
    }
  })

  it('대기 자리·통로 덩어리·교통 구역이 깨지지 않는다', () => {
    expect(L.FLEET_SITES.BODY.parks.length).toBeGreaterThan(0)
    expect(L.FLEET_SITES.PART.parks.length).toBeGreaterThan(0)
    const comps = networkComponents(L.NODES, L.EDGES)
    expect(comps.BODY).toHaveLength(1)
    expect(comps.PART).toHaveLength(1)
    expect(
      L.TRAFFIC_ZONES.every((z) => z.edges.every(([a, b]) => L.nodeById[a] && L.nodeById[b])),
    ).toBe(true)
    expect(L.AISLE_SEGMENTS.length).toBeGreaterThan(0)
  })
})
