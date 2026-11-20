// BF 정지 위험 요약 (T3-81): 서랍을 열지 않아도 보이는 요약 영역이 쓰는 순수 계산.
//   BF 점유 → 남은 여유 → 원인·대응 → 픽업 담당 AGV 를 한 덩어리로 만든다. 화면 글자는 여기서 만들지 않는다
//   (상태 이름·문구는 화면이 state·margin.kind 로 고른다). 스토어·시간(Date.now)을 쓰지 않아 같은 입력이면 같은 결과.
//
// 입력(모두 선택, 없으면 빈 값으로 본다)
//   alerts: plant.alerts(객체) 또는 목록(mapAlert 결과). LINE_STOP_RISK 와 LINE_BLOCKED 만 본다
//   zone:   zones.BF (mapZone 결과: state·comm·bufferUsed·bufferCapacity) — 서버 원본(occupied·capacity)도 읽는다
//   tasks:  plant.tasks(객체) 또는 목록(mapTask 결과)
//
// 결과 state
//   normal   열린·확인한 위험 경보가 없다 (margin 은 UNKNOWN: 평소 여유 값은 서버가 안 보낸다 → 화면은 state 로 문구를 고른다)
//   warning  OPEN + WARNING            critical OPEN + CRITICAL
//   acked    ACK(인지)했지만 해제(CLEARED)되지 않음. level 은 원래 단계를 유지 = 위험은 지속될 수 있음
//   cleared  해제된 경보만 있음(해소)   unknown  확인 필요: 열린 경보인데 여유를 계산할 수 없음(서버 margin_state=UNKNOWN 포함), 또는 BF 통신 끊김
//   held     unknown 인데 서버 단계가 CRITICAL 로 유지된 것('직전 판정 유지')
//   경보 updatedAt 이 오래됐다는 이유로는 unknown 을 만들지 않는다(서버는 값이 바뀔 때만 보내므로 갱신 없음 ≠ 오래됨).
//
// margin.kind  NUMBER 숫자(sec) / CANNOT_CLEAR BF 를 비울 수 없음(위험) / NO_RISK 라인에 차가 없어 BF 가 안 참(안전) /
//              UNKNOWN 계산 불가(경보에 marginSec·marginState·calc 가 모두 없음, 또는 경보 자체가 없음).
//              해제(cleared)된 경보는 마지막 숫자(NUMBER)만 보이고 없으면 UNKNOWN(무한대를 추정하지 않음).
//              열린 경보의 판단은 LineStopRiskCard 와 같다: marginSec 숫자 > marginState > (예전 서버) calc.tFullS 가 null 이면 NO_RISK, 아니면 CANNOT_CLEAR.
//
// agvIds(픽업 담당 AGV) 규칙 (승재님 11/20 답변)
//   경보에는 task_id·agv_id 가 없고, 경보 target(BF)은 AGV 가 아니다 → 경보 값은 보지 않는다.
//   from_station 이 BF 출구(ST-BF-OUT)이고 픽업이 진행 중인 task(ASSIGNED·TO_PICKUP·LOADING)의 agvId 만 담당 AGV 다.
//   여러 대면 task 번호순 목록(중복 없이), 근거가 없으면 빈 배열 → 화면이 '확인 필요'로 보인다. 임의로 한 대를 고르지 않는다.
//   (원인 문구의 '가장 가까운 쉬는 AGV'는 후보일 뿐 실제 배정과 다를 수 있다. 화면이 후보로 따로 표시한다)
//
// updatedAt 은 경보의 값을 그대로 돌려준다(mapAlert 는 ms 숫자). 없으면 null.
const RISK_KIND = 'LINE_STOP_RISK'
const BLOCKED_KIND = 'LINE_BLOCKED'
const BF_OUT_STATION = 'ST-BF-OUT'
// 픽업 진행 중: 배정됨 · 픽업 이동 · 적재. TO_DROPOFF 이후는 이미 BF 를 떠났고, REQUESTED·BLOCKED 등은 담당이 정해지지 않았다
const PICKUP_ACTIVE = new Set(['ASSIGNED', 'TO_PICKUP', 'LOADING'])

const list = (src) =>
  Array.isArray(src) ? src : src && typeof src === 'object' ? Object.values(src) : []
const num = (v) => (typeof v === 'number' && Number.isFinite(v) ? v : null)
const alive = (a) => a.state !== 'CLEARED'
const isAcked = (a) => a.state === 'ACKED' || !!a.ackedBy || a.ackedAt != null
const stamp = (a) => num(a.updatedAt) ?? num(a.openedAt) ?? 0

