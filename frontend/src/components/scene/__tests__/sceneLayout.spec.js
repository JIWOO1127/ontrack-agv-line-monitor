import { describe, it, expect } from 'vitest'
import { buildLayout } from '@/domain/master/adapter'
import { loadGithubSheets, loadLoopSheets } from '@/domain/master/__tests__/loadMaster'
import {
  createSceneLayout,
  unitLocalX,
  unitAtLocalX,
  pointOf,
  zoneStates,
  placeInZone,
  placeVehicles,
  cargoOf,
  agvTag,
  taskOfAgv,
  agvRoute,
  etaLabel,
  alertMarks,
  BED_H,
  JIG_H,
  EMPTY_FACTORY,
} from '../sceneLayout'
import { stateTone, worstState, equipColor, mixHex, grayOf, COLORS } from '../colors'

const L = buildLayout(loadGithubSheets())
const S = createSceneLayout(L)

describe('createSceneLayout', () => {
  it('layout 좌표 → three 좌표 (공장 가운데가 원점)', () => {
    expect(S.toWorld(0, 0)).toEqual({ x: -L.FACTORY.width / 2, y: 0, z: -L.FACTORY.depth / 2 })
    expect(S.toWorld(L.FACTORY.width / 2, L.FACTORY.depth / 2, 3)).toEqual({ x: 0, y: 3, z: 0 })
  })

  it('라인 구간: 메인 M1~M5 한 줄, 검사 Q1~Q3 한 줄', () => {
    expect(S.runs.map((r) => r.items.map((e) => e.id))).toEqual([
      ['M1', 'M2', 'M3', 'M4', 'M5'],
      ['Q1', 'Q2', 'Q3'],
    ])
    expect(S.RUN_OF.get('M3')).toBe(S.runs[0])
    expect(S.RUN_OF.has('BF')).toBe(false)
    expect(S.PRODUCTION_ZONES).toEqual([...L.MAIN_FLOW, ...L.CELL_IDS, ...L.INSPECTION_FLOW])
  })

  it('layout이 없으면 빈 바닥', () => {
    const E = createSceneLayout(null)
    expect(E.FACTORY).toEqual(EMPTY_FACTORY)
    expect(E.ZONES).toEqual([])
    expect(E.PRODUCTION_ZONES).toEqual([])
    expect(E.unitsOfZone('S1')).toEqual([])
  })
})

describe('설비 배치·고르기', () => {
  it('설비 2대면 서쪽·동쪽, 1대면 가운데', () => {
    const e = S.zoneById.S1
    expect(unitLocalX(e, 0, 2)).toBeLessThan(0)
    expect(unitLocalX(e, 1, 2)).toBeGreaterThan(0)
    expect(unitLocalX(e, 0, 1)).toBe(0)
  })
  it('클릭 x로 설비 고르기', () => {
    expect(unitAtLocalX(S, 'S1', -5)).toBe('S1-EQ1')
    expect(unitAtLocalX(S, 'S1', 5)).toBe('S1-EQ2')
    expect(unitAtLocalX(S, 'M1', 3)).toBe('M1-EQ1')
    expect(unitAtLocalX(S, 'NOPE', 0)).toBeNull()
  })
  it('구역·노드 → 바닥 점', () => {
    const n = L.nodeById.D_BF
    expect(pointOf(S, 'D_BF')).toEqual({ x: n.x, y: n.y })
    const z = L.zoneById.S2
    expect(pointOf(S, 'S2')).toEqual({ x: z.x + z.w / 2, y: z.y + z.d - 1.2 })
    expect(pointOf(S, 'NOPE')).toBeNull()
  })
})

