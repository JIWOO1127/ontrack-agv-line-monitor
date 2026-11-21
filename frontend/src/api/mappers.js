// 서버 응답(snake_case) → 화면이 쓰는 정규화 모양(camelCase, 시각은 ms 숫자).
// 스토어·화면은 이 파일이 만든 모양만 안다.
// 기준: 설비·구역·차량·AGV는 docs/api/tracking.md(T3-8, PR #19). REST 목록 항목 = 상세 = WebSocket 본문.
//       경보는 docs/api/alerts.md(M9, feat/T3-19-m9-alerts). 투입 계획은 "추정"(T3-11 확인 중).
//       fixture(docs/design/fixtures)·가짜 모드 모양도 읽도록 camelCase 이름도 본다.

/* ───────── 공통 ───────── */
// ISO 문자열·ms 숫자·null → ms 숫자 | null
export function toMs(v) {
  if (v === null || v === undefined || v === '') return null
  if (typeof v === 'number') return Number.isFinite(v) ? v : null
  const t = Date.parse(v)
  return Number.isNaN(t) ? null : t
}

// snake_case 또는 camelCase 중 있는 값
function pick(o, snake, camel) {
  if (!o) return undefined
  if (o[snake] !== undefined) return o[snake]
  return camel ? o[camel] : undefined
}

// 참·거짓만 받고 그 밖(없음·글자)은 null
const bool = (v) => (typeof v === 'boolean' ? v : null)

function num(v, fallback = null) {
  const n = typeof v === 'string' && v.trim() !== '' ? Number(v) : v
  return typeof n === 'number' && Number.isFinite(n) ? n : fallback
}

const arr = (v) => (Array.isArray(v) ? v : [])

/* ───────── 인증 ───────── */
export function mapSession(body) {
  if (!body) return null
  const employeeNo = pick(body, 'employee_no', 'employeeNo')
  if (!employeeNo) return null
  return {
    employeeNo: String(employeeNo),
    name: body.name ?? '',
    role: body.role === 'ADMIN' ? 'ADMIN' : 'OPERATOR',
  }
}

/* ───────── AGV ─────────
 * 두 모양을 받는다.
 *  1) VDA 5050 state 그대로(fixture agv-state.json): serialNumber, agvPosition{x,y,theta}, batteryState, loads, errors, orderId
 *  2) 서버(tracking.md): agv_id, x, y, theta, last_node_id, driving, battery_charge, order_id,
 *     loads[{load_id, load_type}], errors[{error_type, error_level, error_description}], remaining_nodes, remaining_edges,
 *     comm_lost, last_ts, last_received_at
 *     order_id는 작업을 끝내도 남을 수 있다(VDA 5050) → 작업 중인지는 remaining_nodes·edges로 본다(agvBusy)
 *     받은 적 없는 AGV는 ID 말고 모두 null → comm 'NONE', 위치 null(스토어가 홈 스테이션에 둔다) */
// comm_lost: true 끊김 / false 정상 / null 받은 적 없음
function commOf(s) {
  if (s.comm === 'LOST' || s.comm_lost === true) return 'LOST'
  if (s.comm === 'NONE' || s.comm_lost === null) return 'NONE'
  return 'OK'
}
export function agvKindOf(agvId, kind) {
  if (kind === 'BODY' || kind === '차체') return 'BODY'
  if (kind === 'PART' || kind === '부품') return 'PART'
  return /^AGV-B/i.test(String(agvId || '')) ? 'BODY' : 'PART'
}

function mapAgvError(e) {
  if (typeof e === 'string') return { code: e, text: e }
  return {
    code: e?.code ?? e?.errorType ?? e?.error_type ?? 'ERROR',
    text:
      e?.text ?? e?.errorDescription ?? e?.error_description ?? e?.message ?? e?.errorType ?? '',
  }
}

function mapLoad(l) {
  const loadType = pick(l, 'load_type', 'loadType')
  return {
    loadId: String(pick(l, 'load_id', 'loadId') ?? ''),
    loadType: loadType === 'KIT' ? 'KIT' : 'BODY',
  }
}

