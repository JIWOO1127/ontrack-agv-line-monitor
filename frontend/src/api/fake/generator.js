// 가짜 데이터 발생기 (VITE_API_MODE=fake). 서버 없이 시연·개발할 때 실시간 메시지를 만든다.
// - 기준정보 노드·간선 그래프 위를 AGV(agvs 시트 대수)가 최단 경로로 다닌다. 도킹·대기·충전 지점을 오간다.
// - AGV마다 0.5초에 한 번(초당 2번) 'agv' 메시지.
// - 차량은 라우팅 시트 순서대로 12단계(사양별 셀, 셀 없는 CHASSIS는 11단계)를 지난다. 몇 대 중 1대는 재작업 1회.
//   BF → 셀 → Q1 운반은 차체 AGV task 로 한다.
// - 설비 상태가 가끔 바뀌고(정지·고장·복구), 30~60초마다 정지 권고 2종(LINE_STOP_RISK, INSPECTION_IDLE)이 뜨고 진다.
// 순수 로직: 시각(now)과 난수(random)를 밖에서 받는다. 타이머는 realtime.js 가 돌린다.
import { buildGraph, pathLength, shortestPath } from './graph'

export const DEFAULT_CONFIG = {
  agvEmitMs: 500, // AGV마다 메시지 간격 (초당 2번)
  spawnMs: 55000, // 새 차 투입 간격 (차체 AGV 4대가 따라갈 수 있게)
  inMs: 4000,
  lineStepMs: 9000, // 메인 라인·검사 공정 한 단계 (시연용으로 줄임)
  cellMs: 20000,
  outMs: 3000,
  startDelayMs: 1000, // 진입 뒤 작업 시작까지
  dockMs: 3000, // 적재·하역 시간
  kitEveryMs: 40000,
  equipEveryMs: [15000, 30000],
  equipHoldMs: [6000, 15000],
  alertEveryMs: [30000, 60000],
  firstAlertMs: [10000, 20000],
  commLossEveryMs: 180000, // 0이면 통신 끊김 흉내를 끈다
  commLossMs: 7000,
  stallEveryMs: 150000, // 0이면 AGV 진행 없음 흉내를 끈다 (T3-76)
  stallAfterMs: 20000, // 멈춘 뒤 이만큼 지나면 AGV_STALLED 경보 (서버 판정 시간 흉내)
  stallHoldMs: 110000, // 멈춰 있는 시간
  stallFirstMs: null, // 첫 진행 없음까지 (null = stallEveryMs / 3). 장면 바로가기 ?scene=stall 은 0
  // BF 정지 위험 요약(T3-81) 확인용 고정 장면: warning | critical | acked | cleared | unknown | unknown-held | cannot-clear.
  // 켜면 무작위 LINE_STOP_RISK 대신 그 상태의 경보 하나를 계속 둔다 (장면 바로가기 ?scene=bf-…)
  bfRiskScene: null,
  // 멈출 때마다 돌아가며 쓰는 이유 (T3-76 AGV 이상 심각도). 백엔드가 이미 주는 값만 흉내 낸다:
  //   NONE 이유 없음 → AGV_STALLED 경보(위험·이유 모름), ACTION_ERROR AGV errors actionError(위험),
  //   CANCELLED_LOADED task BLOCKED·ORDER_CANCELLED_LOADED(위험), AGV_LOST task BLOCKED·AGV_LOST(주의),
  //   ORDER_CANCELLED task BLOCKED·ORDER_CANCELLED(알림). 경보 없이 AGV·task 값만 바뀐다
  stallReasons: ['NONE', 'ACTION_ERROR', 'AGV_LOST', 'CANCELLED_LOADED', 'ORDER_CANCELLED'],
  batteryScale: 5, // 운영 기준 시트의 소모·충전 속도 × 이 값 (시연에서 충전 장면이 보이게)
  reworkEvery: 4, // N대 중 1대 재작업
  taskRefreshMs: 2000,
  warmupMs: 300000, // 시작 전에 미리 돌려 두는 시간(화면이 비어 있지 않게)
  maxDoneVehicles: 20,
  keepClosedMs: 60000,
  keepPastAlerts: 50, // 관제 목록에서 지운 해제 경보를 이력용으로 남기는 수 (서버 "최근 해제 50건"과 같게)
}

const ACTIVE_TASK = new Set(['ASSIGNED', 'TO_PICKUP', 'LOADING', 'TO_DROPOFF', 'UNLOADING'])
const NG_CODE = { CELL: 'NG01', Q1: 'NG05', Q2: 'NG06', Q3: 'NG07' }

const rowsOf = (sheets, name) => (Array.isArray(sheets?.[name]?.rows) ? sheets[name].rows : [])
const yes = (v) =>
  String(v ?? '')
    .trim()
    .startsWith('예')
const pad = (n, w) => String(n).padStart(w, '0')

// 시드 난수 (테스트에서 같은 결과를 내려고)
export function seededRandom(seed = 1) {
  let a = seed >>> 0
  return () => {
    a = (a + 0x6d2b79f5) >>> 0
    let t = a
    t = Math.imul(t ^ (t >>> 15), t | 1)
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61)
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296
  }
}

