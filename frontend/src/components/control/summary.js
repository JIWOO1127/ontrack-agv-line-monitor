// 관제 서랍 계산 (순수 함수). 화면 컴포넌트는 이 결과만 그린다 → 테스트가 쉽다.
// 입력은 계약서의 정규화 모양(Alert, Vehicle, Task, Equipment, PlanItem)이다.
import { agvBusy } from '@/domain/plantItems'
import { isCharging } from '@/domain/chargers'
import { agvBatteryLow } from '@/domain/master/adapter'
import { ALERT_ACTION_LABEL, ALERT_KIND_LABEL } from './format'

export const RECOMMENDATION_KINDS = ['LINE_STOP_RISK', 'INSPECTION_IDLE']

const LEVEL_RANK = { CRITICAL: 0, WARNING: 1, INFO: 2 }

// 객체(id → 값) 또는 배열을 배열로
export function toList(src) {
  if (!src) return []
  return Array.isArray(src) ? src.filter(Boolean) : Object.values(src).filter(Boolean)
}

// 확인 버튼을 보일 경보: 아직 아무도 확인하지 않았다 (해제됐어도 확인 기록은 남긴다)
// 심각도 → 색 기준(전 화면 공통): 위험(CRITICAL) 빨강, 주의(WARNING) 주황, 알림(INFO)·그 밖은 무채색.
// 목록에서 가장 심각한 단계와 그 글자 색 클래스. 개수만 보이는 곳(서랍 손잡이·머리)이 가장 심각한 것의 색을 따른다
// levelOf: 화면이 실제로 보이는 단계를 따로 정할 때(기본은 서버가 준 alert.level)
export function worstLevel(alerts, levelOf = (a) => a?.level) {
  let worst = null
  for (const a of alerts || []) {
    const level = levelOf(a)
    if (level === 'CRITICAL') return 'CRITICAL'
    if (level === 'WARNING') worst = 'WARNING'
  }
  return worst
}
export const levelTone = (level) =>
  level === 'CRITICAL' ? 'is-critical' : level === 'WARNING' ? 'is-warning' : ''

export function needsAck(alert) {
  return !!alert && alert.state !== 'ACKED' && !alert.ackedBy && alert.ackedAt == null
}

// 확인했지만 아직 해제 전 (T3-81): 서랍에서 확인 전 것 아래로 내리고 흐리게 그린다
export function isAcked(alert) {
  return !!alert && alert.state !== 'CLEARED' && !needsAck(alert)
}
// 확인 직후 "방금 확인함"을 눈에 띄게 보이는 시간 (T3-81, 눌러도 반응 없어 보이지 않게)
export const JUST_ACKED_MS = 5000
const stateRank = (a) => (a.state === 'CLEARED' ? 2 : isAcked(a) ? 1 : 0)

// 경보 정렬: 미확인 → 확인함 → 해제, 같은 안에서는 위험 → 주의 → 알림, 그다음 최근 갱신이 위
export function sortAlerts(alerts) {
  return toList(alerts)
    .slice()
    .sort(
      (a, b) =>
        stateRank(a) - stateRank(b) ||
        (LEVEL_RANK[a.level] ?? 9) - (LEVEL_RANK[b.level] ?? 9) ||
        (b.updatedAt ?? b.openedAt ?? 0) - (a.updatedAt ?? a.openedAt ?? 0),
    )
}

/* ───────── 경보 단계 (T3-76, 서지우 11/19): 행동 기준 3단계 → 알람 피로 줄이기 ─────────
 * DECIDE 판단 필요: 메인 라인 정지 CRITICAL, 라인 막힘 → 위 배너 + 확인 (소리·강조는 이 단계만)
 *   + AGV 위험(agvIssues.agvBannerItems, 11/19)도 배너에, 항상 맨 앞에 붙인다(ControlOverlay)
 * ACT    조치 필요: 진행 없음·통신 끊김·설비 고장·그 밖 → 경보 목록 카드 + 3D 색, 배너·소리 없음
 * RECORD 기록만: 빈 AGV 자동 재배정, 셀 고장 → S4 배정 → 경보 목록에 안 올림(작업 목록·이력에만)
 *   기록만 종류 이름은 T3-75 alerts.md 확정 뒤 RECORD_KINDS에 넣는다 */