export function mapAgv(s) {
  if (!s) return null
  const agvId = pick(s, 'agv_id', 'agvId') ?? s.serialNumber
  const pos = s.agvPosition ?? s.position ?? s
  const battery = s.batteryState
    ? s.batteryState.batteryCharge
    : (s.battery_charge ?? pick(s, 'battery_pct', 'batteryPct'))
  const mode = s.operatingMode ?? s.mode
  return {
    agvId: String(agvId),
    kind: agvKindOf(agvId, pick(s, 'agv_kind', 'kind')),
    // 위치가 없으면 null. 스토어가 앞의 값 또는 홈 스테이션으로 채운다(domain/plantItems.js)
    x: num(pos.x),
    y: num(pos.y),
    theta: num(pos.theta, 0),
    batteryPct: num(battery),
    driving: Boolean(s.driving),
    // 충전 중 여부: VDA 5050 batteryState.charging. 백엔드가 아직 안 보내면 null (domain/chargers.js가 위치로 판단)
    charging: bool(s.batteryState?.charging ?? s.charging),
    mode: mode === 'MANUAL' ? 'MANUAL' : 'AUTOMATIC',
    loads: arr(s.loads).map(mapLoad),
    // VDA 5050은 작업이 없으면 order_id를 빈 글자로 보낸다 → null
    taskId: pick(s, 'task_id', 'taskId') || s.order_id || s.orderId || null,
    lastNodeId: pick(s, 'last_node_id', 'lastNodeId') || null,
    errors: arr(s.errors).map(mapAgvError),
    // 남은 주문 노드·엣지 수. null = 모름(필드 없음·재시작 뒤 아직 못 받음). VDA 5050 원본이면 nodeStates·edgeStates 개수
    remainingNodes: num(
      s.remaining_nodes ?? (Array.isArray(s.nodeStates) ? s.nodeStates.length : undefined),
    ),
    remainingEdges: num(
      s.remaining_edges ?? (Array.isArray(s.edgeStates) ? s.edgeStates.length : undefined),
    ),
    comm: commOf(s),
    updatedAt:
      toMs(
        s.last_received_at ??
          s.last_ts ??
          pick(s, 'updated_at', 'updatedAt') ??
          s.timestamp ??
          s.ts,
      ) ?? Date.now(),
  }
}

/* ───────── 설비 ─────────
 * fixture equip-status.json: equip_id, state(RUN|IDLE|STOP|FAULT), current_body_no, alarm_code, source
 * 상세(추정): zone_id, alarm{code,text} 또는 alarm_text, recent_events[{ts, event_type, detail}] */
const EQUIP_STATES = ['RUN', 'IDLE', 'STOP', 'DOWN', 'STARVED', 'BLOCKED', 'UNKNOWN']
export function mapEquipState(v) {
  if (v === 'FAULT') return 'DOWN'
  return EQUIP_STATES.includes(v) ? v : 'UNKNOWN'
}

// source: 실물 설비(REAL) / 테스트 데이터·시뮬레이터(VIRTUAL). 서버 값이 정해지지 않아 추정.
export function mapEquipSource(v) {
  const s = String(v ?? '').toUpperCase()
  if (s === 'REAL' || s === '실물') return 'REAL'
  if (s === 'VIRTUAL' || s === 'SIMULATOR' || s === 'SIM' || s === 'TEST' || s === '테스트 데이터')
    return 'VIRTUAL'
  return 'VIRTUAL'
}

// 서버 state: RUN|IDLE|STOP|FAULT|COMM_LOST|null(받은 적 없음). 끊김·없음은 state UNKNOWN + comm으로 나눈다
const commOfState = (state) => (state === 'COMM_LOST' ? 'LOST' : state === null ? 'NONE' : 'OK')

// 설비 기록 한 줄. 서버(tracking.md): {from, to, at, alarm_code} / 가짜: {ts, type, detail}
function mapEquipEvent(e) {
  if (e && 'to' in e) {
    return {
      ts: toMs(e.at),
      type: e.to ?? '',
      detail: [e.from ? `${e.from} → ${e.to}` : `처음 ${e.to}`, e.alarm_code]
        .filter(Boolean)
        .join(' · '),
    }
  }
  return {
    ts: toMs(e?.ts),
    type: e?.type ?? e?.event_type ?? '',
    detail: e?.detail ?? [e?.result, e?.ng_code].filter(Boolean).join(' '),
  }
}

