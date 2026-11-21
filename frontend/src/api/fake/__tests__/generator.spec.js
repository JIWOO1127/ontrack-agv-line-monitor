// @vitest-environment node
import { describe, it, expect } from 'vitest'
import { readFileSync, readdirSync } from 'node:fs'
import { resolve } from 'node:path'
import process from 'node:process'
import { createGenerator, seededRandom } from '../generator'
import { fakeSceneConfig } from '../runtime'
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

  it('라인 구역이 막히면 라인 막힘 경보(CRITICAL)를 열고 풀리면 해제한다 (서버 BasicAlertRules.onLine과 같은 규칙)', () => {
    const LINE = ['IN', 'M1', 'M2', 'M3', 'M4', 'M5', 'BF']
    const gen = createGenerator(sheets, { now: T0, random: seededRandom(9), config: QUIET })
    const msgs = run(gen, T0, T0 + 900_000, 200)
    const blockedZones = new Set(
      msgs
        .filter(
          (m) => m.kind === 'zone' && m.item.state === 'BLOCKED' && LINE.includes(m.item.zoneId),
        )
        .map((m) => m.item.zoneId),
    )
    expect(blockedZones.size).toBeGreaterThan(0) // 이 장면에서 실제로 막힌다
    const alerts = msgs.filter((m) => m.kind === 'alert' && m.item.kind === 'LINE_BLOCKED')
    // 막힌 구역마다 열린 CRITICAL 경보가 있고, 대상은 라인 구역뿐(셀 구역은 서버도 라인 상태가 아니라 경보 없음)
    for (const z of blockedZones)
      expect(
        alerts.some(
          (m) => m.item.target === z && m.item.level === 'CRITICAL' && m.item.state === 'OPEN',
        ),
      ).toBe(true)
    expect(alerts.every((m) => LINE.includes(m.item.target))).toBe(true)
    expect(alerts.some((m) => m.item.state === 'CLEARED')).toBe(true)
  })

  it('라인 막힘 경보는 같은 구역에서 막힌 동안 하나만 열려 있다', () => {
    const gen = createGenerator(sheets, { now: T0, random: seededRandom(9), config: QUIET })
    const msgs = run(gen, T0, T0 + 900_000, 200)
    const open = new Map() // 구역 → 지금 열려 있는 경보 id
    const wrong = [] // 해제하려는 경보가 열린 것이 아니거나, 이미 열린 구역에 새 경보가 겹쳐 열린 경우
    for (const m of msgs.filter((x) => x.kind === 'alert' && x.item.kind === 'LINE_BLOCKED')) {
      const { target, id, state } = m.item
      if (state === 'CLEARED') {
        if (open.get(target) !== id) wrong.push(`${target} ${id} 해제`)
        open.delete(target)
      } else if (!open.has(target)) {
        open.set(target, id)
      } else if (open.get(target) !== id) {
        wrong.push(`${target} ${id} 겹침`)
      }
    }
    expect(wrong).toEqual([])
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

describe('가짜 발생기 — AGV 진행 없음 (T3-76)', () => {
  const sheets = loadSheets()
  const CFG = {
    ...QUIET,
    stallEveryMs: 60000,
    stallAfterMs: 5000,
    stallHoldMs: 30000,
    stallReasons: ['NONE'], // 이 묶음은 이유 없는 멈춤(경보)만 본다. 이유가 있는 멈춤은 아래 묶음
  }

  it('작업 중 AGV가 멈추면 판정 시간 뒤 경보, 다시 움직이면 해제', () => {
    const gen = createGenerator(sheets, { now: T0, random: seededRandom(11), config: CFG })
    const msgs = run(gen, T0, T0 + 150000)
    const stalled = msgs.filter((m) => m.kind === 'alert' && m.item.kind === 'AGV_STALLED')
    const opened = stalled.find((m) => m.item.state === 'OPEN')
    expect(opened).toBeTruthy()
    const a = opened.item
    expect(a).toMatchObject({ level: 'WARNING', targetKind: 'AGV' })
    expect(a.target).toMatch(/^AGV-/)
    // #105 모양: 위치·작업은 원인 문구에만, 조치 코드 OBSTACLE_CHECK
    expect(a.causes[0].startsWith(`${a.target} 진행 없음: 위치 `)).toBe(true)
    expect(a.causes[0].endsWith('부터 정지')).toBe(true)
    expect(a.actionCodes).toEqual(['OBSTACLE_CHECK'])
    expect(a.nodeId).toBeUndefined()
    expect(a.openedAt - a.since).toBeGreaterThanOrEqual(CFG.stallAfterMs)

    // 멈춘 동안 그 AGV는 상태를 계속 보내지만(통신 정상) 위치가 그대로이고 driving=false
    const during = msgs.filter(
      (m) =>
        m.kind === 'agv' &&
        m.item.agvId === a.target &&
        m.at >= a.since + 1000 &&
        m.at < a.since + CFG.stallHoldMs - 1000,
    )
    expect(during.length).toBeGreaterThan(10)
    expect(during.every((m) => m.item.driving === false && m.item.comm === 'OK')).toBe(true)
    expect(new Set(during.map((m) => `${m.item.x},${m.item.y}`)).size).toBe(1)

    const cleared = stalled.find((m) => m.item.id === a.id && m.item.state === 'CLEARED')
    expect(cleared).toBeTruthy()
    expect(cleared.at - a.since).toBeGreaterThanOrEqual(CFG.stallHoldMs)
  })

  it('차체 AGV가 멈추면 메인 라인 정지 권고 원인 맨 앞에 붙는다', () => {
    const gen = createGenerator(sheets, { now: T0, random: seededRandom(11), config: CFG })
    // 시작 직후(warmup 0)는 달리는 차체 AGV가 없어 부품 AGV가 먼저 멈출 수 있다 → 첫 차체 AGV 진행 없음을 찾는다
    const msgs = run(gen, T0, T0 + 400000, 200)
    const a = msgs.find(
      (m) =>
        m.kind === 'alert' &&
        m.item.kind === 'AGV_STALLED' &&
        m.item.state === 'OPEN' &&
        m.item.target.startsWith('AGV-B'),
    )?.item
    expect(a).toBeTruthy()
    const withCause = msgs.find(
      (m) =>
        m.kind === 'alert' &&
        m.item.kind === 'LINE_STOP_RISK' &&
        m.item.causes[0]?.startsWith(`${a.target} 진행 없음 · `),
    )
    expect(withCause).toBeTruthy()
  })

  it('stallEveryMs 0이면 끈다', () => {
    const gen = createGenerator(sheets, {
      now: T0,
      random: seededRandom(11),
      config: { ...CFG, stallEveryMs: 0 },
    })
    const msgs = run(gen, T0, T0 + 150000)
    expect(msgs.some((m) => m.kind === 'alert' && m.item.kind === 'AGV_STALLED')).toBe(false)
  })
})

describe('가짜 발생기 — 멈춘 이유·통신 끊김 원인 (T3-76 AGV 이상 심각도)', () => {
  const sheets = loadSheets()
  const CFG = { ...QUIET, stallEveryMs: 40000, stallAfterMs: 5000, stallHoldMs: 20000 }
  const runWith = (config, ms) =>
    run(createGenerator(sheets, { now: T0, random: seededRandom(11), config }), T0, T0 + ms, 200)

  it('AGV 오류: 멈춘 동안 errors에 actionError, 풀리면 비운다. 경보는 없다', () => {
    const msgs = runWith({ ...CFG, stallReasons: ['ACTION_ERROR'] }, 120000)
    const bad = msgs.filter(
      (m) => m.kind === 'agv' && m.item.errors.some((e) => e.code === 'actionError'),
    )
    expect(bad.length).toBeGreaterThan(10)
    const id = bad[0].item.agvId
    const mine = bad.filter((m) => m.item.agvId === id)
    expect(mine.every((m) => !m.item.driving)).toBe(true)
    // 첫 멈춤 구간이 끝난 바로 다음 보고를 본다. 창 안에서 같은 AGV가 다시 멈출 수 있어
    // 마지막 멈춤 뒤로 보면 창 끝에 걸린다 (T3-91)
    const reports = msgs.filter((m) => m.kind === 'agv' && m.item.agvId === id && m.at >= bad[0].at)
    const releaseIdx = reports.findIndex(
      (m) => !m.item.errors.some((e) => e.code === 'actionError'),
    )
    expect(releaseIdx).toBeGreaterThan(0)
    const firstStallEnd = reports[releaseIdx - 1]
    const released = reports[releaseIdx]
    // 첫 멈춤은 stallHoldMs 동안 이어지고, 다음 멈춤(stallEveryMs 뒤)이 오기 전에 풀린다
    expect(firstStallEnd.at - bad[0].at).toBeGreaterThanOrEqual(CFG.stallHoldMs - 1000)
    expect(released.at - bad[0].at).toBeLessThan(CFG.stallHoldMs + CFG.stallEveryMs)
    expect(released.item.errors).toEqual([])
    expect(msgs.some((m) => m.kind === 'alert' && m.item.kind === 'AGV_STALLED')).toBe(false)
  })

  it('작업 막힘: task BLOCKED + block_cause, 풀리면 원래 단계로', () => {
    for (const [reason, cause] of [
      ['CANCELLED_LOADED', 'ORDER_CANCELLED_LOADED'],
      ['AGV_LOST', 'AGV_LOST'],
      ['ORDER_CANCELLED', 'ORDER_CANCELLED'],
    ]) {
      const msgs = runWith({ ...CFG, stallReasons: [reason] }, 120000)
      const tasks = msgs.filter((m) => m.kind === 'task')
      const blocked = tasks.find((m) => m.item.status === 'BLOCKED')
      expect(blocked?.item.blockCause).toBe(cause)
      const back = tasks.find(
        (m) =>
          m.item.taskId === blocked.item.taskId && m.at > blocked.at && m.item.status !== 'BLOCKED',
      )
      expect(back).toBeTruthy()
      expect(back.item.blockCause).toBe(null)
    }
  })

  it('이유는 돌아가며 쓴다 (기본: 이유 없음 → 오류 → 막힘…)', () => {
    const msgs = runWith(CFG, 200000)
    expect(msgs.some((m) => m.kind === 'alert' && m.item.kind === 'AGV_STALLED')).toBe(true)
    expect(
      msgs.some((m) => m.kind === 'agv' && m.item.errors.some((e) => e.code === 'actionError')),
    ).toBe(true)
  })

  it('통신 끊김 경보는 서버처럼 원인 4줄(코드 짝 causeItems)과 현장 확인 조치', () => {
    const msgs = runWith({ ...QUIET, commLossEveryMs: 20000, stallEveryMs: 0 }, 30000)
    const a = msgs.find((m) => m.kind === 'alert' && m.item.kind === 'COMM_LOST')?.item
    expect(a).toMatchObject({ level: 'WARNING', targetKind: 'AGV' })
    expect(a.causeItems.map((c) => c.code)).toEqual([
      'COMM_LOST',
      'AGV_LAST_NODE',
      expect.stringMatching(/^AGV_(NO_)?TRANSFER$/),
      'AGV_LOAD',
    ])
    expect(a.causes).toEqual(a.causeItems.map((c) => c.text))
    expect(a.suggestions[0]).toMatch(/^현장 확인 필요: AGV-/)
  })
})

describe('장면 바로가기 ?scene=stall', () => {
  const sheets = loadSheets()
  const mem = () => {
    const m = new Map()
    return {
      getItem: (k) => (m.has(k) ? m.get(k) : null),
      setItem: (k, v) => m.set(k, String(v)),
      removeItem: (k) => m.delete(k),
    }
  }

  it('주소의 scene을 읽고 탭에 기억, off로 끈다, 모르는 이름은 무시', () => {
    const st = mem()
    expect(fakeSceneConfig('?scene=stall', st)).toEqual({ stallFirstMs: 0, stallAfterMs: 3000 })
    expect(fakeSceneConfig('', st)).toEqual({ stallFirstMs: 0, stallAfterMs: 3000 })
    expect(fakeSceneConfig('?scene=off', st)).toEqual({})
    expect(fakeSceneConfig('', st)).toEqual({})
    expect(fakeSceneConfig('?scene=없음', st)).toEqual({})
    expect(fakeSceneConfig('?scene=stall', null)).toEqual({ stallFirstMs: 0, stallAfterMs: 3000 })
  })

  it('심각도별 바로가기: 이유 하나만 바로, 통신 끊김은 20초 뒤', () => {
    expect(fakeSceneConfig('?scene=stall-error', null).stallReasons).toEqual(['ACTION_ERROR'])
    expect(fakeSceneConfig('?scene=stall-loaded', null).stallReasons).toEqual(['CANCELLED_LOADED'])
    expect(fakeSceneConfig('?scene=stall-lost', null).stallReasons).toEqual(['AGV_LOST'])
    expect(fakeSceneConfig('?scene=stall-cancel', null).stallReasons).toEqual(['ORDER_CANCELLED'])
    expect(fakeSceneConfig('?scene=comm', null)).toMatchObject({
      commLossEveryMs: 40000,
      stallEveryMs: 0,
    })
  })

  it('바로가기마다 미리 돌리기 직후 그 이유가 나온다', () => {
    const first = (scene, pred, ms = 60000) => {
      const gen = createGenerator(sheets, {
        now: T0,
        random: seededRandom(11),
        config: {
          warmupMs: 300000,
          commLossEveryMs: 0,
          ...fakeSceneConfig(`?scene=${scene}`, null),
        },
      })
      gen.tick(T0)
      return run(gen, T0, T0 + ms, 200).find(pred)
    }
    const blocked = (cause) => (m) => m.kind === 'task' && m.item.blockCause === cause
    expect(
      first(
        'stall-error',
        (m) => m.kind === 'agv' && m.item.errors.some((e) => e.code === 'actionError'),
      ),
    ).toBeTruthy()
    expect(first('stall-loaded', blocked('ORDER_CANCELLED_LOADED'))).toBeTruthy()
    expect(first('stall-lost', blocked('AGV_LOST'))).toBeTruthy()
    expect(first('stall-cancel', blocked('ORDER_CANCELLED'))).toBeTruthy()
    expect(first('comm', (m) => m.kind === 'alert' && m.item.kind === 'COMM_LOST')).toBeTruthy()
  })

  it('미리 돌리기가 끝나자마자 진행 없음 경보가 열린다 (차체 AGV 기다림 포함 40초 안)', () => {
    const gen = createGenerator(sheets, {
      now: T0,
      random: seededRandom(11),
      config: { warmupMs: 300000, commLossEveryMs: 0, ...fakeSceneConfig('?scene=stall', null) },
    })
    gen.tick(T0)
    const msgs = run(gen, T0, T0 + 40000, 200)
    const a = msgs.find((m) => m.kind === 'alert' && m.item.kind === 'AGV_STALLED')
    expect(a).toBeTruthy()
    expect(a.item.target).toMatch(/^AGV-B/)
  })

  // T3-81 BF 정지 위험 요약 장면
  describe('BF 위험 장면 (?scene=bf-…)', () => {
    const BF_SCENES = [
      'bf-warning',
      'bf-critical',
      'bf-acked',
      'bf-cleared',
      'bf-unknown',
      'bf-unknown-held',
      'bf-cannot-clear',
    ]
    // 장면을 켜고 ms만큼 돌려 LINE_STOP_RISK 경보 메시지만 모은다
    const risks = (scene, ms = 3000) => {
      const gen = createGenerator(sheets, {
        now: T0,
        random: seededRandom(5),
        config: { warmupMs: 0, ...fakeSceneConfig(`?scene=${scene}`, null) },
      })
      gen.tick(T0)
      return run(gen, T0, T0 + ms, 500)
        .filter((m) => m.kind === 'alert' && m.item.kind === 'LINE_STOP_RISK')
        .map((m) => m.item)
    }

    it('장면 이름마다 설정이 있고 다른 이상 흉내는 꺼진다', () => {
      for (const name of BF_SCENES) {
        const cfg = fakeSceneConfig(`?scene=${name}`, null)
        expect(cfg.bfRiskScene).toBe(name.replace('bf-', ''))
        expect(cfg.stallEveryMs).toBe(0)
        expect(cfg.commLossEveryMs).toBe(0)
      }
    })

    it('장면을 안 켜면 기본 설정에는 BF 장면이 없다', () => {
      expect(fakeSceneConfig('', null)).toEqual({})
      expect(fakeSceneConfig('?scene=stall', null).bfRiskScene).toBeUndefined()
    })

    it('주의: 여유 80초, 점유 1/2, 원인·대응이 있다', () => {
      const a = risks('bf-warning').at(-1)
      expect(a).toMatchObject({
        level: 'WARNING',
        state: 'OPEN',
        marginSec: 80,
        marginState: 'NUMBER',
        target: 'BF',
      })
      expect(a.calc).toMatchObject({ bfOccupied: 1, tFullS: 140, tClearS: 60 })
      expect(a.calc.tFullS - a.calc.tClearS).toBe(a.marginSec)
      // 빈 칸 1개, 다음 차 60초 → BF 가 꽉 차는 시점 60초 (T3-87: t_full_s 는 입고 차단 시점이라 따로 둔다)
      expect(a.calc.tBfFullS).toBe(60)
      expect(a.causes.length).toBeGreaterThan(0)
      expect(a.suggestions.length).toBeGreaterThan(0)
    })

    it('위험: 여유 음수, BF 만차', () => {
      const a = risks('bf-critical').at(-1)
      expect(a).toMatchObject({ level: 'CRITICAL', state: 'OPEN', marginSec: -20 })
      expect(a.calc.bfOccupied).toBe(a.calc.bfCapacity)
      expect(a.calc.tFullS - a.calc.tClearS).toBe(a.marginSec)
      expect(a.calc.tBfFullS).toBe(0) // 이미 꽉 참
    })

    // T3-101: 가짜 모드에서도 결정 원인 강조·가장 위험했던 순간이 보이게 (서버 calc.primary_cause·worst 모양)
    it('장면 경보: 결정 원인·가장 위험했던 순간·원인 줄 code 가 있다', () => {
      const a = risks('bf-critical').at(-1)
      // eta_agv 60 > eta_cell 0 → AGV 쪽 (alerts.md "결정 원인")
      expect(a.calc.primaryCause).toBe('AGV_SHORTAGE')
      expect(a.calc.worst).toMatchObject({ marginS: -40, primaryCause: 'AGV_SHORTAGE' })
      expect(a.calc.worst.at).toBeLessThanOrEqual(a.updatedAt)
      expect(a.causeNoteCodes).toHaveLength(a.causes.length)
      expect(a.causeNoteCodes).toContain('BODY_AGV_SHORTAGE')
      // 비움 불가 장면의 worst 는 여유 null(비움 불가)
      expect(risks('bf-cannot-clear').at(-1).calc.worst.marginS).toBeNull()
    })

    it('확인함: 위험 단계는 그대로이고 상태만 ACKED, 누가 언제 확인했는지 있다', () => {
      const a = risks('bf-acked').at(-1)
      expect(a).toMatchObject({ level: 'CRITICAL', state: 'ACKED', marginSec: -20 })
      expect(a.ackedBy).toBeTruthy()
      expect(a.ackedAt).toBeGreaterThan(0)
      expect(a.clearedAt).toBeNull()
    })

    it('해소: 상태 CLEARED, 60초가 지나도 목록에서 지워지지 않게 갱신된다', () => {
      const a = risks('bf-cleared', 3000).at(-1)
      expect(a).toMatchObject({ state: 'CLEARED' })
      expect(a.clearedAt).toBeGreaterThan(0)
      const later = risks('bf-cleared', 100000).at(-1)
      expect(later.state).toBe('CLEARED')
      expect(later.updatedAt).toBeGreaterThan(T0 + 60000)
    })

    // 서버(#128) 모양: margin_state UNKNOWN + margin_s null, 단계는 그대로(처음부터 UNKNOWN 이면 WARNING, 위험이던 것은 CRITICAL 유지)
    it('판단 불가: 여유 null, 상태 UNKNOWN, 처음부터면 주의 (임의 숫자 없음)', () => {
      const a = risks('bf-unknown').at(-1)
      expect(a).toMatchObject({ level: 'WARNING', marginSec: null, marginState: 'UNKNOWN' })
      expect(a.suggestions).toEqual([])
    })

    it('직전 판정 유지: 위험이던 경보가 UNKNOWN (CRITICAL 유지)', () => {
      const a = risks('bf-unknown-held').at(-1)
      expect(a).toMatchObject({ level: 'CRITICAL', marginSec: null, marginState: 'UNKNOWN' })
    })

    it('비울 수 없음: 여유는 null, 상태 CANNOT_CLEAR, 비움 예상도 null', () => {
      const a = risks('bf-cannot-clear').at(-1)
      expect(a).toMatchObject({ level: 'CRITICAL', marginSec: null, marginState: 'CANNOT_CLEAR' })
      expect(a.calc.tClearS).toBeNull()
    })

    it('경보는 하나만 열리고 무작위 정지 권고로 바뀌지 않는다', () => {
      for (const name of BF_SCENES) {
        const ids = new Set(risks(name, 60000).map((a) => a.id))
        expect(ids.size).toBe(1)
      }
    })
  })
})