export const RECORD_KINDS = []
export function alertTier(alert) {
  if (!alert) return null
  if (RECORD_KINDS.includes(alert.kind)) return 'RECORD'
  if (alert.kind === 'LINE_BLOCKED') return 'DECIDE'
  if (RECOMMENDATION_KINDS.includes(alert.kind) && alert.level === 'CRITICAL') return 'DECIDE'
  return 'ACT'
}

// 경보 배너: 판단 필요 단계의 미확인만, 가장 최근 것이 앞
export function bannerItems(alerts) {
  return sortAlerts(alerts)
    .filter((a) => a.state === 'OPEN' && alertTier(a) === 'DECIDE')
    .map((a) => ({
      id: a.id,
      kind: a.kind,
      kindLabel: ALERT_KIND_LABEL[a.kind] || '경보',
      title: a.title || ALERT_KIND_LABEL[a.kind] || a.kind,
      target: a.targetLabel || a.target || '', // 묶은 경보는 막힌 구간 이름(targetLabel)을 보인다
      ts: a.updatedAt ?? a.openedAt ?? null,
    }))
}

// 권고 카드의 단계 표시. stage: 'warning' | 'critical' | 'cleared' | 'stop' | 'restart' | 'info'
// 권고 카드의 단계. stage·text 는 글자(정지 권고·재가동 권고·살펴보는 중·정지 위험·주의…), tone·cls 는 색이다.
// 색은 서버 경보 단계(level)를 따른다: 위험 빨강 · 주의 주황 · 그 밖 무채색 — 3D 표시·배너·서랍 손잡이와 같은 기준.
// (검사 라인 권고는 서버가 level 을 주의로 고정해 보내므로, advice 로 색을 따로 정하면 3D와 서랍 색이 어긋난다)
export function recommendationStage(alert) {
  if (!alert) return null
  if (alert.state === 'CLEARED') return { stage: 'cleared', text: '해제', cls: '', tone: 'cleared' }
  const tone =
    alert.level === 'CRITICAL' ? 'critical' : alert.level === 'WARNING' ? 'warning' : 'info'
  const cls = levelTone(alert.level)
  if (alert.kind === 'INSPECTION_IDLE') {
    if (alert.advice === 'RESTART') return { stage: 'restart', text: '재가동 권고', cls, tone }
    if (alert.advice === 'STOP') return { stage: 'stop', text: '정지 권고', cls, tone }
    return { stage: 'info', text: '살펴보는 중', cls, tone }
  }
  // 메인 라인: '정지 권고' 대신 '정지 위험 · 대응 필요' (T3-81). 정지 여부는 작업자 HMI에서 판단한다
  if (alert.level === 'CRITICAL')
    return { stage: 'critical', text: '정지 위험 · 대응 필요', cls, tone }
  if (alert.level === 'WARNING') return { stage: 'warning', text: '주의', cls, tone }
  return { stage: 'info', text: '알림', cls, tone }
}

// 차량의 지금 단계: 끝나지 않은 첫 단계 중 들어온(진입·시작) 것, 없으면 마지막으로 끝난 단계
export function currentStep(vehicle) {
  const steps = vehicle?.steps || []
  let lastDone = null
  for (const s of steps) {
    const last = s.attempts?.[s.attempts.length - 1]
    if (!last) continue
    if (last.endedAt == null && (last.arrivedAt != null || last.startedAt != null)) return s
    if (last.endedAt != null) lastDone = s
  }
  return lastDone
}

// 재작업 횟수 = 회차 수 − 1 (단계마다 합)
export function reworkCount(vehicle) {
  return (vehicle?.steps || []).reduce((n, s) => n + Math.max(0, (s.attempts?.length || 0) - 1), 0)
}

// 재공 차량 목록: 진행 중만, 투입 순서(오래된 것이 위)
export function wipVehicles(vehicles) {
  return toList(vehicles)
    .filter((v) => v.status !== 'DONE')
    .sort((a, b) => (a.createdAt ?? 0) - (b.createdAt ?? 0))
}