describe('색 결정', () => {
  it('정상 흰색, DOWN 빨강, STOP·STARVED·BLOCKED 주황, UNKNOWN 회색', () => {
    expect(equipColor('RUN')).toBe(COLORS.equipment)
    expect(equipColor('IDLE')).toBe(COLORS.equipment)
    expect(equipColor(undefined)).toBe(COLORS.equipment)
    expect(stateTone('DOWN')).toBe('critical')
    for (const s of ['STOP', 'STARVED', 'BLOCKED']) expect(stateTone(s)).toBe('warning')
    expect(stateTone('UNKNOWN')).toBe('unknown')
    expect(equipColor('DOWN')).not.toBe(equipColor('STOP'))
    expect(equipColor('UNKNOWN')).not.toBe(COLORS.equipment)
  })
  it('가장 나쁜 상태', () => {
    expect(worstState(['RUN', 'STOP', 'DOWN'])).toBe('DOWN')
    expect(worstState(['RUN', 'IDLE'])).toBe('IDLE')
    expect(worstState(['X'])).toBeNull()
    expect(worstState([])).toBeNull()
    expect(worstState(null)).toBeNull()
  })
  it('색 섞기·회색', () => {
    expect(mixHex('#000000', '#FFFFFF', 0.5)).toBe('#808080')
    expect(mixHex('#000000', '#FFFFFF', 2)).toBe('#FFFFFF')
    expect(grayOf('#FF0000')).toBe('#808080')
  })
})

describe('구역 상태', () => {
  it('설비·라인 상태 중 가장 나쁜 것, 여러 구역 설비는 펼침', () => {
    const m = zoneStates(
      S,
      {
        'S2-EQ1': { equipId: 'S2-EQ1', zoneId: 'S2', state: 'RUN' },
        'S2-EQ2': { equipId: 'S2-EQ2', zoneId: 'S2', state: 'DOWN' },
        'Q-CV1': { equipId: 'Q-CV1', zoneId: 'Q1~Q3', state: 'STOP' },
      },
      { BF: { zoneId: 'BF', state: 'BLOCKED', bufferUsed: 2, bufferCapacity: 2 } },
    )
    expect(m.get('S2')).toMatchObject({
      state: 'DOWN',
      tone: 'critical',
      units: { 'S2-EQ1': 'RUN', 'S2-EQ2': 'DOWN' },
    })
    // 검사 컨베이어(Q-CV1) 정지는 계획 정지: 글자는 '정지', 색은 칠하지 않음 (T3-59)
    expect(m.get('Q2')).toMatchObject({ state: 'STOP', tone: null, plannedStop: true })
    expect(m.get('BF')).toMatchObject({ state: 'BLOCKED', bufferUsed: 2, bufferCapacity: 2 })
    expect(m.has('S1')).toBe(false)
  })
  it('계획 정지보다 나쁜 상태가 있으면 그것을 글자·색으로', () => {
    const q = (state) => ({ 'Q-CV1': { equipId: 'Q-CV1', zoneId: 'Q1~Q3', state } })
    expect(zoneStates(S, q('DOWN')).get('Q1')).toMatchObject({ state: 'DOWN', tone: 'critical' })
    expect(zoneStates(S, q('UNKNOWN')).get('Q1')).toMatchObject({ tone: 'unknown' })
    const blocked = zoneStates(S, q('STOP'), { Q1: { zoneId: 'Q1', state: 'BLOCKED' } })
    expect(blocked.get('Q1')).toMatchObject({
      state: 'BLOCKED',
      tone: 'warning',
      plannedStop: false,
    })
    expect(blocked.get('Q2')).toMatchObject({ state: 'STOP', tone: null, plannedStop: true })
    // 가동이면 계획 정지 아님
    expect(zoneStates(S, q('RUN')).get('Q1')).toMatchObject({
      state: 'RUN',
      tone: null,
      plannedStop: false,
    })
  })
  // T3-81: 라인 막힘(LINE_BLOCKED)은 배너가 위험(빨강)이므로 지도 구역도 빨강
  const lb = (o = {}) => ({
    id: 'A1',
    kind: 'LINE_BLOCKED',
    level: 'CRITICAL',
    state: 'OPEN',
    target: 'BF',
    targetKind: 'ZONE',
    ...o,
  })
  it('라인 막힘 경보가 열려 있으면(확인해도) 그 구역은 빨강, 해제·경보 없음이면 주황', () => {
    const zones = { BF: { zoneId: 'BF', state: 'BLOCKED' } }
    const at = (alerts) => zoneStates(S, null, zones, alerts).get('BF')
    expect(at({ A1: lb() })).toMatchObject({
      state: 'BLOCKED',
      tone: 'critical',
      lineBlocked: true,
    })
    expect(at([lb({ state: 'ACKED' })])).toMatchObject({ tone: 'critical', lineBlocked: true })
    expect(at([lb({ state: 'CLEARED' })])).toMatchObject({ tone: 'warning', lineBlocked: false })
    expect(at()).toMatchObject({ state: 'BLOCKED', tone: 'warning', lineBlocked: false })
  })
  it('라인 막힘 경보가 구역 상태보다 먼저 와도 막힘·빨강, 모르는 구역·다른 경보는 무시', () => {
    expect(zoneStates(S, null, null, [lb({ target: 'M5' })]).get('M5')).toMatchObject({
      state: 'BLOCKED',
      tone: 'critical',
    })
    const other = [lb({ target: 'NOPE' }), lb({ id: 'A2', kind: 'EQUIP_FAULT', target: 'S2' })]
    expect(zoneStates(S, null, null, other).size).toBe(0)
  })
  it('고장이 같이 있으면 글자는 고장, 색은 빨강. 같은 경보 두 번이어도 같다', () => {
    const eq = { 'S2-EQ2': { equipId: 'S2-EQ2', zoneId: 'S2', state: 'DOWN' } }
    const once = zoneStates(S, eq, null, [lb({ target: 'S2' })]).get('S2')
    expect(once).toMatchObject({ state: 'DOWN', tone: 'critical', lineBlocked: true })
    expect(zoneStates(S, eq, null, [lb({ target: 'S2' }), lb({ target: 'S2' })]).get('S2')).toEqual(
      once,
    )
  })
  it('빈 값·모르는 구역은 건너뜀', () => {
    expect(zoneStates(S, null, undefined).size).toBe(0)
    expect(zoneStates(S, { a: {} }, { b: { zoneId: 'NOPE', state: 'STOP' } }).size).toBe(0)
  })
})