const isPlainObject = (v) => v != null && typeof v === 'object' && !Array.isArray(v)

export function mapEquipment(s) {
  if (!s) return null
  const commMonitored = pick(s, 'comm_monitored', 'commMonitored') !== false
  const alarm =
    s.alarm ?? (s.alarm_code ? { code: s.alarm_code, text: s.alarm_text ?? s.alarm_code } : null)
  // 서버는 오래된 것부터 준다 → 카드는 최근 것 위
  const events = arr(pick(s, 'recent_events', 'recentEvents')).map(mapEquipEvent)
  if (events.length > 1 && (events[0].ts ?? 0) < (events.at(-1).ts ?? 0)) events.reverse()
  return {
    equipId: String(pick(s, 'equip_id', 'equipId')),
    zoneId: pick(s, 'zone_id', 'zoneId') ?? null,
    state: mapEquipState(s.state),
    comm: commMonitored ? (s.comm ?? commOfState(s.state)) : 'NOT_MONITORED',
    commMonitored,
    alarm: alarm ? { code: alarm.code, text: alarm.text ?? alarm.code } : null,
    bodyNo: pick(s, 'current_body_no', 'bodyNo') ?? s.body_no ?? null,
    source: mapEquipSource(s.source),
    stateSince: toMs(pick(s, 'state_since', 'stateSince')),
    utilization: num(s.utilization),
    recentEvents: events,
    // T3-47: 마지막 설비 값(equip/{id}/data). 객체만 받고 값이 null이면 그 태그를 못 읽은 것. 받은 적 없으면 null
    values: isPlainObject(s.values) ? s.values : null,
    valuesTs: toMs(pick(s, 'values_ts', 'valuesTs')),
    updatedAt: commMonitored
      ? (toMs(s.last_received_at ?? s.last_ts ?? pick(s, 'updated_at', 'updatedAt') ?? s.ts) ??
        Date.now())
      : null,
  }
}

/* ───────── 셀 키트 재고 (서버 T3-64: GET /api/kit-stocks · /topic/kit-stocks) ─────────
 * zone_id, kit_code(둘이 키), qty, max_qty, reorder_point, inbound_qty, updated_at
 * qty = 시뮬레이터 equip/event KIT_CONSUMED·KIT_SUPPLIED의 stock 그대로 (interface.md). 시뮬레이터는 음수도 보낼 수 있다 */
export function mapKitStock(s) {
  if (!s || typeof s !== 'object') return null
  const zoneId = pick(s, 'zone_id', 'zoneId')
  if (zoneId == null || zoneId === '') return null
  return {
    zoneId: String(zoneId),
    kitCode: pick(s, 'kit_code', 'kitCode') ?? null,
    qty: num(s.qty),
    maxQty: num(pick(s, 'max_qty', 'maxQty')),
    reorderPoint: num(pick(s, 'reorder_point', 'reorderPoint')),
    inboundQty: num(pick(s, 'inbound_qty', 'inboundQty'), 0),
    updatedAt: toMs(pick(s, 'updated_at', 'updatedAt')),
  }
}

/* ───────── 구역 ─────────
 * fixture line-status.json: zone_id, state(RUN|STOP|BLOCKED), occupied, capacity */
const ZONE_STATES = ['RUN', 'STOP', 'BLOCKED', 'IDLE', 'UNKNOWN']
export function mapZone(s) {
  if (!s) return null
  return {
    zoneId: String(pick(s, 'zone_id', 'zoneId')),
    state: ZONE_STATES.includes(s.state) ? s.state : 'UNKNOWN',
    comm: s.comm ?? commOfState(s.state),
    // 서버는 메인 라인에 0/0을 보낼 수 있다(재생기). 칸 수 0이면 버퍼 없음으로 본다
    bufferUsed:
      num(s.capacity) === 0 ? null : num(s.occupied ?? pick(s, 'buffer_used', 'bufferUsed')),
    bufferCapacity:
      num(s.capacity) === 0
        ? null
        : num(s.capacity ?? pick(s, 'buffer_capacity', 'bufferCapacity')),
    stopReason: pick(s, 'stop_reason', 'stopReason') ?? null,
    updatedAt:
      toMs(s.last_received_at ?? s.last_ts ?? pick(s, 'updated_at', 'updatedAt') ?? s.ts) ??
      Date.now(),
  }
}