// 단계 진행: 마지막 회차가 끝났으면 완료, 시작했으면 작업 중, 들어오기만 했으면 대기
function stepPhase(step) {
  const last = step?.attempts?.[step.attempts.length - 1]
  if (!last) return ''
  return last.endedAt != null ? '완료' : last.startedAt != null ? '작업 중' : '대기'
}

// 작업 탭 "설비·라인 작업": 지금 차량이 들어와 있는 구역별로 그 차량의 단계와 구역 설비 상태.
// 차량 없는 구역은 뺀다(할 일이 없음). 구역 순서는 기준정보를 따른다.
export function zoneJobs(vehicles, equipments, layout) {
  const eqById = Object.fromEntries(toList(equipments).map((e) => [e.equipId, e]))
  const order = (layout?.ZONES || []).map((z) => z.id)
  const nameOf = Object.fromEntries((layout?.ZONES || []).map((z) => [z.id, z.name]))
  const byZone = new Map()
  for (const v of wipVehicles(vehicles)) {
    if (!v.currentZone) continue
    const step = currentStep(v)
    if (!byZone.has(v.currentZone)) byZone.set(v.currentZone, [])
    byZone.get(v.currentZone).push({
      bodyNo: v.bodyNo,
      spec: v.spec,
      stepLabel: step?.label || '',
      phase: stepPhase(step),
    })
  }
  const pos = (id) => {
    const i = order.indexOf(id)
    return i < 0 ? order.length : i
  }
  return [...byZone.entries()]
    .sort(([a], [b]) => pos(a) - pos(b) || a.localeCompare(b))
    .map(([zoneId, list]) => ({
      zoneId,
      name: nameOf[zoneId] || '',
      vehicles: list,
      units: (layout?.EQUIPMENT_UNITS || [])
        .filter((u) => u.zoneId === zoneId)
        .sort((a, b) => (a.slot ?? 0) - (b.slot ?? 0))
        .map((u) => ({ id: u.id, name: u.name, state: eqById[u.id]?.state ?? 'UNKNOWN' })),
    }))
}

const DONE_TASK = new Set(['COMPLETED', 'CANCELLED', 'FAILED'])
// task 묶기: 진행(AGV 배정됨) / 대기(아직 AGV 없음). 끝난 것은 빼고, 멈춘 작업(BLOCKED)이 맨 위, 그다음 ETA 짧은 것
export function groupTasks(tasks) {
  const open = toList(tasks).filter((t) => !DONE_TASK.has(t.status))
  const blockedFirst = (a, b) => (b.status === 'BLOCKED') - (a.status === 'BLOCKED')
  const byEta = (a, b) => blockedFirst(a, b) || (a.etaS ?? 1e9) - (b.etaS ?? 1e9)
  return {
    active: open.filter((t) => t.agvId && t.status !== 'PLANNED').sort(byEta),
    waiting: open
      .filter((t) => !t.agvId || t.status === 'PLANNED')
      .sort((a, b) => blockedFirst(a, b) || (a.updatedAt ?? 0) - (b.updatedAt ?? 0)),
  }
}

// 계획 진행률: 발행된 계획만 합한다. 계획이 없으면 total 0
export function planProgress(plans) {
  const live = toList(plans).filter((p) => p.status === 'RELEASED' || p.status === 'DONE')
  return {
    count: live.length,
    total: live.reduce((n, p) => n + (p.total || 0), 0),
    // 진행률이 없는 계획이 있으면(서버가 안 보냄) 모름 = null
    released: live.some((p) => p.released == null)
      ? null
      : live.reduce((n, p) => n + p.released, 0),
    done: live.some((p) => p.done == null) ? null : live.reduce((n, p) => n + p.done, 0),
  }
}

// 완료 대수 글자: 계획이 있으면 '완료/계획', 계획 완료 수를 모르면(서버가 진행률을 안 보냄) 완료 차량 수로.
// 아무것도 모르면 '—'. 아래 서랍 손잡이와 KpiPanel이 같은 값을 보이도록 여기서 한 번만 정한다
export function doneText(kpi) {
  const done = kpi?.planDone ?? kpi?.done ?? null
  if (kpi?.planTotal) return `${done ?? '—'}/${kpi.planTotal}`
  return done == null ? '—' : String(done)
}