describe('차체 위치', () => {
  it('라인 위는 컨베이어 높이, 셀은 받침 높이, BF는 칸', () => {
    expect(placeInZone(S, 'M2').h).toBe(BED_H)
    expect(placeInZone(S, 'S1').h).toBe(JIG_H)
    const bf = S.zoneById.BF
    expect(placeInZone(S, 'BF', 0, 2).x).toBeGreaterThan(placeInZone(S, 'BF', 1, 2).x)
    expect(placeInZone(S, 'BF', 0, 2).x).toBeLessThan(bf.x + bf.w)
    expect(placeInZone(S, 'NOPE')).toBeNull()
  })
  it('같은 구역 차는 겹치지 않게, AGV 위 차는 agvId, 완료·위치 없음은 뺌', () => {
    const vehicles = {
      A: { bodyNo: 'A', status: 'IN_PROGRESS', currentZone: 'M2', createdAt: 1 },
      B: { bodyNo: 'B', status: 'IN_PROGRESS', currentZone: 'M2', createdAt: 2 },
      C: { bodyNo: 'C', status: 'IN_PROGRESS', currentZone: 'BF', createdAt: 3 },
      D: { bodyNo: 'D', status: 'DONE', currentZone: 'OUT', createdAt: 4 },
      E: { bodyNo: 'E', status: 'IN_PROGRESS', currentZone: null, createdAt: 5 },
    }
    const agvs = { 'AGV-B01': { agvId: 'AGV-B01', loads: [{ loadId: 'C', loadType: 'BODY' }] } }
    const out = placeVehicles(S, vehicles, agvs)
    expect(out.map((o) => o.bodyNo)).toEqual(['A', 'B', 'C'])
    const [a, b, c] = out
    expect(a.x).toBeGreaterThan(b.x) // 먼저 들어온 차가 동쪽
    expect(c).toMatchObject({ agvId: 'AGV-B01', x: null })
    expect(placeVehicles(S, {}, {})).toEqual([])
    expect(placeVehicles(S, null, null)).toEqual([])
  })
})