// 가장 최근에 바뀐 것. 같으면 id 로 정해 결과가 흔들리지 않게 한다
function latest(items) {
  let best = null
  for (const a of items) {
    if (!best) best = a
    else if (stamp(a) > stamp(best) || (stamp(a) === stamp(best) && String(a.id) > String(best.id)))
      best = a
  }
  return best
}

function marginOf(alert) {
  if (!alert) return { kind: 'UNKNOWN', sec: null }
  const sec = num(alert.marginSec)
  if (sec != null) return { kind: 'NUMBER', sec }
  if (alert.marginState === 'CANNOT_CLEAR' || alert.marginState === 'NO_RISK')
    return { kind: alert.marginState, sec: null }
  // 서버가 판단 불가(#128)라고 알렸다: calc 로 비울 수 없음을 짐작하지 않는다
  if (alert.marginState === 'UNKNOWN') return { kind: 'UNKNOWN', sec: null }
  if (alert.calc != null)
    return { kind: alert.calc.tFullS == null ? 'NO_RISK' : 'CANNOT_CLEAR', sec: null }
  return { kind: 'UNKNOWN', sec: null }
}

// BF 점유: zone 의 두 값이 다 있으면 zone, 아니면 경보 calc 의 두 값, 그것도 아니면 있는 값만
function occupancyOf(zone, alert) {
  const zUsed = num(zone?.bufferUsed ?? zone?.occupied)
  const zCap = num(zone?.bufferCapacity ?? zone?.capacity)
  if (zUsed != null && zCap != null) return { occupied: zUsed, capacity: zCap }
  const cUsed = num(alert?.calc?.bfOccupied)
  const cCap = num(alert?.calc?.bfCapacity)
  if (cUsed != null && cCap != null) return { occupied: cUsed, capacity: cCap }
  return { occupied: zUsed ?? cUsed, capacity: zCap ?? cCap }
}

const noteOf = (alert, textKey, codeKey, paramKey) => {
  const text = alert?.[textKey]?.[0]
  if (text == null || text === '') return null
  return { text, code: alert[codeKey]?.[0] ?? null, params: alert[paramKey]?.[0] ?? null }
}

function agvIdsOf(tasks) {
  const fromTasks = list(tasks)
    .filter((t) => t && t.fromStation === BF_OUT_STATION && t.agvId && PICKUP_ACTIVE.has(t.status))
    .sort((a, b) => String(a.taskId).localeCompare(String(b.taskId)))
    .map((t) => String(t.agvId))
  return [...new Set(fromTasks)]
}

export function bfRiskSummary({ alerts, zone, tasks } = {}) {
  const all = list(alerts).filter(Boolean)
  const risks = all.filter((a) => a.kind === RISK_KIND)
  const open = latest(risks.filter(alive))
  const picked = open ?? latest(risks)
  const blocked = all.some((a) => a.kind === BLOCKED_KIND && alive(a))
  const commLost = zone?.comm === 'LOST' || zone?.state === 'COMM_LOST'

  const level =
    open && (open.level === 'WARNING' || open.level === 'CRITICAL') ? open.level : 'NONE'
  const acked = !!open && isAcked(open)
  // 해제된 경보는 마지막 숫자만 보여 준다(무한대 상태를 추정하지 않는다: 이미 해소됨)
  const margin = open
    ? marginOf(open)
    : num(picked?.marginSec) != null
      ? { kind: 'NUMBER', sec: picked.marginSec }
      : { kind: 'UNKNOWN', sec: null }

  let state = 'normal'
  if (commLost) state = 'unknown'
  else if (open && level !== 'NONE') {
    if (margin.kind === 'UNKNOWN') state = 'unknown'
    else if (acked) state = 'acked'
    else state = level === 'CRITICAL' ? 'critical' : 'warning'
  } else if (picked && !open) state = 'cleared'

  // 직전 판정 유지(#128): 위험(CRITICAL)이던 경보가 판단 불가가 되면 서버가 단계를 CRITICAL 로 유지한다.
  // 화면은 위험 색을 유지하고 '확인 필요 · 직전 판정 유지'로 보인다. 처음부터 판단 불가(WARNING)는 해당 없음
  const held =
    state === 'unknown' && !!open && level === 'CRITICAL' && open.marginState === 'UNKNOWN'

  return {
    state,
    level,
    held,
    acked,
    alertId: picked ? String(picked.id) : null,
    updatedAt: picked?.updatedAt ?? null,
    ...occupancyOf(zone, picked),
    margin,
    cause: noteOf(picked, 'causes', 'causeNoteCodes', 'causeNoteParams'),
    action: noteOf(picked, 'suggestions', 'actionNoteCodes', 'actionNoteParams'),
    agvIds: agvIdsOf(tasks),
    blocked,
  }
}
