// @vitest-environment node
import { describe, it, expect } from 'vitest'
import { readFileSync, readdirSync } from 'node:fs'
import { resolve } from 'node:path'
import process from 'node:process'
import { createGenerator, seededRandom } from '../generator'
import { buildGraph, isOnGraph, shortestPath } from '../graph'

// vitest root = frontend/
const DIR = resolve(process.cwd(), 'src/api/fake/master-data') + '/'
function loadSheets() {
  const out = {}
  for (const f of readdirSync(DIR))
    if (f.endsWith('.json')) out[f.replace('.json', '')] = JSON.parse(readFileSync(DIR + f, 'utf8'))
  return out
}

const T0 = Date.parse('2026-11-16T09:00:00+09:00')
const QUIET = { warmupMs: 0, commLossEveryMs: 0 }

// tick을 stepMs 간격으로 돌리며 메시지를 모은다
function run(gen, fromMs, toMs, stepMs = 100) {
  const msgs = []
  for (let t = fromMs + stepMs; t <= toMs; t += stepMs) {
    for (const m of gen.tick(t)) msgs.push({ ...m, at: t })
  }
  return msgs
}

describe('graph', () => {
  const s = loadSheets()
  const g = buildGraph(s.nodes.rows, s.edges.rows)

  it('기준정보 노드·간선으로 그래프를 만든다', () => {
    expect(g.nodes.size).toBe(s.nodes.rows.length)
    expect(g.edges.length).toBe(s.edges.rows.length)
  })

  it('BF 도킹에서 S2 도킹까지 차체 통로로 최단 경로를 찾는다', () => {
    const p = shortestPath(g, 'D_BF', 'D_S2')
    expect(p[0]).toBe('D_BF')
    expect(p.at(-1)).toBe('D_S2')
    expect(p).toContain('V_S2')
  })

  it('같은 노드면 그 노드 하나, 망이 다르면(부품 ↔ 차체) 길이 없다', () => {
    expect(shortestPath(g, 'D_BF', 'D_BF')).toEqual(['D_BF'])
    expect(shortestPath(g, 'D_BF', 'D_KT')).toBeNull()
    expect(shortestPath(g, 'D_BF', '없는노드')).toBeNull()
  })

  it('빈 기준정보도 오류 없이 빈 그래프', () => {
    const empty = buildGraph([], [])
    expect(empty.nodes.size).toBe(0)
    expect(isOnGraph(empty, 0, 0)).toBe(false)
  })
})