describe('AGV', () => {
  it('운송물 색: 차체, 키트 코드, 모르는 키트', () => {
    expect(cargoOf(L, [{ loadId: 'PV5-1', loadType: 'BODY' }]).family).toBe('BODY')
    expect(cargoOf(L, [{ loadId: 'KIT-S2', loadType: 'KIT' }]).family).toBe('CARGO')
    expect(cargoOf(L, [{ loadId: 'KIT-S1-0007', loadType: 'KIT' }]).family).toBe('SEAT')
    expect(cargoOf(L, [{ loadId: '??', loadType: 'KIT' }]).family).toBe('KIT')
    expect(cargoOf(L, [])).toBeNull()
    expect(cargoOf(L, undefined)).toBeNull()
  })
  it('태그: 통신 끊김 > 오류, 배터리 낮음, 수동', () => {
    expect(agvTag({ agvId: 'X', comm: 'LOST', errors: [{ text: '장애물' }] }, L)).toEqual({
      text: '통신 끊김',
      cls: 'is-lost',
    })
    expect(
      agvTag(
        { agvId: 'X', comm: 'OK', errors: [{ code: 'E1', text: '장애물' }], batteryPct: 90 },
        L,
      ),
    ).toEqual({ text: '장애물', cls: 'is-fault' })
    expect(
      agvTag({ agvId: 'X', comm: 'OK', errors: [], batteryPct: 5, mode: 'MANUAL' }, L).text,
    ).toBe('배터리 5% · 수동')
    expect(agvTag({ agvId: 'X', comm: 'OK', errors: [], batteryPct: 80 }, L).text).toBe('')
    expect(agvTag(null, L)).toEqual({ text: '', cls: '' })
  })
  it('현재 task: taskId 우선, 없으면 진행 중인 것', () => {
    const tasks = {
      T1: { taskId: 'T1', agvId: 'A', status: 'DONE' },
      T2: { taskId: 'T2', agvId: 'A', status: 'RUNNING' },
      T3: { taskId: 'T3', agvId: 'C', status: 'TO_PICKUP' },
    }
    expect(taskOfAgv({ agvId: 'C', taskId: 'T3' }, tasks).taskId).toBe('T3')
    expect(taskOfAgv({ agvId: 'A', taskId: null }, tasks).taskId).toBe('T2')
    expect(taskOfAgv({ agvId: 'B' }, tasks)).toBeNull()
    expect(taskOfAgv(null, tasks)).toBeNull()
  })
  it('현재 task: VDA 5050 orderId는 끝나도 남는다 → 끝난 task보다 진행 중인 새 task (T3-80)', () => {
    const tasks = {
      T1: { taskId: 'T1', agvId: 'A', status: 'COMPLETED' },
      T2: { taskId: 'T2', agvId: 'A', status: 'ASSIGNED' },
    }
    expect(taskOfAgv({ agvId: 'A', taskId: 'T1' }, tasks).taskId).toBe('T2')
    // 진행 중인 것이 없으면 끝난 task라도 돌려준다 (카드에 마지막 작업 표시)
    expect(taskOfAgv({ agvId: 'A', taskId: 'T1' }, { T1: tasks.T1 }).taskId).toBe('T1')
  })
  it('경로: 지금 위치 → 통로 노드 → 목적지 스테이션', () => {
    const from = L.nodeById.D_BF
    const agv = { agvId: 'AGV-B01', x: from.x, y: from.y, lastNodeId: 'D_BF' }
    const r = agvRoute(S, agv, { toStation: 'ST-S1-N', etaS: 42 })
    expect(r.destNodeId).toBe('D_S1')
    expect(r.destLabel).toBe('S1 북쪽 도킹')
    expect(r.etaS).toBe(42)
    expect(r.points[0]).toEqual({ x: from.x, y: from.y })
    const end = r.points[r.points.length - 1]
    expect(end).toEqual({ x: L.nodeById.D_S1.x, y: L.nodeById.D_S1.y })
    expect(agvRoute(S, agv, null)).toBeNull()
  })

  describe('단계별 목적지 (T3-80)', () => {
    const kt = L.nodeById.D_KT
    const part = { agvId: 'AGV-P01', x: kt.x, y: kt.y, lastNodeId: 'D_KT' }
    const kit = (status, extra = {}) => ({
      taskId: 'K1',
      status,
      fromStation: 'ST-KT',
      toStation: 'ST-S1-S',
      etaS: 30,
      ...extra,
    })
    const end = (r) => r.points[r.points.length - 1]

    it('ASSIGNED·TO_PICKUP: 싣는 곳(출발지)으로, 도착 시간은 안 붙인다', () => {
      for (const status of ['ASSIGNED', 'TO_PICKUP']) {
        const r = agvRoute(S, part, kit(status))
        expect(r.leg).toBe('PICKUP')
        expect(r.destNodeId).toBe('D_KT')
        expect(r.etaS).toBeNull()
        expect(end(r)).toEqual({ x: kt.x, y: kt.y })
      }
    })
    it('LOADING·TO_DROPOFF·UNLOADING: 내릴 곳(도착지)으로', () => {
      for (const status of ['LOADING', 'TO_DROPOFF', 'UNLOADING']) {
        const r = agvRoute(S, part, kit(status))
        expect(r.leg).toBe('DROPOFF')
        expect(r.destNodeId).toBe('D_S1S')
        // 내려놓는 중이면 이미 도착 → 도착 시간은 안 붙인다 (AGV 카드와 같다)
        expect(r.etaS).toBe(status === 'UNLOADING' ? null : 30)
      }
    })
    it('도착 시각: task를 받은 시각 + eta_s (카드와 같은 값), 지나면 "지남"', () => {
      const at = Date.UTC(2026, 10, 19, 7, 34, 29) // 16:34:29 KST
      const r = agvRoute(
        S,
        part,
        kit('TO_DROPOFF', { etaS: 65, updatedAt: at, assignment: { assignedAt: at - 60_000 } }),
      )
      expect(r.etaAt).toBe(at + 65000)
      expect(etaLabel(r, at + 10000)).toBe('도착 16:35:34')
      expect(etaLabel(r, at + 66000)).toBe('도착 16:35:34 지남')
    })
    it('도착 시각: 받은 시각이 없으면 남은 시간, 값이 없거나 0·내려놓는 중·싣는 곳이면 안 붙인다', () => {
      expect(etaLabel(agvRoute(S, part, kit('TO_DROPOFF', { etaS: 65 })), 0)).toBe('도착까지 1:05')
      const at = { updatedAt: 1 }
      expect(etaLabel(agvRoute(S, part, kit('TO_DROPOFF', { etaS: 0, ...at })), 0)).toBe('')
      expect(etaLabel(agvRoute(S, part, kit('TO_DROPOFF', { etaS: null, ...at })), 0)).toBe('')
      expect(etaLabel(agvRoute(S, part, kit('UNLOADING', at)), 0)).toBe('')
      expect(etaLabel(agvRoute(S, part, kit('TO_PICKUP', at)), 0)).toBe('')
      expect(etaLabel(null, 0)).toBe('')
    })
    it('차체 AGV도 같다: 싣으러 가는 중이면 BF', () => {
      const s1 = L.nodeById.D_S1
      const body = { agvId: 'AGV-B01', x: s1.x, y: s1.y, lastNodeId: 'D_S1' }
      const t = { status: 'TO_PICKUP', fromStation: 'ST-BF-OUT', toStation: 'ST-S2-N' }
      expect(agvRoute(S, body, t).destNodeId).toBe('D_BF')
      expect(agvRoute(S, body, { ...t, status: 'TO_DROPOFF' }).destNodeId).toBe('D_S2')
    })
    it('출발지가 없거나 단계를 모르면 도착지', () => {
      expect(agvRoute(S, part, kit('TO_PICKUP', { fromStation: null })).destNodeId).toBe('D_S1S')
      expect(agvRoute(S, part, kit(undefined)).destNodeId).toBe('D_S1S')
    })
  })

  describe('경로 정보 없음 (T3-80)', () => {
    const kt = L.nodeById.D_KT
    const idle = { agvId: 'AGV-P01', x: kt.x, y: kt.y, lastNodeId: 'D_KT', driving: false }

    it('작업도 없고 쉬는 중이면 아무것도 안 그린다', () => {
      expect(agvRoute(S, idle, null)).toBeNull()
      expect(agvRoute(S, { ...idle, remainingNodes: 0 }, null)).toBeNull()
    })
    it('작업 번호는 있는데 화면이 그 작업을 모르고 갈 길이 남았으면 이유를 돌려준다', () => {
      const r = agvRoute(S, { ...idle, taskId: 'T-9', remainingNodes: 3, driving: true }, null)
      expect(r.points).toEqual([])
      // 작업 번호는 AGV 카드 "현재 task"에 있으므로 이름표에는 안 쓴다
      expect(r.missing).toBe('경로 정보 없음: 작업 정보 대기 중')
    })
    it('작업 없이 움직이는 것(복귀 등)은 오류가 아니다 → 아무것도 안 그린다', () => {
      expect(agvRoute(S, { ...idle, driving: true }, null)).toBeNull()
      expect(agvRoute(S, { ...idle, remainingNodes: 3 }, null)).toBeNull()
    })
    it('충전 이동(FMS 주문 번호 CHG-…, 운반 작업 아님)은 아무것도 안 그린다', () => {
      const charging = { ...idle, taskId: 'CHG-AGV-P01-1795074187083-1', remainingNodes: 4 }
      expect(agvRoute(S, charging, null)).toBeNull()
    })
    it('남은 노드가 0·모름이면(끝난 작업 번호가 남은 경우) 아무것도 안 그린다', () => {
      expect(agvRoute(S, { ...idle, taskId: 'T-9', remainingNodes: 0 }, null)).toBeNull()
      expect(agvRoute(S, { ...idle, taskId: 'T-9' }, null)).toBeNull()
    })
    it('작업은 있는데 목적지를 기준정보에서 못 찾으면', () => {
      const r = agvRoute(S, idle, { taskId: 'K1', status: 'TO_DROPOFF', toStation: 'NOPE' })
      expect(r.points).toEqual([])
      expect(r.missing).toBe('경로 정보 없음: 목적지 NOPE 기준정보에 없음')
      expect(
        agvRoute(S, idle, { taskId: 'K1', status: 'TO_DROPOFF', toStation: null }).missing,
      ).toBe('경로 정보 없음: 작업에 목적지 없음')
    })
    it('끝난 작업이면 경로를 안 그린다', () => {
      expect(agvRoute(S, idle, { status: 'COMPLETED', toStation: 'ST-S1-S' })).toBeNull()
    })
  })
})