// KPI: 계산할 수 있는 것만. 못 하면 null (화면에 '—')
// 기간 (T3-67): 계획 달성·직행률 = 오늘(한국 날짜, 출고 시각 기준) · 시간당 생산 = 최근 60분 · 재공·AGV = 지금 ·
// 설비 가동률 = 서버가 켜진 뒤 누적(utilization). 서버 값이 없으면 지금 RUN 비율로 대신한다(equipUtilLive)
export const UPH_WINDOW_MS = 3600_000
export const UPH_BIN_MS = 600_000 // 시간당 생산 막대 한 칸 = 10분
const KST_MS = 9 * 3600_000
const kstDay = (ms) => Math.floor((ms + KST_MS) / 86_400_000)
const fin = (v) => typeof v === 'number' && Number.isFinite(v)
const reworksOf = (v) => (fin(v?.reworkCount) ? v.reworkCount : reworkCount(v))

export function kpis({ vehicles, equipments, agvs, plans, zones, now = Date.now() } = {}) {
  const vs = toList(vehicles)
  const doneVs = vs.filter((v) => v.status === 'DONE')
  const doneCount = doneVs.length
  const prog = planProgress(plans)
  const allEq = toList(equipments)
  const eq = allEq.filter((e) => e.state && e.state !== 'UNKNOWN')
  const running = eq.filter((e) => e.state === 'RUN').length
  const ag = toList(agvs)
  const busyCount = ag.filter(agvBusy).length

  // 직행률: 오늘 출고한 차 중 재작업이 없는 차
  const today = kstDay(now)
  const doneToday = doneVs.filter((v) => fin(v.finishedAt) && kstDay(v.finishedAt) === today)
  const fpyOk = doneToday.filter((v) => reworksOf(v) === 0).length

  // 시간당 생산: 최근 60분 출고 대수 + 10분 단위 6칸(오래된 칸 → 최근 칸)
  const bins = Array(UPH_WINDOW_MS / UPH_BIN_MS).fill(0)
  let uph = 0
  for (const v of doneVs) {
    if (!fin(v.finishedAt)) continue
    const age = now - v.finishedAt
    if (age < 0 || age >= UPH_WINDOW_MS) continue
    uph++
    bins[bins.length - 1 - Math.floor(age / UPH_BIN_MS)]++
  }
  // 첫 투입 뒤 60분이 안 지났으면 시간당 생산을 목표와 비교하지 않는다 (판단 보류)
  const firstIn = vs.reduce(
    (m, v) => (fin(v.createdAt) && v.createdAt < m ? v.createdAt : m),
    Infinity,
  )
  const uphSettled = fin(firstIn) && now - firstIn >= UPH_WINDOW_MS

  // 도넛·칸 그림용 구성 (T3-67 시안): 재공은 차가 있는 구역, 설비·AGV는 지금 상태
  const wipParts = { main: 0, bf: 0, cell: 0, insp: 0, other: 0 }
  for (const v of vs) {
    if (v.status === 'DONE') continue
    const z = String(v.currentZone ?? '')
    if (z === 'BF') wipParts.bf++
    else if (/^S\d/.test(z)) wipParts.cell++
    else if (/^Q\d/.test(z) || z === 'OUT') wipParts.insp++
    else if (z === 'IN' || /^M\d/.test(z)) wipParts.main++
    else wipParts.other++
  }
  const equipParts = { run: 0, idle: 0, stop: 0, down: 0 }
  for (const e of eq) {
    if (e.state === 'RUN') equipParts.run++
    else if (e.state === 'DOWN') equipParts.down++
    else if (e.state === 'STOP') equipParts.stop++
    else equipParts.idle++ // IDLE·STARVED·BLOCKED = 일감 없음·막힘
  }
  const agvParts = { busy: 0, idle: 0, charge: 0, err: 0 }
  for (const a of ag) {
    if (a.comm === 'NONE') continue
    if (isCharging(a)) agvParts.charge++
    else if (a.comm === 'LOST' || a.errors?.length) agvParts.err++
    else if (agvBusy(a)) agvParts.busy++
    else agvParts.idle++
  }

  // 설비 가동률: 서버 누적 utilization(0~1) 평균
  const utils = allEq.map((e) => e.utilization).filter(fin)
  const bf = toList(zones).find((z) => z.zoneId === 'BF')

  // 계획 완료 수: 서버가 진행률(done)을 주면 그 값, 아니면 발행된 계획 ID가 붙은 출고 차량 수 (계획 밖 차는 세지 않는다)
  const livePlanIds = new Set(
    toList(plans)
      .filter((p) => (p.status === 'RELEASED' || p.status === 'DONE') && p.planId)
      .map((p) => p.planId),
  )
  const planDoneByVehicles = livePlanIds.size
    ? doneVs.filter((v) => livePlanIds.has(v.planId)).length
    : null

  return {
    done: vs.length ? doneCount : null,
    planDone: prog.total ? (prog.done ?? (vs.length ? planDoneByVehicles : null)) : null,
    planTotal: prog.total || null,
    wip: vs.length ? vs.length - doneCount : null,
    // 시간당 생산 (최근 60분)
    uph: vs.length ? uph : null,
    uphBins: vs.length ? bins : null,
    uphSettled,
    // 직행률 (오늘)
    doneToday: vs.length ? doneToday.length : null,
    fpyOk: vs.length ? fpyOk : null,
    fpyPct: doneToday.length ? Math.round((fpyOk / doneToday.length) * 1000) / 10 : null,
    // 재공 옆 BF 칸
    wipParts: vs.length ? wipParts : null,
    equipParts: eq.length ? equipParts : null,
    agvParts: ag.length ? agvParts : null,
    bufferUsed: bf?.bufferUsed ?? null,
    bufferCapacity: bf?.bufferCapacity ?? null,
    equipRunPct: eq.length ? Math.round((running / eq.length) * 100) : null,
    equipUtilPct: utils.length
      ? Math.round((utils.reduce((a, b) => a + b, 0) / utils.length) * 100)
      : null,
    equipRunning: eq.length ? running : null,
    equipKnown: eq.length || null,
    equipDown: eq.length ? eq.filter((e) => e.state === 'DOWN').length : null,
    agvBusy: ag.length ? busyCount : null,
    agvTotal: ag.length || null,
    agvLost: ag.length ? ag.filter((a) => a.comm === 'LOST').length : null,
  }
}