describe('가짜 발생기', () => {
  const sheets = loadSheets()

  it('AGV는 agvs 시트 대수만큼, AGV마다 초당 2번 메시지를 낸다', () => {
    const gen = createGenerator(sheets, { now: T0, random: seededRandom(1), config: QUIET })
    run(gen, T0, T0 + 1000) // 처음 1초는 버림
    const msgs = run(gen, T0 + 1000, T0 + 11000).filter((m) => m.kind === 'agv')
    const ids = sheets.agvs.rows.map((r) => r.agv_id)
    expect(new Set(msgs.map((m) => m.item.agvId))).toEqual(new Set(ids))
    for (const id of ids) {
      const mine = msgs.filter((m) => m.item.agvId === id)
      expect(mine.length).toBeGreaterThanOrEqual(19)
      expect(mine.length).toBeLessThanOrEqual(21)
      // 0.5초보다 촘촘하게 보내지 않는다
      for (let i = 1; i < mine.length; i++)
        expect(mine[i].at - mine[i - 1].at).toBeGreaterThanOrEqual(400)
    }
  })

  it('AGV는 언제나 자기 망(차체/부품)의 간선 위에만 있다', () => {
    const gen = createGenerator(sheets, { now: T0, random: seededRandom(7), config: QUIET })
    const g = gen.graph
    const msgs = run(gen, T0, T0 + 600_000, 250).filter((m) => m.kind === 'agv')
    expect(msgs.length).toBeGreaterThan(1000)
    const off = msgs
      .map((m) => m.item)
      .filter(
        (it) =>
          !isOnGraph(g, it.x, it.y, {
            network: it.kind === 'BODY' ? '차체' : '부품',
            tolerance: 0.01,
          }),
      )
      .map((it) => `${it.agvId} (${it.x}, ${it.y})`)
    expect(off).toEqual([])
    // 실제로 움직였다 (한 자리에 서 있지만은 않음)
    const moved = new Set(msgs.filter((m) => m.item.driving).map((m) => m.item.agvId))
    expect(moved.size).toBeGreaterThanOrEqual(3)
  })

  it('차량은 사양별 12단계(CHASSIS 11단계)를 지나 완료되고, 재작업 1회가 섞인다', () => {
    const gen = createGenerator(sheets, { now: T0, random: seededRandom(3), config: QUIET })
    run(gen, T0, T0 + 1_800_000, 500)
    const vs = gen.snapshot().vehicles
    const done = vs.filter((v) => v.status === 'DONE')
    expect(done.length).toBeGreaterThan(3)
    for (const v of vs) expect(v.steps.length).toBe(v.spec === 'CHASSIS' ? 11 : 12)
    for (const v of done) {
      // 모든 단계에 진입·완료 시각이 있다
      for (const st of v.steps) {
        expect(st.attempts.length).toBeGreaterThanOrEqual(1)
        expect(st.attempts.at(-1).endedAt).not.toBeNull()
        expect(st.attempts.at(-1).result).toBe(st.hasResult ? 'OK' : null)
      }
      expect(v.finishedAt).toBeGreaterThanOrEqual(v.createdAt)
    }
    const rework = done.find((v) => v.rework)
    expect(rework).toBeTruthy()
    const step = rework.steps.find((s) => s.attempts.length === 2)
    expect(step.attempts[0]).toMatchObject({ round: 1, result: 'NG' })
    expect(step.attempts[0].ngCode).toMatch(/^NG0\d$/)
    expect(step.attempts[1]).toMatchObject({ round: 2, result: 'OK', arrivedAt: null })
  })

  it('BF → 셀 → Q1 운반 task가 차체 AGV에 배정되어 완료된다', () => {
    const gen = createGenerator(sheets, { now: T0, random: seededRandom(5), config: QUIET })
    const msgs = run(gen, T0, T0 + 900_000, 500).filter((m) => m.kind === 'task')
    const done = msgs.filter(
      (m) => m.item.type === 'BODY_TRANSFER' && m.item.status === 'COMPLETED',
    )
    expect(done.length).toBeGreaterThan(2)
    for (const { item } of done) expect(item.agvId).toMatch(/^AGV-B/)
    const kit = msgs.filter((m) => m.item.type === 'KIT_SUPPLY' && m.item.status === 'COMPLETED')
    for (const { item } of kit) expect(item.agvId).toMatch(/^AGV-P/)
  })

  it('셀 키트 재고: 재고 기준으로 시작, 셀 작업마다 줄고 공급이 끝나면 찬다', () => {
    const gen = createGenerator(sheets, { now: T0, random: seededRandom(5), config: QUIET })
    const first = gen.snapshot().kitStocks
    expect(first.map((k) => `${k.zoneId}|${k.kitCode}`).sort()).toEqual([
      'S1|KIT-S1',
      'S2|KIT-S2',
      'S3|KIT-S3',
      'S4|KIT-S1',
      'S4|KIT-S2',
      'S4|KIT-S3',
    ])
    for (const k of first) expect(k.qty).toBeLessThanOrEqual(k.maxQty)
    const msgs = run(gen, T0, T0 + 900_000, 500).filter((m) => m.kind === 'kitStock')
    expect(msgs.length).toBeGreaterThan(0)
    for (const { item } of msgs) {
      expect(item.qty).toBeGreaterThanOrEqual(0)
      expect(item.qty).toBeLessThanOrEqual(item.maxQty)
      expect(item.inboundQty).toBeGreaterThanOrEqual(0)
    }
    // 셀·키트별로 줄어든 적(셀 작업)과 늘어난 적(공급 완료)이 모두 있다
    const last = new Map()
    let ups = 0
    let downs = 0
    for (const { item } of msgs) {
      const key = `${item.zoneId}|${item.kitCode}`
      if (last.has(key) && item.qty > last.get(key)) ups++
      if (last.has(key) && item.qty < last.get(key)) downs++
      last.set(key, item.qty)
    }
    expect(downs).toBeGreaterThan(0)
    expect(ups).toBeGreaterThan(0)
  })

  it('정지 권고 2종이 뜨고(주의 → 정지 권고, 정지 → 재가동) 해제된다', () => {
    const gen = createGenerator(sheets, { now: T0, random: seededRandom(9), config: QUIET })
    const msgs = run(gen, T0, T0 + 300_000, 200).filter((m) => m.kind === 'alert')
    const risk = msgs.filter((m) => m.item.kind === 'LINE_STOP_RISK')
    expect(risk.some((m) => m.item.level === 'WARNING')).toBe(true)
    expect(risk.some((m) => m.item.level === 'CRITICAL' && m.item.marginSec < 0)).toBe(true)
    expect(risk.some((m) => m.item.state === 'CLEARED')).toBe(true)
    const idle = msgs.filter((m) => m.item.kind === 'INSPECTION_IDLE')
    expect(idle.some((m) => m.item.advice === 'STOP')).toBe(true)
    expect(idle.some((m) => m.item.advice === 'RESTART')).toBe(true)
    expect(idle.some((m) => m.item.state === 'CLEARED')).toBe(true)
    expect(idle.find((m) => m.item.nextArrivalSec != null)).toBeTruthy()
  })

  it('권고 확인: OPEN → ACKED, 두 번 확인해도 같은 결과, 없는 id는 null', () => {
    const gen = createGenerator(sheets, { now: T0, random: seededRandom(9), config: QUIET })
    run(gen, T0, T0 + 40_000, 200)
    const open = gen.snapshot().alerts.find((a) => a.state === 'OPEN')
    expect(open).toBeTruthy()
    const a1 = gen.ack(open.id, '홍길동')
    expect(a1).toMatchObject({ id: open.id, state: 'ACKED', ackedBy: '홍길동' })
    const a2 = gen.ack(open.id, '다른 사람')
    expect(a2.ackedBy).toBe('홍길동')
    expect(a2.ackedAt).toBe(a1.ackedAt)
    expect(gen.ack('ALR-없음', 'x')).toBeNull()
    // 확인한 내용이 실시간 메시지로도 나간다
    expect(
      gen
        .tick(T0 + 40_100)
        .some((m) => m.kind === 'alert' && m.item.id === open.id && m.item.state === 'ACKED'),
    ).toBe(true)
  })

  it('미리 돌려 두면 처음부터 차량·AGV가 있다', () => {
    const gen = createGenerator(sheets, { now: T0, random: seededRandom(2) })
    const s = gen.snapshot()
    expect(s.agvs.length).toBe(sheets.agvs.rows.length)
    expect(s.vehicles.length).toBeGreaterThan(0)
    expect(s.equipments.length).toBe(sheets.equipment.rows.length)
    expect(s.zones.find((z) => z.zoneId === 'BF')).toBeTruthy()
  })

  it('같은 시각으로 두 번 tick 하면 두 번째는 메시지가 없다', () => {
    const gen = createGenerator(sheets, { now: T0, random: seededRandom(4), config: QUIET })
    gen.tick(T0 + 1000)
    expect(gen.tick(T0 + 1000)).toEqual([])
    expect(gen.tick(T0 + 500)).toEqual([]) // 과거 시각은 무시
  })

  it('기준정보가 비어 있어도 멈추지 않는다', () => {
    const gen = createGenerator({}, { now: T0, random: seededRandom(1), config: QUIET })
    expect(() => run(gen, T0, T0 + 5000)).not.toThrow()
    expect(gen.snapshot().agvs).toEqual([])
  })
})