describe('경보 표시', () => {
  it('열린 WARNING·CRITICAL만, 구역·설비 대상, 같은 곳은 묶음', () => {
    const marks = alertMarks(S, {
      1: { id: '1', level: 'WARNING', state: 'OPEN', target: 'BF', title: '정지 주의' },
      2: { id: '2', level: 'CRITICAL', state: 'ACKED', target: 'BF', title: '정지 권고' },
      3: { id: '3', level: 'CRITICAL', state: 'CLEARED', target: 'S1', title: '해제됨' },
      4: { id: '4', level: 'INFO', state: 'OPEN', target: 'S2', title: '정보' },
      5: { id: '5', level: 'WARNING', state: 'OPEN', target: 'Q-CV1', title: '검사 라인 대기' },
      6: { id: '6', level: 'WARNING', state: 'OPEN', target: 'AGV-B01', title: 'AGV' },
    })
    expect(marks).toHaveLength(2)
    const bf = marks.find((m) => m.key === 'BF')
    expect(bf).toMatchObject({ level: 'CRITICAL', rows: ['정지 주의', '정지 권고'] })
    expect(marks.find((m) => m.key === 'Q1')).toBeTruthy()
    // 이름표를 누르면 서랍에서 보여 줄 경보: 그 자리의 가장 심각한 것(같으면 먼저 온 것)
    expect(bf.focusId).toBe('2')
    expect(marks.find((m) => m.key === 'Q1').focusId).toBe('5')
    expect(alertMarks(S, null)).toEqual([])
  })

  it('묶은 메인 라인 막힘은 첫 구역이 아니라 메인 라인 전체의 가운데에 하나만 표시한다', () => {
    const line = ['IN', 'M1', 'M2', 'M3', 'M4', 'M5'].map((id) => S.zoneById[id])
    const x0 = Math.min(...line.map((e) => e.x))
    const x1 = Math.max(...line.map((e) => e.x + e.w))
    const marks = alertMarks(S, {
      m: {
        id: 'LINE_BLOCKED:MAIN',
        level: 'CRITICAL',
        state: 'OPEN',
        kind: 'LINE_BLOCKED',
        target: 'M1', // 첫 막힌 구역이지만 표시 위치는 이것이 아니다
        title: '메인 라인 막힘',
      },
      b: { id: 'b', level: 'WARNING', state: 'OPEN', target: 'BF', title: 'BF 주의' },
    })
    const main = marks.find((m) => m.key === 'MAIN_LINE')
    expect(main).toMatchObject({ level: 'CRITICAL', rows: ['메인 라인 막힘'] })
    expect(main.x).toBeCloseTo((x0 + x1) / 2, 5)
    expect(main.y).toBeCloseTo(Math.max(...line.map((e) => e.y + e.d)) - 1.2, 5)
    expect(marks.find((m) => m.key === 'M1')).toBeUndefined()
    expect(marks.find((m) => m.key === 'BF')).toBeTruthy() // 다른 경보는 그대로
    // 해제되면 표시하지 않는다
    expect(
      alertMarks(S, {
        m: { id: 'LINE_BLOCKED:MAIN', level: 'CRITICAL', state: 'CLEARED', target: 'M1' },
      }),
    ).toEqual([])
  })

  it('focusId: 같은 단계끼리면 먼저 온 경보', () => {
    const marks = alertMarks(S, {
      7: { id: '7', level: 'WARNING', state: 'OPEN', target: 'S1', title: 'a' },
      8: { id: '8', level: 'WARNING', state: 'OPEN', target: 'S1', title: 'b' },
    })
    expect(marks[0].focusId).toBe('7')
  })

  it('제목이 비면 종류 이름(한국어) + 대상, 영어 코드를 그대로 쓰지 않는다', () => {
    const marks = alertMarks(S, {
      1: { id: '1', level: 'WARNING', state: 'OPEN', target: 'M1', kind: 'COMM_LOST', title: '' },
      2: { id: '2', level: 'WARNING', state: 'OPEN', target: 'M1', kind: 'NEW_KIND' },
    })
    expect(marks[0].rows).toEqual(['통신 끊김 · M1', 'NEW_KIND · M1'])
  })
})