/* ───────── 왼쪽 서랍: AGV 현황 (목업 FE-FLT-01) ───────── */
export const AGV_STATE_TEXT = {
  BUSY: '작업 중',
  IDLE: '대기',
  ERROR: '멈춤',
  LOST: '통신 끊김',
  NONE: '받은 적 없음',
}

function agvState(a) {
  if (!a || a.comm === 'NONE') return 'NONE'
  if (a.comm === 'LOST') return 'LOST'
  if (a.errors?.length) return 'ERROR'
  return agvBusy(a) ? 'BUSY' : 'IDLE'
}

// 기준정보 AGV 전부(받은 적 없어도 보임) + 기준정보에 없는데 받은 AGV. 차체 → 부품, ID 순
export function fleetRows(agvs, layout) {
  const byId = Object.fromEntries(toList(agvs).map((a) => [a.agvId, a]))
  const fleet = layout?.AGV_FLEET || []
  const ids = [...new Set([...fleet.map((f) => f.id), ...Object.keys(byId)])]
  const order = { BODY: 0, PART: 1 }
  return ids
    .map((id) => {
      const a = byId[id] || null
      const f = fleet.find((x) => x.id === id)
      const low = agvBatteryLow(layout, id)
      const battery = a?.batteryPct ?? null
      return {
        agvId: id,
        kind: a?.kind ?? f?.kind ?? null,
        state: agvState(a),
        reason: a?.errors?.[0]?.text || a?.errors?.[0]?.code || '',
        battery,
        batteryLow: battery != null && battery <= low,
        node: a?.lastNodeId ?? null,
        taskId: a?.taskId ?? null,
      }
    })
    .sort((x, y) => (order[x.kind] ?? 2) - (order[y.kind] ?? 2) || x.agvId.localeCompare(y.agvId))
}

