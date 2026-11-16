// 기준정보 노드·간선 → 길 찾기 그래프 (가짜 발생기 전용, 순수 함수)
// 좌표는 m, 원점 좌상단, x 동쪽, y 남쪽. 간선 길이는 두 노드 사이 직선 거리로 쓴다(AGV가 그 선 위로만 다니게).

export function buildGraph(nodeRows, edgeRows) {
  const nodes = new Map()
  for (const r of nodeRows || []) {
    const x = Number(r?.x)
    const y = Number(r?.y)
    if (!r?.node_id || !Number.isFinite(x) || !Number.isFinite(y)) continue
    const id = String(r.node_id)
    nodes.set(id, {
      id,
      x,
      y,
      kind: r.kind ?? null,
      network: r.network ?? null,
      stationId: r.station_id ?? null,
    })
  }
  const adj = new Map([...nodes.keys()].map((id) => [id, []]))
  const edges = []
  for (const e of edgeRows || []) {
    const a = nodes.get(String(e?.from_node))
    const b = nodes.get(String(e?.to_node))
    if (!a || !b || a === b) continue
    const len = Math.hypot(b.x - a.x, b.y - a.y)
    edges.push({ from: a.id, to: b.id, network: e.network ?? a.network, len })
    adj.get(a.id).push({ to: b.id, len })
    if (e.direction !== '단방향') adj.get(b.id).push({ to: a.id, len })
  }
  return { nodes, adj, edges }
}

// 최단 경로(다익스트라). 노드가 40개 안팎이라 단순 배열로 충분하다. 길이 없으면 null.
export function shortestPath(graph, from, to) {
  if (!graph.nodes.has(from) || !graph.nodes.has(to)) return null
  if (from === to) return [from]
  const dist = new Map([[from, 0]])
  const prev = new Map()
  const done = new Set()
  for (;;) {
    let u = null
    let best = Infinity
    for (const [id, d] of dist) {
      if (!done.has(id) && d < best) {
        best = d
        u = id
      }
    }
    if (u === null) return null
    if (u === to) break
    done.add(u)
    for (const { to: v, len } of graph.adj.get(u)) {
      const nd = best + len
      if (nd < (dist.get(v) ?? Infinity)) {
        dist.set(v, nd)
        prev.set(v, u)
      }
    }
  }
  const path = [to]
  while (path[0] !== from) path.unshift(prev.get(path[0]))
  return path
}

export function pathLength(graph, ids) {
  let sum = 0
  for (let i = 1; i < (ids?.length ?? 0); i++) {
    const a = graph.nodes.get(ids[i - 1])
    const b = graph.nodes.get(ids[i])
    sum += Math.hypot(b.x - a.x, b.y - a.y)
  }
  return sum
}

export function distanceToSegment(px, py, ax, ay, bx, by) {
  const dx = bx - ax
  const dy = by - ay
  const l2 = dx * dx + dy * dy
  const t = l2 === 0 ? 0 : Math.max(0, Math.min(1, ((px - ax) * dx + (py - ay) * dy) / l2))
  return Math.hypot(px - (ax + t * dx), py - (ay + t * dy))
}

// (x, y)가 간선(network가 주어지면 그 망의 간선) 위에 있는지
export function isOnGraph(graph, x, y, { network = null, tolerance = 0.01 } = {}) {
  return graph.edges.some((e) => {
    if (network && e.network !== network) return false
    const a = graph.nodes.get(e.from)
    const b = graph.nodes.get(e.to)
    return distanceToSegment(x, y, a.x, a.y, b.x, b.y) <= tolerance
  })
}