/* ───────── 차량(작업지시서) ─────────
 * 서버(tracking.md): body_no, spec, plan_id, plan_seq, status, registered_at, completed_at, current_step, current_phase,
 *   reworked, rework_count, out_of_order, steps[{step_id, round, arrived_at, started_at, ended_at, result, ng_code, out_of_order}]
 *   steps는 평평한 목록(기록된 공정만) → 같은 step_id끼리 묶어 회차(attempts)로 만든다.
 *   12단계 틀·단계 이름은 스토어가 기준정보 라우팅으로 채운다(domain/plantItems.js withRouteSteps).
 * 가짜 모드: steps[{seq, step_id, label, has_result, attempts[...]}] (이미 묶인 모양) */
function mapAttempt(a, i) {
  return {
    round: num(a.round, i + 1),
    arrivedAt: toMs(pick(a, 'arrived_at', 'arrivedAt')),
    startedAt: toMs(pick(a, 'started_at', 'startedAt')),
    endedAt: toMs(pick(a, 'ended_at', 'endedAt')),
    result: a.result === 'OK' || a.result === 'NG' ? a.result : null,
    ngCode: pick(a, 'ng_code', 'ngCode') ?? null,
  }
}

// 평평한 공정 기록 → [{seq, stepId, label, hasResult, attempts}] (처음 나온 순서)
function groupFlatSteps(list) {
  const byId = new Map()
  for (const st of list) {
    const stepId = String(pick(st, 'step_id', 'stepId'))
    if (!byId.has(stepId))
      byId.set(stepId, { seq: byId.size + 1, stepId, label: '', hasResult: false, attempts: [] })
    const g = byId.get(stepId)
    const a = mapAttempt(st, g.attempts.length)
    if (a.result) g.hasResult = true
    g.attempts.push(a)
  }
  for (const g of byId.values()) g.attempts.sort((a, b) => a.round - b.round)
  return [...byId.values()]
}

export function mapVehicle(s) {
  if (!s) return null
  const raw = arr(s.steps)
  const grouped = raw.some((st) => Array.isArray(st.attempts))
  const steps = grouped
    ? raw.map((st, i) => ({
        seq: num(st.seq, i + 1),
        stepId: String(pick(st, 'step_id', 'stepId')),
        label: st.label ?? st.task_name ?? '',
        hasResult: Boolean(pick(st, 'has_result', 'hasResult')),
        attempts: arr(st.attempts).map(mapAttempt),
      }))
    : groupFlatSteps(raw)
  const reworkFromSteps = steps.some((st) => st.attempts.length > 1)
  const status = s.status === 'DONE' ? 'DONE' : 'IN_PROGRESS'
  return {
    bodyNo: String(pick(s, 'body_no', 'bodyNo')),
    spec: s.spec ?? null,
    planId: pick(s, 'plan_id', 'planId') ?? null,
    planSeq: num(pick(s, 'plan_seq', 'planSeq')),
    status,
    // 서버는 current_step(가장 최근 공정). 다 끝난 차량은 위치 없음
    currentZone:
      status === 'DONE' ? null : (pick(s, 'current_zone', 'currentZone') ?? s.current_step ?? null),
    currentPhase: s.current_phase ?? null,
    rework: Boolean(s.rework ?? s.reworked) || reworkFromSteps,
    reworkCount: num(s.rework_count),
    outOfOrder: Boolean(pick(s, 'out_of_order', 'outOfOrder')),
    createdAt: toMs(s.registered_at ?? pick(s, 'created_at', 'createdAt')),
    finishedAt: toMs(s.completed_at ?? pick(s, 'finished_at', 'finishedAt')),
    steps,
  }
}

/* ───────── 운송 작업(task) ─────────
 * fms/task 메시지(계약 3.7)와 같은 이름: task_id, type, status, body_no, from_station, to_station, agv_id, eta_s */