export function createGenerator(sheets, opts = {}) {
  const cfg = { ...DEFAULT_CONFIG, ...opts.config }
  const random = opts.random ?? Math.random
  const endAt = opts.now ?? Date.now()
  let now = cfg.warmupMs > 0 ? endAt - cfg.warmupMs : endAt
  let lastTick = now
  let out = []
  let alertsOn = cfg.warmupMs <= 0

  const between = ([lo, hi]) => lo + random() * (hi - lo)
  const pickOne = (list) => list[Math.floor(random() * list.length)]

  /* ───────── 기준정보 읽기 ───────── */
  const settings = new Map(rowsOf(sheets, 'settings').map((r) => [String(r.item), r.value]))
  const setting = (item, fallback) => {
    const v = Number(settings.get(item))
    return Number.isFinite(v) ? v : fallback
  }
  const bfCapacity = setting('BF 버퍼 칸 수', 2)
  const drainPerM = setting('이동 소모율', 0.012) * cfg.batteryScale
  const idlePerS = setting('대기 소모율', 0.0003) * cfg.batteryScale
  const chargePerS = setting('충전 속도', 0.1) * cfg.batteryScale

  const graph = buildGraph(rowsOf(sheets, 'nodes'), rowsOf(sheets, 'edges'))
  const nodeOfStation = new Map()
  for (const n of graph.nodes.values()) if (n.stationId) nodeOfStation.set(n.stationId, n.id)
  const stations = new Map()
  for (const r of rowsOf(sheets, 'stations')) {
    const nodeId = r.node_id ?? nodeOfStation.get(r.station_id)
    if (!r.station_id || !graph.nodes.has(nodeId)) continue
    stations.set(r.station_id, {
      id: r.station_id,
      nodeId,
      zoneId: r.zone_id ?? null,
      kind: r.agv_kind === '부품' ? 'PART' : 'BODY',
      type: String(r.station_type ?? ''),
    })
  }
  const isWork = (s) => !s.type.includes('충전') && !s.type.includes('대기')
  // 구역의 차체 적재·하역 스테이션 (BF → ST-BF-OUT, S2 → ST-S2-N, Q1 → ST-Q1-IN)
  const bodyStationOf = (zoneId) =>
    [...stations.values()].find((s) => s.zoneId === zoneId && s.kind === 'BODY' && isWork(s))?.id ??
    null
  const kitDocks = [...stations.values()].filter(
    (s) => s.kind === 'PART' && s.type.includes('하역'),
  )
  const kitSource = [...stations.values()].find(
    (s) => s.kind === 'PART' && s.type.includes('키트 적재'),
  )
  const chargersOf = (zoneId) =>
    [...stations.values()].filter((s) => s.zoneId === zoneId && s.type.includes('충전'))

  const zoneRows = rowsOf(sheets, 'zones')
  const zoneIds = new Set(zoneRows.map((z) => z.zone_id))
  const zoneName = new Map(zoneRows.map((z) => [z.zone_id, z.zone_name]))

  const specs = new Map(
    rowsOf(sheets, 'specs').map((r) => [
      r.spec_code,
      {
        code: r.spec_code,
        ratio: Number(r.ratio) || 0,
        cell: zoneIds.has(r.default_cell) ? r.default_cell : null,
        overflow: zoneIds.has(r.overflow_cell) ? r.overflow_cell : null,
      },
    ]),
  )
  const routing = [...rowsOf(sheets, 'routing')].sort((a, b) => Number(a.seq) - Number(b.seq))

  // 사양별 작업지시서 단계 틀 (CHASSIS는 셀 단계가 없다)
  function stepsFor(specCode) {
    const spec = specs.get(specCode)
    const steps = []
    for (const r of routing) {
      const isCell = !zoneIds.has(r.zone_id)
      if (isCell && !spec?.cell) continue
      const stepId = isCell ? spec.cell : r.zone_id
      steps.push({
        seq: steps.length + 1,
        stepId,
        label: r.task_name ?? zoneName.get(stepId) ?? stepId,
        hasResult: yes(r.has_result),
        attempts: [],
        _kind: isCell ? 'CELL' : r.zone_id === 'BF' ? 'BF' : 'LINE',
        _hasStart: yes(r.has_start_time),
      })
    }
    return steps
  }

  // 투입 계획: 기준정보 투입 계획 시트 순서대로 한 바퀴, 그다음은 계획 없이 사양 비율대로
  const planQueue = []
  for (const r of rowsOf(sheets, 'production_plan')) {
    if (!specs.has(r.spec)) continue
    for (let i = 0; i < (Number(r.qty) || 0); i++)
      planQueue.push({ planId: r.plan_id ?? null, spec: r.spec })
  }
  function nextSpec() {
    const list = [...specs.values()]
    let x = random() * list.reduce((s, sp) => s + sp.ratio, 0)
    for (const sp of list) {
      x -= sp.ratio
      if (x <= 0) return sp.code
    }
    return list[0]?.code ?? 'CARGO'
  }

  /* ───────── 상태 ───────── */
  const agvs = new Map()
  const equipments = new Map()
  const zones = new Map()
  const vehicles = new Map()
  const tasks = new Map()
  const alerts = new Map()
  const pastAlerts = [] // 관제 목록에서 지운 해제 경보, 최근 것이 앞
  const counters = { vehicle: 0, task: 0, alert: 0, kit: 0 }
  const kitKey = (zoneId, kitCode) => `${zoneId}|${kitCode ?? ''}`
  const kitStocks = new Map(
    rowsOf(sheets, 'inventory_policy')
      .filter((r) => r.zone_id)
      .map((r) => [
        kitKey(r.zone_id, r.kit_code),
        {
          zoneId: String(r.zone_id),
          kitCode: r.kit_code ?? null,
          qty: Number(r.init_stock) || 0,
          maxQty: Number(r.max_stock) || 0,
          reorderPoint: Number(r.reorder_point) || 0,
          supplyQty: Number(r.supply_qty) || 1,
          inboundQty: 0,
          updatedAt: now,
        },
      ]),
  )
  const planStats = new Map() // planId → {registered, done}

  const kitCodeOf = (cell) =>
    rowsOf(sheets, 'kits').find((k) => String(k.cells ?? '').includes(cell))?.kit_code ?? 'KIT'

  rowsOf(sheets, 'agvs').forEach((r, i, all) => {
    const kind = r.agv_kind === '부품' ? 'PART' : 'BODY'
    const home = stations.get(r.home_station)
    const startNode =
      home?.nodeId ??
      [...graph.nodes.values()].find((n) => n.network === (kind === 'BODY' ? '차체' : '부품'))?.id
    if (!startNode) return
    const n = graph.nodes.get(startNode)
    agvs.set(r.agv_id, {
      agvId: r.agv_id,
      kind,
      homeNode: startNode,
      chargeZone: r.charge_zone ?? null,
      speedEmpty: Number(r.speed_empty_mps) || 1.2,
      speedLoaded: Number(r.speed_loaded_mps) || 1,
      lowPct: Number(r.battery_low_pct) || 20,
      fullPct: Number(r.battery_full_pct) || 80,
      x: n.x,
      y: n.y,
      theta: 0,
      battery: 30 + random() * 65,
      lastNodeId: startNode,
      route: [],
      mission: null, // {stage, taskId, station, until}
      loads: [],
      errors: [],
      comm: 'OK',
      commUntil: 0,
      driving: false,
      updatedAt: now,
      nextEmit: now + Math.round((i * cfg.agvEmitMs) / Math.max(1, all.length)),
    })
  })

  for (const r of rowsOf(sheets, 'equipment')) {
    equipments.set(r.equip_id, {
      equipId: r.equip_id,
      zoneId: r.zone_id ?? null,
      state: 'RUN',
      alarm: null,
      bodyNo: null,
      source: r.data_source === '실물' ? 'REAL' : 'VIRTUAL',
      recentEvents: [],
      updatedAt: now,
      holdUntil: 0,
    })
  }

  const LINE_ZONES = routing.map((r) => r.zone_id).filter((z) => zoneIds.has(z))
  const CELL_ZONES = [
    ...new Set([...specs.values()].flatMap((s) => [s.cell, s.overflow]).filter(Boolean)),
  ]
  for (const z of [...LINE_ZONES, ...CELL_ZONES]) {
    zones.set(z, {
      zoneId: z,
      state: 'IDLE',
      bufferUsed: null,
      bufferCapacity: null,
      updatedAt: now,
    })
  }

  /* ───────── 내보내기 (정규화 모양으로 복사) ───────── */
  const round3 = (v) => Math.round(v * 1000) / 1000
  const pubAgv = (a) => ({
    agvId: a.agvId,
    kind: a.kind,
    x: round3(a.x),
    y: round3(a.y),
    theta: round3(a.theta),
    batteryPct: Math.round(a.battery * 10) / 10,
    driving: a.driving,
    charging: a.mission?.stage === 'CHARGING',
    mode: 'AUTOMATIC',
    loads: a.loads.map((l) => ({ ...l })),
    taskId: a.mission?.taskId ?? null,
    lastNodeId: a.lastNodeId,
    errors: a.errors.map((e) => ({ ...e })),
    comm: a.comm,
    updatedAt: a.updatedAt,
  })
  const pubEquip = (e) => ({
    equipId: e.equipId,
    zoneId: e.zoneId,
    state: e.state,
    alarm: e.alarm ? { ...e.alarm } : null,
    bodyNo: e.bodyNo,
    source: e.source,
    recentEvents: e.recentEvents.map((x) => ({ ...x })),
    updatedAt: e.updatedAt,
  })
  const pubZone = (z) => ({ ...z })
  const pubKit = (k) => ({
    zoneId: k.zoneId,
    kitCode: k.kitCode,
    qty: k.qty,
    maxQty: k.maxQty,
    reorderPoint: k.reorderPoint,
    inboundQty: k.inboundQty,
    updatedAt: k.updatedAt,
  })
  const pubVehicle = (v) => ({
    bodyNo: v.bodyNo,
    spec: v.spec,
    planId: v.planId,
    planSeq: v.planSeq,
    status: v.status,
    currentZone: v.currentZone,
    rework: v.rework,
    createdAt: v.createdAt,
    finishedAt: v.finishedAt,
    steps: v.steps.map((s) => ({
      seq: s.seq,
      stepId: s.stepId,
      label: s.label,
      hasResult: s.hasResult,
      attempts: s.attempts.map((a) => ({ ...a })),
    })),
  })
  const pubTask = (t) => ({
    taskId: t.taskId,
    type: t.type,
    status: t.status,
    bodyNo: t.bodyNo,
    fromStation: t.fromStation,
    toStation: t.toStation,
    agvId: t.agvId,
    etaS: t.etaS,
    planId: t.planId,
    planSeq: t.planSeq,
    spec: t.spec,
    leg: t.leg,
    blockCause: t.blockCause,
    revision: t.revision,
    assignment: t.assignment ? { ...t.assignment } : null,
    updatedAt: t.updatedAt,
  })
  const pubAlert = (a) => ({
    ...a,
    causes: [...a.causes],
    suggestions: [...a.suggestions],
    ...(a.causeItems ? { causeItems: a.causeItems.map((c) => ({ ...c })) } : {}),
    ...(a.actionCodes ? { actionCodes: [...a.actionCodes] } : {}),
  })

  const emit = (kind, item) => out.push({ kind, item })
  const emitVehicle = (v) => emit('vehicle', pubVehicle(v))
  const emitEquip = (e) => {
    e.updatedAt = now
    emit('equipment', pubEquip(e))
  }
  const pushEquipEvent = (e, type, detail) => {
    e.recentEvents.unshift({ ts: now, type, detail })
    if (e.recentEvents.length > 20) e.recentEvents.length = 20
  }

  /* ───────── 경보 ───────── */
  function openAlert(fields) {
    counters.alert++
    const a = {
      id: `ALR-${pad(counters.alert, 4)}`,
      kind: fields.kind,
      level: 'WARNING',
      state: 'OPEN',
      title: '',
      target: null,
      openedAt: now,
      updatedAt: now,
      marginSec: null,
      causes: [],
      suggestions: [],
      advice: null,
      nextArrivalSec: null,
      nextBodyNo: null,
      fromCell: null,
      qcvState: null,
      ackedBy: null,
      ackedAt: null,
      clearedAt: null,
      ...fields,
    }
    alerts.set(a.id, a)
    emit('alert', pubAlert(a))
    return a
  }
  function updateAlert(a, fields, { reopen = false } = {}) {
    Object.assign(a, fields, { updatedAt: now })
    if (reopen && a.state === 'ACKED') {
      a.state = 'OPEN'
      a.ackedBy = null
      a.ackedAt = null
    }
    emit('alert', pubAlert(a))
  }
  const clearAlert = (a) => updateAlert(a, { state: 'CLEARED', clearedAt: now })

  /* ───────── 구역 점유 ───────── */
  const capacityOf = (z) => (z === 'BF' ? bfCapacity : /^Q\d|^OUT$/.test(z) ? Infinity : 1)
  function occupancy(z) {
    let n = 0
    for (const v of vehicles.values()) {
      if (v.status !== 'IN_PROGRESS') continue
      if (v.currentZone === z) n++
      else if (v.target === z && (v.phase === 'WAIT_AGV' || v.phase === 'ON_AGV')) n++ // 운반 중인 차가 맡아 둔 자리
    }
    return n
  }
  const hasSpace = (z) => occupancy(z) < capacityOf(z)
  const zoneHalted = (z) =>
    [...equipments.values()].some(
      (e) => e.zoneId === z && (e.state === 'DOWN' || e.state === 'STOP'),
    )

  /* ───────── 차량 ───────── */
  function spawnVehicle() {
    counters.vehicle++
    const fromPlan = planQueue.length ? planQueue[(counters.vehicle - 1) % planQueue.length] : null
    const inFirstRound = fromPlan && counters.vehicle <= planQueue.length
    const spec = fromPlan ? fromPlan.spec : nextSpec()
    const d = new Date(now)
    const ymd = `${pad(d.getFullYear() % 100, 2)}${pad(d.getMonth() + 1, 2)}${pad(d.getDate(), 2)}`
    const steps = stepsFor(spec)
    const v = {
      bodyNo: `PV5-${ymd}-${pad(counters.vehicle, 4)}`,
      spec,
      planId: inFirstRound ? fromPlan.planId : null,
      planSeq: inFirstRound ? counters.vehicle : null,
      status: 'IN_PROGRESS',
      currentZone: null,
      rework: false,
      createdAt: now,
      finishedAt: null,
      steps,
      idx: -1,
      phase: null,
      until: 0,
      target: null,
      taskId: null,
      ngIndex: counters.vehicle % cfg.reworkEvery === 2 ? steps.findIndex((s) => s.hasResult) : -1,
    }
    if (v.planId) {
      const st = planStats.get(v.planId) ?? { registered: 0, done: 0 }
      st.registered++
      planStats.set(v.planId, st)
    }
    vehicles.set(v.bodyNo, v)
    enterStep(v, 0)
  }

  function durationOf(step) {
    if (step._kind === 'CELL') return cfg.cellMs
    if (step.stepId === 'IN') return cfg.inMs
    if (step.stepId === 'OUT') return cfg.outMs
    return cfg.lineStepMs
  }

  function enterStep(v, i) {
    const step = v.steps[i]
    v.idx = i
    v.currentZone = step.stepId
    v.target = null
    v.taskId = null
    step.attempts.push({
      round: step.attempts.length + 1,
      arrivedAt: now,
      startedAt: null,
      endedAt: null,
      result: null,
      ngCode: null,
    })
    if (step._kind === 'BF') v.phase = 'WAIT_AGV'
    else if (step._hasStart) {
      v.phase = 'ARRIVED'
      v.until = now + cfg.startDelayMs
    } else {
      v.phase = 'WORK'
      v.until = now + durationOf(step)
    }
    emitVehicle(v)
  }

  function startWork(v, ms) {
    const step = v.steps[v.idx]
    step.attempts.at(-1).startedAt = now
    if (step._kind === 'CELL' && step.attempts.length === 1) useKit(step.stepId, v.spec)
    v.phase = 'WORK'
    v.until = now + ms
    emitVehicle(v)
  }

  function endWork(v) {
    const step = v.steps[v.idx]
    const att = step.attempts.at(-1)
    att.endedAt = now
    if (step.hasResult) {
      const ng = v.idx === v.ngIndex && att.round === 1
      att.result = ng ? 'NG' : 'OK'
      att.ngCode = ng ? (NG_CODE[step._kind === 'CELL' ? 'CELL' : step.stepId] ?? 'NG04') : null
      if (ng) {
        // 재작업: 같은 공정에서 START → END 다시 (ARRIVE 없음, 계약 3.5)
        v.rework = true
        step.attempts.push({
          round: att.round + 1,
          arrivedAt: null,
          startedAt: null,
          endedAt: null,
          result: null,
          ngCode: null,
        })
        v.phase = 'REWORK_WAIT'
        v.until = now + 2000
        emitVehicle(v)
        return
      }
    }
    if (step.stepId === 'OUT' || v.idx === v.steps.length - 1) {
      finishVehicle(v)
      return
    }
    v.phase = step._kind === 'CELL' ? 'WAIT_AGV' : 'DONE_STEP'
    emitVehicle(v)
    if (v.phase === 'DONE_STEP') tryMoveOn(v)
  }

  // 다음 구역에 자리가 있으면 들어간다 (없으면 이 구역에서 막힘)
  function tryMoveOn(v) {
    const next = v.steps[v.idx + 1]
    if (next && hasSpace(next.stepId)) enterStep(v, v.idx + 1)
  }

  function finishVehicle(v) {
    v.status = 'DONE'
    v.finishedAt = now
    v.currentZone = null
    v.phase = 'DONE'
    if (v.planId) planStats.get(v.planId).done++
    emitVehicle(v)
    const done = [...vehicles.values()].filter((x) => x.status === 'DONE')
    for (const old of done.slice(0, Math.max(0, done.length - cfg.maxDoneVehicles)))
      vehicles.delete(old.bodyNo)
  }

  // BF·셀에서 AGV를 부를 준비: 목적 구역을 정하고 task를 만든다
  function requestTransfer(v) {
    if (v.taskId) return
    const next = v.steps[v.idx + 1]
    if (!next) return
    let target = next.stepId
    if (next._kind === 'CELL') {
      const spec = specs.get(v.spec)
      target = [spec.cell, spec.overflow].filter(Boolean).find((z) => hasSpace(z) && !zoneHalted(z))
      if (!target) return // 셀이 다 차 있으면 BF에서 기다린다
      next.stepId = target
    }
    const from = bodyStationOf(v.currentZone)
    const to = bodyStationOf(target)
    if (!from || !to) return
    v.target = target
    const t = newTask('BODY_TRANSFER', from, to, v.bodyNo)
    Object.assign(t, {
      planId: v.planId ?? null,
      planSeq: v.planSeq ?? null,
      spec: v.spec,
      leg: next._kind === 'CELL' ? 1 : 2, // BF → 셀 / 셀 → 검사
    })
    v.taskId = t.taskId
  }

  function onBodyLoaded(bodyNo) {
    const v = vehicles.get(bodyNo)
    if (!v) return
    const step = v.steps[v.idx]
    if (step._kind === 'BF') step.attempts.at(-1).endedAt = now // BF는 ARRIVE → END 만 (계약 3.5)
    v.currentZone = null
    v.phase = 'ON_AGV'
    emitVehicle(v)
  }

  function onBodyUnloaded(bodyNo) {
    const v = vehicles.get(bodyNo)
    if (v && v.phase === 'ON_AGV') enterStep(v, v.idx + 1)
  }

  function stepVehicle(v, dt) {
    const step = v.steps[v.idx]
    switch (v.phase) {
      case 'ARRIVED':
        if (now >= v.until) startWork(v, durationOf(step))
        break
      case 'WORK':
        if (zoneHalted(step.stepId))
          v.until += dt // 설비가 서 있으면 작업도 멈춤
        else if (now >= v.until) endWork(v)
        break
      case 'REWORK_WAIT':
        if (now >= v.until) startWork(v, Math.round(durationOf(step) * 0.6))
        break
      case 'DONE_STEP':
        tryMoveOn(v)
        break
      case 'WAIT_AGV':
        requestTransfer(v)
        break
      default:
        break
    }
  }

  /* ───────── task ───────── */
  function newTask(type, fromStation, toStation, bodyNo = null) {
    counters.task++
    const t = {
      taskId: `T-${pad(counters.task, 6)}`,
      type,
      status: 'PLANNED',
      bodyNo,
      fromStation,
      toStation,
      agvId: null,
      etaS: null,
      planId: null,
      planSeq: null,
      spec: null,
      leg: null,
      blockCause: null,
      revision: 1,
      assignment: null,
      updatedAt: now,
      kitId: null,
      closedAt: null,
    }
    tasks.set(t.taskId, t)
    emit('task', pubTask(t))
    return t
  }
  function setTaskStatus(t, status) {
    t.status = status
    t.revision += 1
    t.updatedAt = now
    if (status === 'COMPLETED' || status === 'CANCELLED' || status === 'FAILED') {
      t.closedAt = now
      t.etaS = null
    }
    emit('task', pubTask(t))
  }

  /* ───────── AGV ───────── */
  // 지금 있는 곳(간선 위면 가고 있는 다음 노드)에서 목적 노드까지 길을 놓는다
  function routeTo(a, nodeId) {
    const anchor = a.route.length ? a.route[0] : a.lastNodeId
    const path = shortestPath(graph, anchor, nodeId)
    if (!path) return false
    a.route = a.route.length ? path : path.slice(1)
    return true
  }
  const anchorOf = (a) => (a.route.length ? a.route[0] : a.lastNodeId)
  const remainingM = (a) => {
    if (!a.route.length) return 0
    const first = graph.nodes.get(a.route[0])
    return Math.hypot(first.x - a.x, first.y - a.y) + pathLength(graph, a.route)
  }
  const isIdle = (a) =>
    a.comm === 'OK' && (a.mission === null || a.mission.stage === 'TO_HOME') && a.battery > a.lowPct

  function dispatch() {
    for (const t of tasks.values()) {
      if (t.status !== 'PLANNED') continue
      const kind = t.type === 'KIT_SUPPLY' ? 'PART' : 'BODY'
      const pickNode = stations.get(t.fromStation)?.nodeId
      if (!pickNode) continue
      let best = null
      let bestLen = Infinity
      for (const a of agvs.values()) {
        if (a.kind !== kind || !isIdle(a)) continue
        const p = shortestPath(graph, anchorOf(a), pickNode)
        if (!p) continue
        const len = pathLength(graph, p)
        if (len < bestLen) {
          best = a
          bestLen = len
        }
      }
      if (!best) continue
      t.agvId = best.agvId
      t.assignment = {
        agvId: best.agvId,
        prevAgvId: null,
        reason: 'NEAREST',
        detail: `가장 가까운 쉬는 AGV (${bestLen.toFixed(1)} m)`,
        assignedAt: now,
      }
      setTaskStatus(t, 'ASSIGNED')
      best.mission = { stage: 'TO_PICKUP', taskId: t.taskId, until: 0 }
      routeTo(best, pickNode)
      setTaskStatus(t, 'TO_PICKUP')
    }
  }

  function startCharge(a) {
    const busy = new Set(
      [...agvs.values()].filter((x) => x.mission?.charger).map((x) => x.mission.charger),
    )
    const charger = chargersOf(a.chargeZone).find((s) => !busy.has(s.id))
    if (!charger) return false
    const t = newTask('CHARGE', null, charger.id)
    t.agvId = a.agvId
    a.mission = { stage: 'TO_CHARGE', taskId: t.taskId, charger: charger.id, until: 0 }
    routeTo(a, charger.nodeId)
    setTaskStatus(t, 'TO_DROPOFF')
    return true
  }

  function onArrive(a) {
    const m = a.mission
    if (!m) return
    const t = m.taskId ? tasks.get(m.taskId) : null
    switch (m.stage) {
      case 'TO_PICKUP':
        m.stage = 'LOADING'
        m.until = now + cfg.dockMs
        a.errors = [{ code: 'LOADING', text: '적재 작업' }]
        if (t) setTaskStatus(t, 'LOADING')
        break
      case 'TO_DROPOFF':
        m.stage = 'UNLOADING'
        m.until = now + cfg.dockMs
        a.errors = [{ code: 'UNLOADING', text: '하역 작업' }]
        if (t) setTaskStatus(t, 'UNLOADING')
        break
      case 'TO_CHARGE':
        m.stage = 'CHARGING'
        m.taskId = null
        a.errors = [{ code: 'CHARGING', text: '충전 중' }]
        if (t) setTaskStatus(t, 'COMPLETED')
        break
      case 'TO_HOME':
        a.mission = null
        break
      default:
        break
    }
  }

  function stepMission(a, dt) {
    const m = a.mission
    if (!m) return
    const t = m.taskId ? tasks.get(m.taskId) : null
    if (m.stage === 'LOADING' && now >= m.until) {
      if (t.type === 'BODY_TRANSFER') {
        a.loads = [{ loadId: t.bodyNo, loadType: 'BODY' }]
        onBodyLoaded(t.bodyNo)
      } else {
        a.loads = [{ loadId: t.kitId, loadType: 'KIT' }]
      }
      a.errors = []
      m.stage = 'TO_DROPOFF'
      routeTo(a, stations.get(t.toStation).nodeId)
      setTaskStatus(t, 'TO_DROPOFF')
    } else if (m.stage === 'UNLOADING' && now >= m.until) {
      a.loads = []
      a.errors = []
      a.mission = null
      setTaskStatus(t, 'COMPLETED')
      if (t.type === 'BODY_TRANSFER') onBodyUnloaded(t.bodyNo)
      if (t.type === 'KIT_SUPPLY') deliverKit(t)
    } else if (m.stage === 'CHARGING') {
      a.battery = Math.min(100, a.battery + (chargePerS * dt) / 1000)
      if (a.battery >= a.fullPct) {
        a.errors = []
        a.mission = { stage: 'TO_HOME', taskId: null, until: 0 }
        routeTo(a, a.homeNode)
      }
    }
  }

  function moveAgv(a, dt) {
    const speed = a.loads.length ? a.speedLoaded : a.speedEmpty
    let left = (speed * dt) / 1000
    let moved = 0
    while (left > 1e-9 && a.route.length) {
      const target = graph.nodes.get(a.route[0])
      const dx = target.x - a.x
      const dy = target.y - a.y
      const d = Math.hypot(dx, dy)
      if (d > 1e-9) a.theta = Math.atan2(dy, dx)
      if (d <= left) {
        a.x = target.x
        a.y = target.y
        a.lastNodeId = target.id
        a.route.shift()
        left -= d
        moved += d
      } else {
        a.x += (dx / d) * left
        a.y += (dy / d) * left
        moved += left
        left = 0
      }
    }
    a.driving = moved > 0
    a.battery = Math.max(0, a.battery - drainPerM * moved - (moved ? 0 : (idlePerS * dt) / 1000))
    if (moved > 0 && !a.route.length) onArrive(a)
  }

  function stepAgv(a, dt) {
    if (a.stalled && a.comm === 'OK') {
      // 진행 없음 흉내: 통신은 되는데(상태 메시지는 계속 감) 길 중간에서 움직이지 않는다
      a.driving = false
      a.updatedAt = now
      return
    }
    if (a.comm === 'LOST') {
      a.driving = false
      if (now >= a.commUntil) {
        a.comm = 'OK'
        a.nextEmit = now
        for (const al of alerts.values())
          if (al.kind === 'COMM_LOST' && al.target === a.agvId && al.state !== 'CLEARED')
            clearAlert(al)
      }
      return
    }
    stepMission(a, dt)
    if (!a.mission) {
      if (a.battery <= a.lowPct && startCharge(a)) {
        // 충전하러 감
      } else if (anchorOf(a) !== a.homeNode) {
        a.mission = { stage: 'TO_HOME', taskId: null, until: 0 }
        routeTo(a, a.homeNode)
      }
    }
    moveAgv(a, dt)
    if (a.mission?.stage === 'TO_HOME' && !a.route.length) a.mission = null
    a.updatedAt = now
  }

  function emitAgvs() {
    for (const a of agvs.values()) {
      if (a.comm !== 'OK') continue
      if (now - a.nextEmit > cfg.agvEmitMs) a.nextEmit = now // 오래 멈췄다 깨면(탭 숨김 등) 밀린 것을 몰아 보내지 않는다
      if (now >= a.nextEmit) {
        emit('agv', pubAgv(a))
        a.nextEmit += cfg.agvEmitMs
      }
    }
  }

  /* ───────── 설비 ───────── */
  let nextEquipAt = now + between(cfg.equipEveryMs)
  function stepEquipments() {
    // 차가 있는 구역의 설비에 현재 바디번호
    const bodyAt = new Map()
    for (const v of vehicles.values())
      if (v.currentZone && !bodyAt.has(v.currentZone)) bodyAt.set(v.currentZone, v.bodyNo)
    for (const e of equipments.values()) {
      const b = bodyAt.get(e.zoneId) ?? null
      if (e.holdUntil && now >= e.holdUntil) {
        e.holdUntil = 0
        const wasDown = e.state === 'DOWN'
        e.state = 'RUN'
        e.alarm = null
        pushEquipEvent(e, 'RECOVER', wasDown ? '고장 복구' : '가동 재개')
        e.bodyNo = b
        emitEquip(e)
        for (const al of alerts.values())
          if (al.kind === 'EQUIP_DOWN' && al.target === e.equipId && al.state !== 'CLEARED')
            clearAlert(al)
      } else if (b !== e.bodyNo) {
        e.bodyNo = b
        emitEquip(e)
      }
    }
    if (now < nextEquipAt) return
    nextEquipAt = now + between(cfg.equipEveryMs)
    const candidates = [...equipments.values()].filter(
      (e) =>
        e.state === 'RUN' && !e.holdUntil && e.equipId !== 'Q-CV1' && !e.equipId.startsWith('CH'),
    )
    if (!candidates.length) return
    const e = pickOne(candidates)
    const r = random()
    e.holdUntil = now + between(cfg.equipHoldMs)
    if (r < 0.25) {
      e.state = 'DOWN'
      e.alarm = /^S\d/.test(e.equipId)
        ? { code: 'CELL_FAULT', text: '셀 설비 고장' }
        : { code: 'EQUIP_FAULT', text: '설비 고장' }
      pushEquipEvent(e, 'FAULT', e.alarm.text)
      emitEquip(e)
      if (alertsOn) {
        openAlert({
          kind: 'EQUIP_DOWN',
          level: 'CRITICAL',
          title: `${e.equipId} 고장`,
          target: e.equipId,
          causes: [e.alarm.text],
        })
      }
    } else {
      e.state = r < 0.6 ? 'STOP' : 'IDLE'
      pushEquipEvent(e, 'STATE', e.state === 'STOP' ? '정지' : '대기')
      emitEquip(e)
    }
  }

  /* ───────── 구역 ───────── */
  function stepZones() {
    for (const z of zones.values()) {
      const inZone = [...vehicles.values()].filter(
        (v) => v.status === 'IN_PROGRESS' && v.currentZone === z.zoneId,
      )
      let state = inZone.length ? 'RUN' : 'IDLE'
      if (inZone.some((v) => v.phase === 'DONE_STEP')) state = 'BLOCKED'
      if (zoneHalted(z.zoneId)) state = 'STOP'
      const used = z.zoneId === 'BF' ? inZone.length : null
      const cap = z.zoneId === 'BF' ? bfCapacity : null
      if (state !== z.state || used !== z.bufferUsed || cap !== z.bufferCapacity) {
        Object.assign(z, { state, bufferUsed: used, bufferCapacity: cap, updatedAt: now })
        emit('zone', pubZone(z))
      }
    }
  }

  /* ───────── 키트 공급 ───────── */
  let nextKitAt = now + cfg.kitEveryMs / 2
  function stepKits() {
    if (now < nextKitAt || !kitSource || !kitDocks.length) return
    nextKitAt = now + cfg.kitEveryMs
    const waiting = [...tasks.values()].filter(
      (t) => t.type === 'KIT_SUPPLY' && t.status === 'PLANNED',
    ).length
    if (waiting >= 2) return
    // 재고(오는 중 포함)가 가장 모자란 셀·키트로. 한 번 더 채우면 넘치는 것은 뺀다. 다 차 있으면 이번엔 쉰다
    const fill = (k) => (k.qty + k.inboundQty) / Math.max(1, k.maxQty)
    const k = [...kitStocks.values()]
      .filter((x) => x.qty + x.inboundQty + x.supplyQty <= x.maxQty)
      .filter((x) => kitDocks.some((d) => d.zoneId === x.zoneId))
      .sort((a, b) => fill(a) - fill(b))[0]
    if (kitStocks.size && !k) return
    const dock = k ? kitDocks.find((d) => d.zoneId === k.zoneId) : pickOne(kitDocks)
    const t = newTask('KIT_SUPPLY', kitSource.id, dock.id)
    counters.kit++
    t.kitId = `${k?.kitCode ?? kitCodeOf(dock.zoneId)}-${pad(counters.kit, 4)}`
    t.kitKey = k ? kitKey(k.zoneId, k.kitCode) : null
    if (k) {
      k.inboundQty += k.supplyQty
      k.updatedAt = now
      emit('kitStock', pubKit(k))
    }
  }

  /* ───────── 셀 키트 재고 — 가짜 모드 전용 계산 (재고 기준 시트: 셀·키트별 처음·최대·재주문점·1회 공급량) ─────────
   * 셀 작업을 시작하면 그 차 사양의 키트를 1개 쓰고(재작업 제외), 그 셀·키트 공급이 끝나면 1회 공급량만큼 채운다.
   * 서버는 이 계산을 하지 않고 시뮬레이터 KIT_CONSUMED·KIT_SUPPLIED의 stock을 그대로 쓴다(T3-64) */
  function useKit(zoneId, spec) {
    const code = rowsOf(sheets, 'kits').find((r) => r.spec_code === spec)?.kit_code
    const k = kitStocks.get(kitKey(zoneId, code))
    if (!k) return
    k.qty = Math.max(0, k.qty - 1)
    k.updatedAt = now
    emit('kitStock', pubKit(k))
  }
  function deliverKit(t) {
    const k = kitStocks.get(t.kitKey)
    if (!k) return
    k.qty = Math.min(k.maxQty, k.qty + k.supplyQty)
    k.inboundQty = Math.max(0, k.inboundQty - k.supplyQty)
    k.updatedAt = now
    emit('kitStock', pubKit(k))
  }

  /* ───────── 정지 권고 시나리오 (30~60초마다) ───────── */
  const scen = {
    LINE_STOP_RISK: { alert: null, nextAt: 0, margin: 0, recoverFor: 0, t: 0 },
    INSPECTION_IDLE: { alert: null, nextAt: 0, arrival: 0, t: 0 },
    COMM: { nextAt: 0 },
    STALL: { nextAt: 0, agv: null, since: 0, until: 0, alert: null },
  }
  function scheduleAlerts() {
    scen.LINE_STOP_RISK.nextAt = now + between(cfg.firstAlertMs)
    scen.INSPECTION_IDLE.nextAt = now + between(cfg.firstAlertMs) + 15000
    scen.COMM.nextAt = cfg.commLossEveryMs > 0 ? now + cfg.commLossEveryMs / 2 : Infinity
    scen.STALL.nextAt =
      cfg.stallEveryMs > 0 ? now + (cfg.stallFirstMs ?? cfg.stallEveryMs / 3) : Infinity
  }
  if (alertsOn) scheduleAlerts()

  // 라인 막힘 경보 (LINE_BLOCKED): 서버 BasicAlertRules.onLine과 같은 규칙.
  // 라인 상태를 받는 구역(IN·M1~M5·BF)이 BLOCKED면 CRITICAL로 열고, 다른 상태가 되면 해제한다. 셀 구역은 서버도 경보를 만들지 않는다
  const LINE_STATE_ZONES = ['IN', 'M1', 'M2', 'M3', 'M4', 'M5', 'BF']
  const blockedAlerts = new Map() // 구역 → 열려 있는 LINE_BLOCKED 경보
  function stepLineBlocked() {
    for (const id of LINE_STATE_ZONES) {
      const z = zones.get(id)
      if (!z) continue
      const open = blockedAlerts.get(id)
      if (z.state === 'BLOCKED' && !open) {
        blockedAlerts.set(
          id,
          openAlert({
            kind: 'LINE_BLOCKED',
            level: 'CRITICAL',
            title: `${id} 막힘`,
            target: id,
            causes: [`${id} 막힘`],
          }),
        )
      } else if (z.state !== 'BLOCKED' && open) {
        clearAlert(open)
        blockedAlerts.delete(id)
      }
    }
  }

  let lastAlertSecond = 0
  function stepAlerts() {
    if (!alertsOn) return
    stepLineBlocked()
    const sec = Math.floor(now / 1000)
    const perSecond = sec !== lastAlertSecond
    lastAlertSecond = sec
    if (perSecond) {
      stepLineStopRisk()
      stepInspectionIdle()
    }
    stepCommLoss()
    stepStall()
  }

  // 정지 권고 원인: 진행 없음 차체 AGV가 있으면 맨 앞에 (백엔드는 권고 설명 끝에 붙여 보냄)
  const lsrCauses = (base) => {
    const c = stallCause()
    return c ? [c, ...(base || [])] : [...(base || [])]
  }

  // BF 정지 위험 요약 확인용 고정 장면 (T3-81). 값 모양은 화면이 쓰는 경보와 같다(marginSec·marginState·calc).
  // 여유 = tFullS − tClearS. 무한대는 null + marginState(CANNOT_CLEAR 위험 / NO_RISK 안전).
  const BF_SCENES = {
    warning: {
      level: 'WARNING',
      marginSec: 80,
      marginState: 'NUMBER',
      occupied: 1,
      worstMarginS: 80,
      calc: { tNextS: 60, tFullS: 140, tBfFullS: 60, tClearS: 60, etaAgvS: 45, etaCellS: 0 },
    },
    critical: {
      level: 'CRITICAL',
      marginSec: -20,
      marginState: 'NUMBER',
      occupied: 'full',
      worstMarginS: -40,
      calc: { tNextS: 0, tFullS: 40, tBfFullS: 0, tClearS: 60, etaAgvS: 60, etaCellS: 0 },
    },
    acked: {
      level: 'CRITICAL',
      state: 'ACKED',
      marginSec: -20,
      marginState: 'NUMBER',
      occupied: 'full',
      worstMarginS: -40,
      calc: { tNextS: 0, tFullS: 40, tBfFullS: 0, tClearS: 60, etaAgvS: 60, etaCellS: 0 },
    },
    cleared: {
      level: 'WARNING',
      state: 'CLEARED',
      marginSec: 160,
      marginState: 'NUMBER',
      occupied: 1,
      worstMarginS: 40,
      calc: { tNextS: 60, tFullS: 220, tBfFullS: 60, tClearS: 60, etaAgvS: 45, etaCellS: 0 },
    },
    // 서버가 계산 근거(calc)도 여유도 안 준 경우: 화면은 임의 숫자 없이 '확인 필요'
    // 판단 불가(#128 서버 모양): margin_state UNKNOWN, margin_s null. 처음부터면 WARNING, 위험이던 것은 CRITICAL 유지(직전 판정 유지)
    unknown: { level: 'WARNING', marginSec: null, marginState: 'UNKNOWN', occupied: 1, calc: null },
    'unknown-held': {
      level: 'CRITICAL',
      marginSec: null,
      marginState: 'UNKNOWN',
      occupied: 'full',
      calc: null,
    },
    'cannot-clear': {
      level: 'CRITICAL',
      marginSec: null,
      marginState: 'CANNOT_CLEAR',
      occupied: 'full',
      worstMarginS: null,
      calc: { tNextS: 0, tFullS: 40, tBfFullS: 0, tClearS: null, etaAgvS: null, etaCellS: 0 },
    },
  }
  function stepBfRiskScene() {
    const sc = BF_SCENES[cfg.bfRiskScene]
    if (!sc) return
    const s = scen.LINE_STOP_RISK
    if (!s.alert) {
      const noCalc = sc.calc == null
      const unknown = sc.marginState === 'UNKNOWN'
      const a = openAlert({
        kind: 'LINE_STOP_RISK',
        level: sc.level,
        title: '메인 라인 정지 위험',
        target: 'BF',
        marginSec: sc.marginSec,
        marginState: sc.marginState,
        calc: noCalc
          ? null
          : {
              bfOccupied: sc.occupied === 'full' ? bfCapacity : sc.occupied,
              bfCapacity,
              taktS: 124,
              ...sc.calc,
              // T3-101: 결정 원인·가장 위험했던 순간 (eta_agv > eta_cell 이라 AGV 쪽, alerts.md "결정 원인")
              primaryCause: 'AGV_SHORTAGE',
              worst: {
                marginS: sc.worstMarginS,
                primaryCause: 'AGV_SHORTAGE',
                causes: [],
                at: now, // 장면용 고정값: 열린 순간을 가장 위험했던 순간으로 둔다
              },
            },
        // 원인 줄 code (서버 causes[].code 와 같은 자리). 결정 원인 줄을 찾는 데 쓴다
        causeNoteCodes:
          unknown || sc.marginState === 'CANNOT_CLEAR'
            ? ['BODY_AGV_SHORTAGE']
            : ['BODY_AGV_SHORTAGE', 'CELL_FULL'],
        causes: unknown
          ? ['AGV-B01 통신 끊김']
          : sc.marginState === 'CANNOT_CLEAR'
            ? ['쉬는 차체 AGV 없음']
            : ['차체 AGV 부족 (AGV-B02 충전 중)', 'S2 셀 만차'],
        suggestions: unknown
          ? []
          : sc.marginState === 'CANNOT_CLEAR'
            ? ['충전 중인 차체 AGV 복귀 확인']
            : ['S4 대체 투입'],
      })
      s.alert = a
      if (sc.state === 'ACKED')
        updateAlert(a, { state: 'ACKED', ackedBy: '관제 요원 0001', ackedAt: now })
      if (sc.state === 'CLEARED') clearAlert(a)
      return
    }
    // 해제된 경보는 60초 뒤 목록에서 지워지니, 장면이 계속 보이게 주기적으로 갱신한다
    if (sc.state === 'CLEARED' && now - s.alert.updatedAt > 30000) updateAlert(s.alert, {})
  }

  function stepLineStopRisk() {
    if (cfg.bfRiskScene) return stepBfRiskScene()
    const s = scen.LINE_STOP_RISK
    if (!s.alert) {
      if (now < s.nextAt) return
      const charging = [...agvs.values()].find(
        (a) => a.kind === 'BODY' && a.mission?.stage === 'CHARGING',
      )
      const cell = pickOne(CELL_ZONES.length ? CELL_ZONES : ['S2'])
      s.margin = 100 + Math.round(random() * 20)
      s.recoverFor = 0
      s.t = 0
      s.base = [
        charging ? `차체 AGV 부족 (${charging.agvId} 충전 중)` : '차체 AGV 부족',
        `${cell} 셀 만차`,
      ]
      s.alert = openAlert({
        kind: 'LINE_STOP_RISK',
        level: 'WARNING',
        title: '메인 라인 정지 위험',
        target: 'BF',
        marginSec: s.margin,
        causes: lsrCauses(s.base),
        suggestions: ['S4 대체 투입'],
      })
      return
    }
    s.t++
    // 줄어들다가(주의 → 정지 권고) 다시 늘어 해제 기준(154초)을 10초 넘기면 해제
    s.margin += s.t <= 24 ? -6 : 15
    const a = s.alert
    if (s.margin >= 154) s.recoverFor++
    else s.recoverFor = 0
    if (s.recoverFor >= 10) {
      clearAlert(a)
      s.alert = null
      s.nextAt = now + between(cfg.alertEveryMs)
      return
    }
    const critical = s.margin < 0
    const level = critical
      ? 'CRITICAL'
      : a.level === 'CRITICAL' && s.margin < 124
        ? 'CRITICAL'
        : 'WARNING'
    updateAlert(
      a,
      {
        marginSec: s.margin,
        level,
        title: '메인 라인 정지 위험',
        causes: lsrCauses(s.base),
      },
      { reopen: level === 'CRITICAL' && a.level !== 'CRITICAL' },
    )
  }

  function setQcv(state) {
    const e = equipments.get('Q-CV1')
    if (!e || e.state === state) return
    e.state = state
    pushEquipEvent(e, 'STATE', state === 'STOP' ? '작업자 HMI에서 정지' : '재가동')
    emitEquip(e)
  }

  function stepInspectionIdle() {
    const s = scen.INSPECTION_IDLE
    if (!s.alert) {
      if (now < s.nextAt) return
      const inCell = [...vehicles.values()].find(
        (v) => v.status === 'IN_PROGRESS' && CELL_ZONES.includes(v.currentZone),
      )
      const anyV = inCell ?? [...vehicles.values()].find((v) => v.status === 'IN_PROGRESS')
      s.arrival = 400 + Math.round(random() * 60)
      s.t = 0
      s.alert = openAlert({
        kind: 'INSPECTION_IDLE',
        level: 'WARNING',
        title: '검사 라인 대기 정지 권고',
        target: 'Q-CV1',
        advice: 'STOP',
        nextArrivalSec: s.arrival,
        nextBodyNo: anyV?.bodyNo ?? null,
        fromCell: inCell?.currentZone ?? CELL_ZONES[0] ?? null,
        qcvState: equipments.get('Q-CV1')?.state ?? 'RUN',
        causes: ['셀에서 나올 차가 없음'],
        suggestions: ['작업자 HMI에서 Q-CV1 정지'],
      })
      return
    }
    s.t++
    s.arrival = Math.max(0, s.arrival - 10)
    const a = s.alert
    if (s.t === 12) setQcv('STOP') // 권고를 본 사람이 작업자 HMI로 멈췄다고 친다
    if (s.arrival <= 20) {
      setQcv('RUN')
      updateAlert(a, { nextArrivalSec: s.arrival, qcvState: 'RUN' })
      clearAlert(a)
      s.alert = null
      s.nextAt = now + between(cfg.alertEveryMs)
      return
    }
    const restart = s.arrival < 60
    updateAlert(
      a,
      {
        nextArrivalSec: s.arrival,
        qcvState: equipments.get('Q-CV1')?.state ?? null,
        advice: restart ? 'RESTART' : 'STOP',
        title: restart ? '검사 라인 재가동 권고' : '검사 라인 대기 정지 권고',
        suggestions: restart ? ['작업자 HMI에서 Q-CV1 재가동'] : ['작업자 HMI에서 Q-CV1 정지'],
      },
      { reopen: restart && a.advice !== 'RESTART' },
    )
  }

  function stepCommLoss() {
    const s = scen.COMM
    if (now < s.nextAt) return
    s.nextAt = now + cfg.commLossEveryMs
    const list = [...agvs.values()].filter((a) => a.comm === 'OK')
    if (!list.length) return
    const a = pickOne(list)
    a.comm = 'LOST'
    a.driving = false
    a.commUntil = now + cfg.commLossMs
    a.updatedAt = now
    emit('agv', pubAgv(a)) // 서버가 끊김을 알리는 마지막 메시지 흉내
    // 원인·조치는 서버(docs/api/alerts.md "AGV 통신 끊김 원인·조치")와 같은 4줄 + 현장 확인. 코드는 causeItems로
    const t = a.mission?.taskId ? tasks.get(a.mission.taskId) : null
    const load = a.loads[0]
    const node = a.lastNodeId || '모름'
    const items = [
      { code: 'COMM_LOST', text: `${a.agvId} 신호 없음` },
      { code: 'AGV_LAST_NODE', text: `끊기기 직전 위치: 노드 ${node}` },
      t
        ? { code: 'AGV_TRANSFER', text: `끊기기 직전 작업: 운반 중 ${t.taskId} · 단계 ${t.status}` }
        : { code: 'AGV_NO_TRANSFER', text: '끊기기 직전 작업: 운반 중 아님' },
      {
        code: 'AGV_LOAD',
        text: `끊기기 직전 적재(AGV 보고): ${load ? `${load.loadType === 'KIT' ? '키트' : '차체'} ${load.loadId}` : '없음'}`,
      },
    ]
    openAlert({
      kind: 'COMM_LOST',
      level: 'WARNING',
      title: `${a.agvId} 통신 끊김`,
      target: a.agvId,
      targetKind: 'AGV',
      causes: items.map((c) => c.text),
      causeItems: items,
      suggestions: [`현장 확인 필요: ${a.agvId}을(를) 노드 ${node} 부근에서 확인`],
    })
  }

  /* ───────── AGV 진행 없음 (T3-76) ─────────
   * 작업 중인 AGV(차체 우선) 하나가 길 중간에 멈춘다 → stallAfterMs 뒤 AGV_STALLED 경보 →
   * 차체 AGV면 메인 라인 정지 권고의 원인으로 붙는다 → stallHoldMs 뒤 다시 움직이고 경보 해제 */
  function stallCause() {
    const s = scen.STALL
    if (!s.alert || s.alert.state === 'CLEARED' || s.agv?.kind !== 'BODY') return null
    return `${s.agv.agvId} 진행 없음 · ${s.node ?? '—'}`
  }
  function stepStall() {
    const s = scen.STALL
    if (!s.agv) {
      if (now < s.nextAt) return
      const moving = [...agvs.values()].filter(
        (a) => a.comm === 'OK' && a.mission?.taskId && a.route.length > 0,
      )
      // 차체 AGV가 장면 2의 주인공 → 달리는 차체 AGV가 없으면 5초씩 6번까지 기다렸다가 부품 AGV로
      const body = moving.filter((a) => a.kind === 'BODY')
      const list = body.length || (s.tries ?? 0) >= 6 ? (body.length ? body : moving) : []
      if (!list.length) {
        s.tries = (s.tries ?? 0) + 1
        s.nextAt = now + 5000
        return
      }
      s.tries = 0
      const a = pickOne(list)
      a.stalled = true
      a.driving = false // 멈춘 첫 메시지부터 서 있게
      const reasons = cfg.stallReasons?.length ? cfg.stallReasons : ['NONE']
      const reason = reasons[(s.count ?? 0) % reasons.length]
      s.count = (s.count ?? 0) + 1
      Object.assign(s, {
        agv: a,
        since: now,
        until: now + cfg.stallHoldMs,
        alert: null,
        reason,
        task: null,
      })
      applyStallReason(s)
      return
    }
    const a = s.agv
    if (a.comm !== 'OK' || now >= s.until) {
      a.stalled = false
      if (s.alert && s.alert.state !== 'CLEARED') clearAlert(s.alert)
      releaseStallReason(s)
      Object.assign(s, { agv: null, alert: null, nextAt: now + cfg.stallEveryMs })
      return
    }
    if (s.reason !== 'NONE') return // 이유가 있는 멈춤은 경보 없이 AGV·task 값으로만 보인다
    if (!s.alert && now - s.since >= cfg.stallAfterMs) {
      // 서버(#105 T3-75 alerts.md)와 같은 내용: 멈춘 시각, 위치·작업은 원인 문구에만(화면은 AGV 상태로 채움),
      // 조치 1줄 + 코드(경로 중간 정지 → OBSTACLE_CHECK). 가짜 메시지는 매퍼를 거치지 않으므로 화면 모양 이름(since·actionCodes)으로 낸다
      const t = a.mission?.taskId ? tasks.get(a.mission.taskId) : null
      const hhmmss = new Date(s.since + 9 * 3600_000).toISOString().slice(11, 19) // KST
      s.node = a.lastNodeId
      s.alert = openAlert({
        kind: 'AGV_STALLED',
        level: 'WARNING',
        target: a.agvId,
        targetKind: 'AGV',
        since: s.since,
        causes: [
          `${a.agvId} 진행 없음: 위치 ${a.lastNodeId || '위치 모름'}` +
            (t ? `, 작업 ${t.taskId}(${t.status})` : '') +
            `, ${hhmmss}부터 정지`,
        ],
        suggestions: [`${a.agvId} 주변 장애물 확인`],
        actionCodes: ['OBSTACLE_CHECK'],
      })
      // 차체 AGV가 멈추면 BF를 비울 수 없다 → 정지 권고가 곧 뜨게 한다(장면 2)
      const lsr = scen.LINE_STOP_RISK
      if (a.kind === 'BODY' && !lsr.alert) lsr.nextAt = now
    }
  }

  // 멈춘 이유를 AGV errors 또는 task BLOCKED·block_cause로 싣는다 (서버가 이미 주는 값)
  const BLOCK_CAUSE = {
    AGV_LOST: 'AGV_LOST',
    CANCELLED_LOADED: 'ORDER_CANCELLED_LOADED',
    ORDER_CANCELLED: 'ORDER_CANCELLED',
  }
  function applyStallReason(s) {
    const a = s.agv
    if (s.reason === 'ACTION_ERROR') {
      a.errors = [{ code: 'actionError', text: '하역 대상 loadId/type이 현재 적재물과 다름' }]
      return
    }
    const cause = BLOCK_CAUSE[s.reason]
    const t = cause && a.mission?.taskId ? tasks.get(a.mission.taskId) : null
    if (!t) return
    s.task = { t, status: t.status }
    t.blockCause = cause
    setTaskStatus(t, 'BLOCKED')
  }
  function releaseStallReason(s) {
    if (s.reason === 'ACTION_ERROR') s.agv.errors = []
    if (s.task) {
      s.task.t.blockCause = null
      if (s.task.t.status === 'BLOCKED') setTaskStatus(s.task.t, s.task.status)
    }
    s.task = null
  }

  /* ───────── 정리 ───────── */
  function prune() {
    for (const [id, t] of tasks)
      if (t.closedAt && now - t.closedAt > cfg.keepClosedMs) tasks.delete(id)
    for (const [id, a] of alerts)
      if (a.state === 'CLEARED' && now - a.updatedAt > cfg.keepClosedMs) {
        alerts.delete(id)
        pastAlerts.unshift(a)
      }
    if (pastAlerts.length > cfg.keepPastAlerts) pastAlerts.length = cfg.keepPastAlerts
  }

  let nextTaskRefresh = now + cfg.taskRefreshMs
  function refreshTaskEta() {
    if (now < nextTaskRefresh) return
    nextTaskRefresh = now + cfg.taskRefreshMs
    for (const t of tasks.values()) {
      if (!ACTIVE_TASK.has(t.status) || !t.agvId) continue
      const a = agvs.get(t.agvId)
      const speed = a.loads.length ? a.speedLoaded : a.speedEmpty
      let rest = remainingM(a) / speed
      if (t.status === 'TO_PICKUP')
        rest +=
          (cfg.dockMs * 2) / 1000 +
          pathLength(
            graph,
            shortestPath(
              graph,
              stations.get(t.fromStation).nodeId,
              stations.get(t.toStation).nodeId,
            ) ?? [],
          ) /
            a.speedLoaded
      if (t.status === 'LOADING' || t.status === 'UNLOADING')
        rest += Math.max(0, a.mission.until - now) / 1000
      t.etaS = Math.round(rest)
      t.updatedAt = now
      emit('task', pubTask(t))
    }
  }

  /* ───────── 한 걸음 ───────── */
  let nextSpawnAt = now
  function advance(to) {
    const dt = Math.max(0, Math.min(to - lastTick, 2000))
    now = to
    lastTick = to
    if (now >= nextSpawnAt && hasSpace(LINE_ZONES[0] ?? 'IN')) {
      const beforeBf = [...vehicles.values()].filter(
        (v) =>
          v.status === 'IN_PROGRESS' &&
          v.steps[v.idx]?._kind === 'LINE' &&
          v.idx < v.steps.findIndex((s) => s._kind === 'BF'),
      ).length
      if (beforeBf < 6 && routing.length) spawnVehicle()
      nextSpawnAt = now + cfg.spawnMs
    }
    for (const v of vehicles.values()) if (v.status === 'IN_PROGRESS') stepVehicle(v, dt)
    stepKits()
    dispatch()
    for (const a of agvs.values()) stepAgv(a, dt)
    stepEquipments()
    stepZones()
    stepAlerts()
    refreshTaskEta()
    emitAgvs()
    prune()
  }

  // 미리 돌려 두기 (메시지는 버린다)
  if (cfg.warmupMs > 0) {
    for (let t = now + 500; t <= endAt; t += 500) advance(t)
    advance(endAt)
    out = []
    alertsOn = true
    scheduleAlerts()
  }

  /* ───────── 밖에 보이는 함수 ───────── */
  return {
    graph,
    /** 시각 nowMs까지 진행하고 그동안 생긴 메시지 [{kind, item}]를 돌려준다. */
    tick(nowMs = Date.now()) {
      if (nowMs > now) advance(nowMs)
      const msgs = out
      out = []
      return msgs
    },
    snapshot() {
      return {
        agvs: [...agvs.values()].map(pubAgv),
        equipments: [...equipments.values()].map(pubEquip),
        zones: [...zones.values()].map(pubZone),
        vehicles: [...vehicles.values()].map(pubVehicle),
        tasks: [...tasks.values()].map(pubTask),
        alerts: [...alerts.values()].map(pubAlert),
        kitStocks: [...kitStocks.values()].map(pubKit),
      }
    },
    /** 이력 화면용 경보 전부: 지금 목록 + 지운 해제 경보. 마지막으로 바뀐 것이 앞. */
    alertHistory() {
      return [...alerts.values(), ...pastAlerts]
        .map(pubAlert)
        .sort((a, b) => b.updatedAt - a.updatedAt)
    },
    /** 권고 확인. 없는 id면 null. */
    ack(id, by = null) {
      const a = alerts.get(id)
      if (!a) return null
      if (a.state === 'OPEN') {
        a.state = 'ACKED'
        a.ackedBy = by
        a.ackedAt = now
        a.updatedAt = now
        emit('alert', pubAlert(a))
      }
      return pubAlert(a)
    },
    planStats(planId) {
      const s = planStats.get(planId)
      return s ? { ...s } : { registered: 0, done: 0 }
    },
    now: () => now,
  }
}