// 가용 = 통신이 되는 AGV(멈춤 제외). 기준정보 대수와 같이 보인다
export function fleetSummary(rows, layout) {
  const list = rows || []
  return {
    available: list.filter((r) => r.state === 'BUSY' || r.state === 'IDLE').length,
    total: list.length,
    master: layout?.AGV_FLEET?.length ?? null,
  }
}

/* ───────── 왼쪽 서랍: 설비 현황 (목업 FE-EQP-01) ───────── */
const GROUPS = [
  { key: 'MAIN', label: '메인 라인' },
  { key: 'CELL', label: '셀' },
  { key: 'INSP', label: '검사·출고' },
]
function groupOf(zoneId, zone) {
  if (zone?.zoneType === '셀') return 'CELL'
  if (zone?.zoneType === '검사' || zoneId === 'OUT' || zoneId.startsWith('Q')) return 'INSP'
  if (['입출', '컨베이어', '버퍼'].includes(zone?.zoneType)) return 'MAIN'
  return null // 창고·키팅·충전: 이번 화면에서 뺌
}

// 기준정보 설비 단위를 구역별로 묶고, 받은 설비 상태와 지금 그 구역에 있는 차량을 붙인다.
// 설비 상태는 단위 ID로 찾는다(서버 설비 응답에는 구역이 없다)
export function equipmentGroups(equipments, vehicles, layout) {
  const eqById = Object.fromEntries(toList(equipments).map((e) => [e.equipId, e]))
  const zoneById = Object.fromEntries((layout?.ZONES || []).map((z) => [z.id, z]))
  const zoneOrder = (layout?.ZONES || []).map((z) => z.id)
  const carsIn = {}
  for (const v of toList(vehicles))
    if (v.status !== 'DONE' && v.currentZone) (carsIn[v.currentZone] ||= []).push(v.bodyNo)

  const zones = new Map()
  for (const u of layout?.EQUIPMENT_UNITS || []) {
    const group = groupOf(u.zoneId, zoneById[u.zoneId])
    if (!group) continue
    if (!zones.has(u.zoneId))
      zones.set(u.zoneId, {
        zoneId: u.zoneId,
        name: zoneById[u.zoneId]?.name || '',
        group,
        units: [],
        vehicles: (carsIn[u.zoneId] || []).sort(),
      })
    const e = eqById[u.id]
    zones.get(u.zoneId).units.push({
      id: u.id,
      name: u.name,
      state: e?.state ?? 'UNKNOWN',
      comm: e?.comm ?? 'NONE',
      alarm: e?.alarm ?? null,
    })
  }
  const pos = (id) => {
    const i = zoneOrder.indexOf(id)
    return i < 0 ? zoneOrder.length : i
  }
  const out = GROUPS.map((g) => ({
    ...g,
    zones: [...zones.values()]
      .filter((z) => z.group === g.key)
      .sort((a, b) => pos(a.zoneId) - pos(b.zoneId) || a.zoneId.localeCompare(b.zoneId)),
  })).filter((g) => g.zones.length)

  // 실물 설비(PLC·인버터): 3D 설비 단위가 아니라 구역 아래 못 넣는다 → 마지막에 따로 묶는다.
  // 수신 시각은 받은 적 있을 때만(comm이 NONE이면 null)
  const devices = (layout?.OTHER_DEVICES || [])
    .filter((d) => d.dataSource === '실물')
    .map((d) => {
      const e = eqById[d.id]
      return {
        id: d.id,
        name: d.name,
        zoneId: d.zoneId,
        state: e?.state ?? 'UNKNOWN',
        comm: e?.comm ?? 'NONE',
        updatedAt: e ? (e.updatedAt ?? null) : null,
      }
    })
  if (devices.length) out.push({ key: 'REAL', label: '실물 설비 (PLC·인버터)', zones: [], devices })
  return out
}

// 왼쪽 서랍 작업 탭 (T3-48, 목업 FE-FLT-01): 진행 중 / 대기 / 최근 완료 + 위 요약
// 최근 완료 = 끝난 지 RECENT_MS 안 (서버는 끝난 task를 30분 동안 목록에 둔다, tracking.md)
export const RECENT_MS = 30 * 60_000
export function taskBoard(tasks, now = Date.now()) {
  const g = groupTasks(tasks)
  const recent = toList(tasks)
    .filter((t) => DONE_TASK.has(t.status) && now - (t.updatedAt ?? 0) < RECENT_MS)
    .sort((a, b) => (b.updatedAt ?? 0) - (a.updatedAt ?? 0))
  const blocked = [...g.active, ...g.waiting].filter((t) => t.status === 'BLOCKED').length
  return { active: g.active, waiting: g.waiting, recent, blocked }
}