// 마지막 배정 (fms/assignment, docs/api/tracking.md "FMS task"). 받은 적 없으면 null
function mapAssignment(a) {
  if (!a || typeof a !== 'object') return null
  return {
    agvId: pick(a, 'agv_id', 'agvId') ?? null,
    prevAgvId: pick(a, 'prev_agv_id', 'prevAgvId') ?? null,
    reason: a.reason ?? null,
    detail: a.detail ?? '',
    assignedAt: toMs(pick(a, 'assigned_at', 'assignedAt')),
  }
}

export function mapTask(s) {
  if (!s) return null
  return {
    taskId: String(pick(s, 'task_id', 'taskId')),
    type: s.type,
    status: s.status,
    bodyNo: pick(s, 'body_no', 'bodyNo') ?? null,
    fromStation: pick(s, 'from_station', 'fromStation') ?? null,
    toStation: pick(s, 'to_station', 'toStation') ?? null,
    agvId: pick(s, 'agv_id', 'agvId') ?? null,
    etaS: num(pick(s, 'eta_s', 'etaS')),
    planId: pick(s, 'plan_id', 'planId') ?? null,
    planSeq: num(pick(s, 'plan_seq', 'planSeq')),
    spec: s.spec ?? null,
    leg: num(s.leg),
    blockCause: pick(s, 'block_cause', 'blockCause') ?? null,
    revision: num(s.revision),
    assignment: mapAssignment(s.assignment),
    updatedAt: toMs(pick(s, 'updated_at', 'updatedAt') ?? s.ts) ?? Date.now(),
  }
}

/* ───────── 경보·권고 ─────────
 * 서버(docs/api/alerts.md, M9): id, type, level(WARNING|CRITICAL), status(OPEN|ACKED|CLEARED), target, target_kind,
 *   margin_s(정지 권고만, null = 무한대로 계산됨), margin_state(NUMBER|CANNOT_CLEAR|NO_RISK, 정지 권고만), calc{bf_occupied, bf_capacity, takt_s, t_next_s, t_full_s, t_clear_s, eta_agv_s, eta_cell_s},
 *   causes[{code, message}], actions[{code, message}], opened_at, updated_at, acked_by(사번), acked_at, cleared_at
 *   목록 = 상세 = 확인 응답 = /topic/alerts 본문. 정지 권고와 기본 경보(LINE_BLOCKED·EQUIP_FAULT·INV_TRIP·COMM_LOST)가 한 목록
 * 가짜 모드: kind, state, title, margin_sec, causes[문자열], suggestions[문자열], advice, next_arrival_sec … (camelCase도 읽음) */
const ALERT_STATES = ['OPEN', 'ACKED', 'CLEARED']
const LEVELS = ['INFO', 'WARNING', 'CRITICAL']
const TARGET_KINDS = ['ZONE', 'EQUIPMENT', 'AGV']
// 여유 상태: NUMBER 값 있음 / CANNOT_CLEAR BF를 비울 수 없음(위험) / NO_RISK 라인에 차가 없어 BF가 차지 않음(안전)
// UNKNOWN(#128): 모름이 판정을 바꿀 수 있어 서버가 판단하지 못함(margin_s 는 null, 단계 level 은 그대로)
const MARGIN_STATES = ['NUMBER', 'CANNOT_CLEAR', 'NO_RISK', 'UNKNOWN']

// 원인·조치 한 줄: 서버 {code, message} 또는 문자열 → 화면 글자
const textOf = (c) => (c && typeof c === 'object' ? String(c.message ?? c.code ?? '') : String(c))
const codeOf = (c) => (c && typeof c === 'object' ? (c.code ?? null) : null)
// 원인·조치 자리표시자 값(fake 데이터·향후 서버). 없으면 null → 화면이 문구에서 ID·숫자를 꺼낸다
const paramsOf = (c) =>
  c && typeof c === 'object' && c.params && typeof c.params === 'object' ? c.params : null

