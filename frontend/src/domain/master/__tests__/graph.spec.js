import { describe, it, expect } from 'vitest'
import { buildAdj, shortestPath, networkComponents } from '../graph'

// 10 m 네모. A(0,0) B(10,0) C(10,10) D(0,10)
const nodes = [
  { id: 'A', x: 0, y: 0, network: 'BODY' },
  { id: 'B', x: 10, y: 0, network: 'BODY' },
  { id: 'C', x: 10, y: 10, network: 'BODY' },
  { id: 'D', x: 0, y: 10, network: 'BODY' },
]
const ring = [
  ['A', 'B'],
  ['B', 'C'],
  ['C', 'D'],
  ['D', 'A'],
]
// 같은 네모를 단방향으로 A→B→C→D→A (세 번째 값 true = 단방향)
const oneWayRing = ring.map(([a, b]) => [a, b, true])

describe('graph — 방향 (T3-109)', () => {
  it('단방향 간선은 a→b만 이웃으로 넣는다', () => {
    const { adj } = buildAdj(nodes, oneWayRing)
    expect(adj.A.map((e) => e.to)).toEqual(['B'])
    expect(adj.B.map((e) => e.to)).toEqual(['C'])
  })

  it('단방향이면 최단 경로가 역방향 간선을 쓰지 않고 돌아간다', () => {
    expect(shortestPath(nodes, oneWayRing, 'B', 'A')).toEqual(['B', 'C', 'D', 'A'])
    expect(shortestPath(nodes, oneWayRing, 'A', 'B')).toEqual(['A', 'B'])
  })

  it('갈 방향이 없으면 빈 경로', () => {
    const line = [['A', 'B', true]]
    expect(shortestPath(nodes, line, 'B', 'A')).toEqual([])
  })

  it('양방향(세 번째 값 없음·false)은 지금과 같다', () => {
    expect(shortestPath(nodes, ring, 'B', 'A')).toEqual(['B', 'A'])
    const flagged = ring.map(([a, b]) => [a, b, false])
    expect(shortestPath(nodes, flagged, 'B', 'A')).toEqual(['B', 'A'])
    const { adj } = buildAdj(nodes, ring)
    expect(adj.A.map((e) => e.to).sort()).toEqual(['B', 'D'])
  })

  it('끊김 검사(덩어리)는 방향을 보지 않는다', () => {
    const line = [
      ['A', 'B', true],
      ['C', 'B', true],
      ['C', 'D', true],
    ]
    expect(networkComponents(nodes, line).BODY).toHaveLength(1)
  })
})
