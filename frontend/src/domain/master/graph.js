// AGV 통로 그래프 도우미 (순수 함수). nodes = [{ id, x, y, ... }], edges = [[a, b, oneWay], ...]
// oneWay가 true면 a→b만 갈 수 있다(단방향, ADR-0023). 없거나 false면 양방향

export function buildAdj(nodes, edges) {
  const byId = Object.fromEntries(nodes.map((n) => [n.id, n]))
  const adj = Object.fromEntries(nodes.map((n) => [n.id, []]))
  for (const [a, b, oneWay] of edges) {
    if (!byId[a] || !byId[b]) continue
    const w = Math.hypot(byId[a].x - byId[b].x, byId[a].y - byId[b].y)
    adj[a].push({ to: b, w })
    if (!oneWay) adj[b].push({ to: a, w })
  }
  return { byId, adj }
}

// 한 점에서 모든 점까지 최단 거리 (노드 수가 적어 단순 다익스트라)
export function dijkstra(src, adj) {
  const dist = { [src]: 0 }
  const prev = {}
  const done = new Set()
  for (;;) {
    let u = null
    for (const k of Object.keys(dist)) if (!done.has(k) && (u == null || dist[k] < dist[u])) u = k
    if (u == null) break
    done.add(u)
    for (const { to, w } of adj[u] || []) {
      const d = dist[u] + w
      if (dist[to] == null || d < dist[to] - 1e-9) {
        dist[to] = d
        prev[to] = u
      }
    }
  }
  return { dist, prev }
}

// src → dst 최단 경로 노드 ID 목록. 갈 수 없으면 []
export function shortestPath(nodes, edges, src, dst) {
  const { byId, adj } = buildAdj(nodes, edges)
  if (!byId[src] || !byId[dst]) return []
  if (src === dst) return [src]
  const { prev } = dijkstra(src, adj)
  if (prev[dst] == null) return []
  const path = [dst]
  let v = dst
  while (v !== src) {
    v = prev[v]
    path.push(v)
  }
  return path.reverse()
}

// 좌표에서 가장 가까운 노드 (network를 주면 그 통로망 안에서만)
export function nearestNode(nodes, x, y, network = null) {
  let best = null
  let bestD = Infinity
  for (const n of nodes) {
    if (network && n.network !== network) continue
    const d = Math.hypot(n.x - x, n.y - y)
    if (d < bestD) {
      bestD = d
      best = n
    }
  }
  return best
}

// 통로망별 연결 덩어리 (덩어리 수가 1이면 모두 이어짐). 끊김 검사라 방향은 보지 않는다
export function networkComponents(nodes, edges) {
  // 세 번째 값(단방향)을 빼고 양방향으로 본다
  const { adj } = buildAdj(
    nodes,
    edges.map(([a, b]) => [a, b]),
  )
  const out = {}
  for (const net of new Set(nodes.map((n) => n.network))) {
    const ids = nodes.filter((n) => n.network === net).map((n) => n.id)
    const seen = new Set()
    const groups = []
    for (const s of ids) {
      if (seen.has(s)) continue
      const g = []
      const stack = [s]
      seen.add(s)
      while (stack.length) {
        const u = stack.pop()
        g.push(u)
        for (const { to } of adj[u]) {
          if (!seen.has(to)) {
            seen.add(to)
            stack.push(to)
          }
        }
      }
      groups.push(g)
    }
    out[net] = groups
  }
  return out
}