function mapCalc(c) {
  if (!c || typeof c !== 'object') return null
  return {
    bfOccupied: num(c.bf_occupied),
    bfCapacity: num(c.bf_capacity),
    taktS: num(c.takt_s),
    tNextS: num(c.t_next_s),
    // t_full_s = 다음 차체를 못 받는(입고 차단) 시점. BF 가 꽉 차는 시점은 t_bf_full_s (T3-87).
    // 필드가 없는 응답(예전 서버)은 undefined 로 남겨 화면이 줄을 숨기고, null 은 ∞ 로 보인다
    tFullS: num(c.t_full_s),
    tBfFullS: 't_bf_full_s' in c ? num(c.t_bf_full_s) : undefined,
    tClearS: num(c.t_clear_s),
    etaAgvS: num(c.eta_agv_s),
    etaCellS: num(c.eta_cell_s),
    // T3-100 결정 원인(T_clear를 정한 쪽 하나). 옛 경보·T_clear 0 이면 null → 화면은 예전처럼 그린다
    primaryCause: typeof c.primary_cause === 'string' ? c.primary_cause : null,
    worst: mapWorst(c.worst),
  }
}

// 이 경보의 가장 위험했던 순간 {margin_s(null = 비움 불가), primary_cause, causes, at} (alerts.md calc.worst)
function mapWorst(w) {
  if (!w || typeof w !== 'object') return null
  return {
    marginS: num(w.margin_s),
    primaryCause: typeof w.primary_cause === 'string' ? w.primary_cause : null,
    causes: arr(w.causes).map(textOf),
    at: toMs(w.at),
  }
}

export function mapAlert(s) {
  if (!s) return null
  const rawState = s.status ?? s.state
  const state = ALERT_STATES.includes(rawState) ? rawState : 'OPEN'
  const ackedBy = pick(s, 'acked_by', 'ackedBy')
  const calc = mapCalc(s.calc)
  const causes = arr(s.causes)
  const actions = arr(s.actions ?? s.suggestions)
  const targetKind = pick(s, 'target_kind', 'targetKind')
  return {
    id: String(s.id ?? pick(s, 'alert_id', 'alertId')),
    kind: s.type ?? s.kind ?? s.alert_type,
    level: LEVELS.includes(s.level) ? s.level : 'WARNING',
    state,
    title: s.title ?? '',
    target: s.target ?? null,
    targetKind: TARGET_KINDS.includes(targetKind) ? targetKind : null,
    openedAt: toMs(pick(s, 'opened_at', 'openedAt')),
    updatedAt: toMs(pick(s, 'updated_at', 'updatedAt') ?? s.ts) ?? Date.now(),
    clearedAt: toMs(pick(s, 'cleared_at', 'clearedAt')),
    marginSec: num(s.margin_s ?? pick(s, 'margin_sec', 'marginSec')),
    marginState: MARGIN_STATES.includes(pick(s, 'margin_state', 'marginState'))
      ? pick(s, 'margin_state', 'marginState')
      : null,
    calc,
    causes: causes.map(textOf),
    causeCodes: causes.map(codeOf).filter(Boolean),
    // 코드와 글자를 짝으로 (AGV 통신 끊김의 AGV_LOAD·AGV_TASK_UNKNOWN 줄 읽기, T3-76 agvIssues)
    // 이미 화면 모양(causeItems 있음)이면 그대로 둔다
    causeItems: Array.isArray(s.causeItems)
      ? s.causeItems.map((c) => ({ code: c?.code ?? null, text: String(c?.text ?? '') }))
      : causes.map((c) => ({ code: codeOf(c), text: textOf(c) })),
    // 줄마다 같은 순서의 code (없으면 null). 화면이 code별로 문구를 번역한다 (displayText.localizeAlertNotes)
    causeNoteCodes: causes.map(codeOf),
    causeNoteParams: causes.map(paramsOf),
    suggestions: actions.map(textOf),
    // 이미 화면 모양(actionCodes 있음)이면 그대로 둔다
    actionCodes: Array.isArray(s.actionCodes)
      ? s.actionCodes.filter(Boolean)
      : actions.map(codeOf).filter(Boolean),
    actionNoteCodes: actions.map(codeOf),
    actionNoteParams: actions.map(paramsOf),
    advice: s.advice === 'STOP' || s.advice === 'RESTART' ? s.advice : null,
    nextArrivalSec: num(pick(s, 'next_arrival_sec', 'nextArrivalSec') ?? calc?.tNextS),
    nextBodyNo: pick(s, 'next_body_no', 'nextBodyNo') ?? null,
    fromCell: pick(s, 'from_cell', 'fromCell') ?? null,
    qcvState: pick(s, 'qcv_state', 'qcvState') ?? null,
    // AGV 진행 없음(T3-75, #105 alerts.md): 멈춘 시각은 since_at. 서버는 위치·작업 필드가 없고(원인 문구에만)
    // 화면이 AGV 상태(last_node_id·order_id)로 채운다. node·taskId는 있으면 쓰는 보조 값
    node: pick(s, 'node_id', 'nodeId') ?? null,
    taskId: pick(s, 'task_id', 'taskId') ?? null,
    since: toMs(pick(s, 'since_at', 'sinceAt')) ?? toMs(pick(s, 'opened_at', 'openedAt')),
    ackedBy:
      ackedBy && typeof ackedBy === 'object'
        ? (ackedBy.name ?? ackedBy.employee_no ?? null)
        : (ackedBy ?? null),
    ackedAt: toMs(pick(s, 'acked_at', 'ackedAt')),
  }
}

