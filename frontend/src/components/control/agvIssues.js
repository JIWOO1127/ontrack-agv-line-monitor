// AGV 이상과 심각도 (T3-76). 백엔드가 이미 주는 값만 쓴다:
//   ① 통신 끊김 경보 COMM_LOST (docs/api/alerts.md "AGV 통신 끊김 원인·조치", causes 코드)
//   ② AGV state errors[] (VDA 5050 errorType·errorDescription, docs/api/tracking.md)
//   ③ FMS task BLOCKED + block_cause (docs/api/tracking.md)
//   + 진행 없음 AGV_STALLED (T3-75 백엔드가 나오기 전엔 가짜 모드에서만 옴)
// AGV 한 대당 이상 하나로 모으고, 가장 심각한 이유가 제목이 된다.
// 심각도 기준: 이유를 모르거나 사람이 손대야 풀리면 위험, FMS가 처리 중이거나 원인이 AGV 밖이면 주의,
//             실은 것 없이 다른 AGV가 대신하면 알림. ①②③은 화면이 판단한 것이라 경보 단계(배너·소리)는 바꾸지 않는다.
import { isAcked, needsAck } from './summary'
import { localizeAlertNote, localizeAlertNotes, uiText } from './displayText'

// 화면이 보이는 경보 단계: 진행 없음 AGV 는 위험(빨강), AGV 이상으로 묶인 경보(통신 끊김 등)는 그 이상의 심각도,
// 나머지는 서버가 준 단계. 개수만 보이는 곳(서랍 손잡이·머리)의 색이 카드·배너와 어긋나지 않게 한다
export function shownLevel(alert, issues) {
  if (alert?.kind === 'AGV_STALLED') return 'CRITICAL'
  const issue = (issues || []).find((i) => i.alert?.id === alert?.id)
  return issue?.severity ?? alert?.level ?? null
}

// 3D AGV 이름표를 눌렀을 때 서랍에서 보여 줄 카드의 열쇠: 서버 경보가 있으면 그 경보 id, 없으면(AGV 오류·작업 막힘) agv-<AGV id>.
// 배너 항목 id(agv-<AGV id>)와 같은 규칙이다
export const issueFocusKey = (issue) =>
  !issue ? null : issue.alert?.id != null ? String(issue.alert.id) : `agv-${issue.agvId}`

export const SEVERITY_RANK = { CRITICAL: 0, WARNING: 1, INFO: 2 }
const rank = (s) => SEVERITY_RANK[s] ?? 9

// 이유를 모를 때 관제 요원이 현장에 전할 확인 순서 (화면은 uiText로 번역해 보인다)
export const FIELD_CHECKLIST = ['앞 장애물·사람', '비상정지 버튼', '다른 AGV와 막힘', '바퀴·적재물']