describe('단방향 순환로 지도 (T3-109)', () => {
  const LL = buildLayout(loadLoopSheets())
  const SL = createSceneLayout(LL)
  const nodeAt = (p) => LL.NODES.find((n) => Math.hypot(n.x - p.x, n.y - p.y) < 1e-6)

  it('선택 AGV 경로가 화살표 방향대로 돌아간다 (역주행 없음)', () => {
    // V_S2(남쪽 차선, 동쪽으로만) → S1 도킹(서쪽). 거꾸로 가면 짧지만, 동쪽 끝으로 돌아 북쪽 차선으로 와야 한다
    const from = LL.nodeById.V_S2
    const agv = { agvId: 'AGV-B01', x: from.x, y: from.y, lastNodeId: 'V_S2' }
    const r = agvRoute(SL, agv, { toStation: 'ST-S1-N' })
    expect(r.destNodeId).toBe('D_S1')
    const ids = r.points.slice(1).map((p) => nodeAt(p)?.id)
    expect(ids[0]).toBe('V_S2')
    expect(ids).toContain('VN_UP')
    expect(ids).toContain('VN_S1')
    const fwd = new Set(
      LL.EDGES.flatMap(([a, b, one]) => (one ? [a + '>' + b] : [a + '>' + b, b + '>' + a])),
    )
    for (let i = 1; i < ids.length; i++) expect(fwd.has(ids[i - 1] + '>' + ids[i])).toBe(true)
  })

  it('통로망별 간선 선분에 단방향 여부가 남는다', () => {
    expect(SL.EDGE_SEGS.BODY.some((g) => g.oneWay)).toBe(true)
    expect(SL.EDGE_SEGS.PART.some((g) => g.oneWay)).toBe(true)
    expect(S.EDGE_SEGS.BODY.some((g) => g.oneWay)).toBe(false) // 옛 지도는 전부 양방향
  })
})