// 운반 단계 막대 (목업 ▬▬▬▬): 배정 → 픽업 이동 → 적재 → 운송 → 하역. 완료면 전부, 모르면 0
const LEG_STEPS = ['ASSIGNED', 'TO_PICKUP', 'LOADING', 'TO_DROPOFF', 'UNLOADING']
export function legProgress(status) {
  if (status === 'COMPLETED') return { done: LEG_STEPS.length, total: LEG_STEPS.length }
  const i = LEG_STEPS.indexOf(status)
  return { done: i < 0 ? 0 : i + 1, total: LEG_STEPS.length }
}

/* ───────── AGV 진행 없음 (T3-76) ───────── */
export const STALLED = 'AGV_STALLED'
const isOpen = (a) => !!a && a.state !== 'CLEARED'
const sinceOf = (a) => a?.since ?? a?.openedAt ?? null

// 열린 진행 없음 경보: AGV ID → 경보 (같은 AGV에 여러 건이면 가장 최근에 멈춘 것)
export function stalledByAgv(alerts) {
  const out = {}
  for (const a of toList(alerts)) {
    if (a.kind !== STALLED || !isOpen(a) || !a.target) continue
    const prev = out[a.target]
    if (!prev || (sinceOf(a) ?? 0) > (sinceOf(prev) ?? 0)) out[a.target] = a
  }
  return out
}

// 진행 없음 카드 글자: 위치(경보 node → 없으면 AGV 마지막 노드), 작업, 언제부터, 조치(코드면 한국어 이름)
export function stalledInfo(alert, agv = null) {
  return {
    agvId: alert?.target ?? null,
    node: alert?.node ?? agv?.lastNodeId ?? null,
    taskId: alert?.taskId ?? agv?.taskId ?? null,
    since: sinceOf(alert),
    actions: (alert?.suggestions || []).map((t) => ALERT_ACTION_LABEL[t] || t).filter(Boolean),
  }
}

// 정지 권고의 원인이 된 진행 없음 경보들. 원인 글자에 그 AGV ID가 있거나(백엔드가 설명 끝에 붙임),
// 원인 코드가 AGV_STALLED이면 열린 진행 없음 전부. 권고 카드 안에 넣고 따로 카드를 띄우지 않는다
export function stalledCauseOf(rec, alerts) {
  if (!rec || !RECOMMENDATION_KINDS.includes(rec.kind) || rec.state === 'CLEARED') return []
  const open = Object.values(stalledByAgv(alerts))
  const text = (rec.causes || []).join(' ')
  const hit = open.filter((s) => text.includes(s.target))
  if (hit.length) return hit
  return (rec.causeCodes || []).includes(STALLED) ? open : []
}

// 경보 목록 묶기: 같은 종류가 GROUP_MIN개 이상이면 한 줄로(그 종류 첫 경보 자리). 나머지는 그대로
export const GROUP_MIN = 3
export function groupAlerts(list) {
  const count = {}
  for (const a of list || []) count[a.kind] = (count[a.kind] || 0) + 1
  const out = []
  const groups = new Map()
  for (const a of list || []) {
    if (count[a.kind] < GROUP_MIN) {
      out.push({ key: a.id, alert: a })
      continue
    }
    let g = groups.get(a.kind)
    if (!g) {
      g = { key: `g-${a.kind}`, kind: a.kind, items: [], unack: 0 }
      groups.set(a.kind, g)
      out.push(g)
    }
    g.items.push(a)
    if (needsAck(a)) g.unack++
  }
  for (const g of groups.values()) {
    const unit = g.items.every((a) => a.targetKind === 'AGV' || a.kind === STALLED) ? '대' : '건'
    g.label = `${ALERT_KIND_LABEL[g.kind] || g.kind} ${g.items.length}${unit}`
  }
  return out
}