// 이유 코드 → 심각도·제목·조치. checklist = 이유를 몰라 현장 확인 순서를 보인다
const REASON = {
  COMM_LOST: { severity: 'WARNING', title: '통신 끊김' },
  COMM_LOST_LOADED: { severity: 'CRITICAL', title: '통신 끊김 · 적재 중' },
  COMM_LOST_UNKNOWN: { severity: 'CRITICAL', title: '통신 끊김 · 작업 모름' },
  // 진행 없음(#105 T3-75): 서버 조치 코드가 이유를 알려 준다. 라인을 막는 멈춤이라 모두 위험
  STALLED_MID_ROUTE: { severity: 'CRITICAL', title: '경로 중간 정지', checklist: true }, // OBSTACLE_CHECK
  STALLED_STATE_MISMATCH: { severity: 'CRITICAL', title: '작업 상태 불일치' }, // CALL_FMS
  STALLED_FIELD_CHECK: { severity: 'CRITICAL', title: '현장 확인 필요' }, // FIELD_CHECK (AGV 오류·배터리)
  STALLED_UNKNOWN: { severity: 'CRITICAL', title: '이유 모름', checklist: true },
  ACTION_ERROR: {
    severity: 'CRITICAL',
    title: '적재·하역 실패',
    actions: ['AGV 적재 상태와 작업 차체 확인', 'FMS 담당에게 작업 다시 지시 요청'],
  },
  ORDER_REJECTED: {
    severity: 'WARNING',
    title: '주문 거부',
    actions: ['FMS 담당에게 주문 내용 확인 요청'],
  },
  AGV_ERROR_UNKNOWN: { severity: 'CRITICAL', title: '알 수 없는 AGV 오류', checklist: true },
  CANCELLED_LOADED: {
    severity: 'CRITICAL',
    title: '적재한 채 주문 취소',
    actions: ['실린 차체 확인', '차체를 어디로 보낼지 FMS 담당과 정하기'],
  },
  REASSIGN_WAIT: {
    severity: 'WARNING',
    title: '재배정 대기',
    actions: ['빈 AGV가 있는지 확인'],
  },
  CANCELLED: { severity: 'INFO', title: '주문 취소 (빈 차)', actions: ['다른 AGV가 대신함'] },
  BLOCKED_UNKNOWN: { severity: 'CRITICAL', title: '작업 막힘 · 이유 모름', checklist: true },
  // 점유 대기(T3-42): FMS가 앞 AGV가 지나가면 자동으로 출발시킨다. 사람이 갈 일이 아니라 알림(T3-108)
  TRAFFIC_WAIT: {
    severity: 'INFO',
    title: '점유 대기 (자동 처리)',
    actions: ['앞 AGV가 지나가면 FMS가 자동 출발'],
  },
  TRAFFIC_DEADLOCK: {
    severity: 'WARNING',
    title: '교착 의심',
    actions: ['FMS 담당에게 경로 확인 요청'],
  },
  TRAFFIC_ROUTE: {
    severity: 'WARNING',
    title: '경로 확인 필요',
    actions: ['FMS 담당에게 경로 확인 요청'],
  },
}

// 제목·고정 조치는 화면 언어로 바꾼다(한국어 화면은 그대로). 호출하는 쪽이 computed라 언어가 바뀌면 다시 계산된다
const reason = (code, detail = '', extra = {}) => {
  const r = REASON[code]
  return {
    code,
    detail,
    ...r,
    title: uiText(r.title),
    ...(r.actions ? { actions: r.actions.map(uiText) } : {}),
    ...extra,
  }
}
// 서버 조치 문구 → 화면 언어 (code가 있으면 번역, 없으면 원문)
const serverActions = (alert) =>
  localizeAlertNotes(alert.suggestions || [], alert.actionNoteCodes, alert.actionNoteParams).filter(
    Boolean,
  )

// 가짜 모드는 errors 칸에 작업 중 표시를 넣는다(발생기 onArrive). 오류가 아니다
const ACTIVITY_CODES = new Set(['LOADING', 'UNLOADING', 'CHARGING'])
function errorReason(agv) {
  const e = (agv?.errors || []).find((x) => x && !ACTIVITY_CODES.has(x.code))
  if (!e) return null
  if (e.code === 'actionError') return reason('ACTION_ERROR', e.text || '')
  if (e.code === 'orderError' || e.code === 'validationError')
    return reason('ORDER_REJECTED', e.text || '')
  return reason('AGV_ERROR_UNKNOWN', [e.code, e.text].filter(Boolean).join(' · '))
}

const BLOCK = {
  ORDER_CANCELLED_LOADED: 'CANCELLED_LOADED',
  ORDER_CANCELLED: 'CANCELLED',
  AGV_LOST: 'REASSIGN_WAIT',
  INTERSECTION_OCCUPIED: 'TRAFFIC_WAIT',
  EDGE_OCCUPIED: 'TRAFFIC_WAIT',
  DEADLOCK_SUSPECTED: 'TRAFFIC_DEADLOCK',
  ROUTE_BLOCKED: 'TRAFFIC_ROUTE',
}
function blockReason(t) {
  const code = BLOCK[t.blockCause] || 'BLOCKED_UNKNOWN'
  const detail =
    code === 'BLOCKED_UNKNOWN'
      ? `${uiText('작업')} ${t.taskId} · ${uiText('이유')} ${t.blockCause || uiText('없음')}`
      : `${uiText('작업')} ${t.taskId}`
  return reason(code, detail, { taskId: t.taskId, since: t.updatedAt ?? null })
}