/* ───────── 투입 계획 ─────────
 * docs/api/plans.md: POST /api/plans 새 계획 201·같은 파일 200 → {plan_id, version, status, row_count, total, created_at, released_at, duplicate}.
 * 검증 실패 400 PLAN_INVALID + errors[{row, field, reason}] (헤더 = 1행, 파일 전체 오류는 row null·field "file").
 * 같은 plan_id에 다른 파일은 409 CONFLICT (던짐) */
export function mapPlanCheck(body) {
  const errors = arr(body?.errors).map((e) => ({
    row: e.row ?? null,
    field: e.field ?? '',
    reason: e.reason ?? e.message ?? '',
  }))
  return {
    ok: body?.ok ?? errors.length === 0,
    planId: pick(body, 'plan_id', 'planId') ?? null,
    rowCount: num(pick(body, 'row_count', 'rowCount'), 0),
    errors,
    duplicate: Boolean(body?.duplicate),
  }
}

// docs/api/plans.md 3: plan_id, version, status(VALIDATED|RELEASED), row_count, total, created_at, released_at.
// 진행률 released·done은 이번 통합에서 안 보낸다(PM) → null이면 화면이 진행률 칸을 숨긴다
export function mapPlanItem(s) {
  if (!s) return null
  return {
    planId: String(pick(s, 'plan_id', 'planId')),
    version: num(s.version, 1),
    status: s.status,
    rowCount: num(pick(s, 'row_count', 'rowCount')),
    total: num(s.total, 0),
    released: num(s.released),
    done: num(s.done),
    createdAt: toMs(pick(s, 'created_at', 'createdAt')),
    releasedAt: toMs(pick(s, 'released_at', 'releasedAt')),
  }
}

/* ───────── 관리 (T3-23) ───────── */
// 관제 요원 계정 (docs/api/auth.md GET /api/users)
export function mapUser(s) {
  if (!s) return null
  const employeeNo = pick(s, 'employee_no', 'employeeNo')
  if (!employeeNo) return null
  return {
    employeeNo: String(employeeNo),
    name: s.name ?? '',
    active: s.active !== false,
    createdAt: toMs(pick(s, 'created_at', 'createdAt')),
    lastLoginAt: toMs(pick(s, 'last_login_at', 'lastLoginAt')),
  }
}

// 기준정보 버전 (docs/api/master-data-admin.md GET /api/master-data/versions)
export function mapMasterVersion(s) {
  if (!s) return null
  const version = num(s.version)
  if (version === null) return null
  return {
    version,
    appliedAt: toMs(pick(s, 'applied_at', 'appliedAt')),
    appliedBy: pick(s, 'applied_by', 'appliedBy') ?? '',
    source: s.source ?? '',
    summary: s.summary ?? '',
  }
}

// 기준정보 적용 결과 {version, applied_at, row?}
export function mapMasterApplied(s) {
  return {
    version: num(s?.version),
    appliedAt: toMs(pick(s, 'applied_at', 'appliedAt')),
    row: s?.row && typeof s.row === 'object' ? s.row : null,
  }
}