// 진행 없음: 서버 조치 코드 → 이유. 이유 줄은 서버 원인 문구, 할 일은 서버 조치 문구(현장 확인 순서가 있는 이유는 그 순서)
const STALL_BY_ACTION = {
  OBSTACLE_CHECK: 'STALLED_MID_ROUTE',
  CALL_FMS: 'STALLED_STATE_MISMATCH',
  FIELD_CHECK: 'STALLED_FIELD_CHECK',
}
function stallReason(alert) {
  const hit = (alert.actionCodes || []).find((c) => STALL_BY_ACTION[c])
  const causes = localizeAlertNotes(alert.causes || [], alert.causeNoteCodes, alert.causeNoteParams)
  return reason(hit ? STALL_BY_ACTION[hit] : 'STALLED_UNKNOWN', causes.join(' · '), {
    actions: serverActions(alert),
  })
}

// 통신 끊김: causes 코드(AGV_LOAD 줄이 '없음'이 아니면 적재 중, AGV_TASK_UNKNOWN이면 작업 모름).
// 코드가 없으면(가짜 모드·옛 형식) AGV가 마지막으로 보고한 적재로 본다
function commReason(alert, agv) {
  const items = alert.causeItems || []
  const load = items.find((c) => c.code === 'AGV_LOAD')
  const loaded = load ? !/없음\s*$/.test(load.text || '') : (agv?.loads || []).length > 0
  const code = loaded
    ? 'COMM_LOST_LOADED'
    : items.some((c) => c.code === 'AGV_TASK_UNKNOWN')
      ? 'COMM_LOST_UNKNOWN'
      : 'COMM_LOST'
  // 원인 줄은 code별로 화면 언어로 (code를 모르면 서버 원문)
  const lines = items.length
    ? items.filter((c) => c.code !== 'COMM_LOST').map((c) => localizeAlertNote(c.text, c.code))
    : []
  const detail = (
    lines.length
      ? lines
      : localizeAlertNotes(alert.causes || [], alert.causeNoteCodes, alert.causeNoteParams)
  ).join(' · ')
  return reason(code, detail, { actions: serverActions(alert) })
}

const isOpen = (a) => !!a && a.state !== 'CLEARED'
const list = (v) => (Array.isArray(v) ? v : Object.values(v || {}))

// 경보가 AGV를 가리키는가 (가짜 모드는 target_kind가 없다)
function agvTarget(a, agvs) {
  if (!a?.target) return null
  if (a.targetKind === 'AGV') return a.target
  if (!a.targetKind && (agvs?.[a.target] || /^AGV/i.test(a.target))) return a.target
  return null
}

/**
 * AGV 이상 목록. 위험 → 주의 → 알림, 같은 단계면 오래된 것(멈춘 지 오래) 먼저.
 * @param alerts   Alert[] 또는 id → Alert (mapAlert 결과)
 * @param agvs     AGV ID → AGV (mapAgv 결과)
 * @param tasks    task ID → task (mapTask 결과)
 * @param opts.skipAlertIds 이미 다른 곳(정지 권고 카드 원인 줄)에 보이는 진행 없음 경보 id
 * @returns {Array<{key, agvId, severity, code, title, reasons, alert, since, node, taskId, actions, checklist}>}
 */
export function agvIssues(alerts, agvs, tasks, { skipAlertIds = [] } = {}) {
  const skip = new Set(skipAlertIds)
  const byAgv = new Map()
  const slot = (id) => {
    if (!byAgv.has(id)) byAgv.set(id, { comm: null, stall: null, task: null })
    return byAgv.get(id)
  }
  for (const a of list(alerts)) {
    if (!isOpen(a) || skip.has(a.id)) continue
    const id = agvTarget(a, agvs)
    if (!id) continue
    if (a.kind === 'COMM_LOST') slot(id).comm = a
    else if (a.kind === 'AGV_STALLED') slot(id).stall = a
  }
  for (const t of list(tasks)) {
    if (t?.status === 'BLOCKED' && t.agvId && !slot(t.agvId).task) slot(t.agvId).task = t
  }
  for (const id of Object.keys(agvs || {})) if (errorReason(agvs[id])) slot(id)

  const out = []
  for (const [agvId, s] of byAgv) {
    const agv = agvs?.[agvId] || null
    const reasons = []
    const comm = s.comm ? commReason(s.comm, agv) : null
    if (comm) reasons.push(comm)
    const err = s.comm ? null : errorReason(agv) // 끊긴 AGV의 errors는 끊기기 전 값
    if (err) reasons.push(err)
    const blocked = s.task ? blockReason(s.task) : null
    if (blocked && !(comm && blocked.code === 'REASSIGN_WAIT')) reasons.push(blocked)
    if (s.stall && !reasons.length) reasons.push(stallReason(s.stall))
    if (!reasons.length) continue
    reasons.sort((a, b) => rank(a.severity) - rank(b.severity))
    const top = reasons[0]
    const alert = s.comm || s.stall || null
    const title = s.stall && !s.comm ? `${uiText('AGV 진행 없음')} · ${top.title}` : top.title
    out.push({
      key: agvId,
      agvId,
      severity: top.severity,
      code: top.code,
      title,
      reasons,
      alert,
      since: alert ? (alert.since ?? alert.openedAt ?? null) : (top.since ?? null),
      node: s.stall?.node ?? agv?.lastNodeId ?? null,
      taskId: s.stall?.taskId ?? top.taskId ?? agv?.taskId ?? null,
      actions: top.actions?.length ? top.actions : alert ? serverActions(alert) : [],
      checklist: !!top.checklist,
    })
  }
  // 확인한 경보의 이상은 확인 전 것 아래로 (T3-81, 경보 칸 sortAlerts와 같은 규칙)
  return out.sort(
    (a, b) =>
      isAcked(a.alert) - isAcked(b.alert) ||
      rank(a.severity) - rank(b.severity) ||
      (a.since ?? Infinity) - (b.since ?? Infinity) ||
      a.agvId.localeCompare(b.agvId),
  )
}

export function agvIssueMap(alerts, agvs, tasks, opts) {
  return Object.fromEntries(agvIssues(alerts, agvs, tasks, opts).map((i) => [i.agvId, i]))
}

// 이상 목록 묶기: 같은 이유(code)가 GROUP_MIN대 이상이면 한 줄 (그 이유 첫 자리)
export const GROUP_MIN = 3
export function groupIssues(issues) {
  const count = {}
  for (const i of issues || []) count[i.code] = (count[i.code] || 0) + 1
  const out = []
  const groups = new Map()
  for (const i of issues || []) {
    if (count[i.code] < GROUP_MIN) {
      out.push({ key: i.key, issue: i })
      continue
    }
    let g = groups.get(i.code)
    if (!g) {
      g = { key: `g-${i.code}`, code: i.code, severity: i.severity, items: [], unack: 0 }
      groups.set(i.code, g)
      out.push(g)
    }
    g.items.push(i)
    if (i.alert && needsAck(i.alert)) g.unack++
  }
  for (const g of groups.values()) g.label = `${g.items[0].title} ${g.items.length}${uiText('대')}`
  return out
}

// AGV 위험 배너 (11/19): 메인 라인이 멈추지 않게 하려면 AGV 위험을 바로 알아야 한다 → 위험 단계만 배너에.
// 서버 경보(통신 끊김·진행 없음)는 미확인일 때만(확인하면 내려감), 확인 버튼이 없는 이상(AGV 오류·작업 막힘)은 풀릴 때까지.
// 모양은 summary.bannerItems와 같고, [자세히]에서 그 AGV를 고르도록 agvId를 더한다
export function agvBannerItems(issues) {
  return (issues || [])
    .filter((i) => i.severity === 'CRITICAL' && (!i.alert || needsAck(i.alert)))
    .map((i) => ({
      id: `agv-${i.agvId}`,
      kindLabel: uiText('AGV 위험'),
      title: `${i.agvId} · ${i.title}`,
      target: i.node || '',
      ts: i.since ?? null,
      agvId: i.agvId,
    }))
}

// 3D 바닥 고리: 위험 빨강(서버 경보가 아직 미확인이면 퍼짐), 주의 주황, 알림은 고리 없음
export function issueRing(issue) {
  if (!issue || issue.severity === 'INFO') return null
  if (issue.severity === 'CRITICAL')
    return { tone: 'critical', pulse: !!issue.alert && needsAck(issue.alert) }
  return { tone: 'warning', pulse: false }
}
