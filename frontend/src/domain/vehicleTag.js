// 차량 품질 이력 태그 (T3-102). 차체 한 대 → 한 장짜리 태그에 찍을 값. 순수 함수.
// 공정 줄은 이력카드(vehicleExport.js)의 값을 그대로 쓰고, 운반(AGV) 줄은 FMS 운송 작업에서 끼워 넣는다.
//   IN → M1~M5 → BF → 운반(BF→셀) → 셀 → 운반(셀→Q1) → Q1
// 값이 없으면 '—'. 시각은 한국 시간.
import { vehicleRecord, duration, ymdhms } from './vehicleExport'

const DASH = '—'
const LAST_STEP = 'Q1' // 태그는 Q1까지만 적는다 (Q1 뒤 공정은 넣지 않음)
const isNum = (v) => typeof v === 'number' && Number.isFinite(v)
const or = (v) => (v === null || v === undefined || v === '' ? DASH : v)
const clock = (ms) => (isNum(ms) ? ymdhms(ms).slice(11) : DASH) // 'HH:mm:ss'
const monthDay = (s) => (s === DASH ? s : s.slice(5)) // 'YYYY-MM-DD HH:mm:ss' → 'MM-DD HH:mm:ss'
const stayOf = (a, b) =>
  isNum(a) && isNum(b) && b >= a ? duration(Math.round((b - a) / 1000)) : DASH

// 운반 구간 이름: 1구간 BF→셀, 2구간 셀→Q1 (셀은 사양에 따라 S1~S4)
const legName = (leg, cell) => (leg === 1 ? `BF→${cell}` : `${cell}→Q1`)
// 작업/기준(초): '118/124'. 작업 시간만 있으면 그것만, 없으면 —
const workText = (work, std) =>
  isNum(work) ? (isNum(std) ? `${work}/${std}` : String(work)) : DASH
const TASK_NOTE = { CANCELLED: '취소', FAILED: '실패', BLOCKED: '막힘' }
const CLOSED_BAD = new Set(['CANCELLED', 'FAILED'])

const isCell = (layout, stepId) =>
  layout?.zoneById?.[stepId]?.zoneType === '셀' || /^S\d+$/.test(String(stepId))

// task 의 구간: 서버는 leg 를 주고, 가짜 모드는 null 이라 출발 스테이션이 BF 인지로 정한다
const legOf = (t) => t.leg ?? (/BF/i.test(t.fromStation || '') ? 1 : 2)

// 같은 구간 task 가 여럿이면: 완료 > 진행 중 > 취소·실패, 같으면 늦게 바뀐 것
function pickTask(tasks, bodyNo, leg) {
  const rank = (t) => (t.status === 'COMPLETED' ? 0 : CLOSED_BAD.has(t.status) ? 2 : 1)
  return (tasks || [])
    .filter((t) => t && t.type === 'BODY_TRANSFER' && t.bodyNo === bodyNo && legOf(t) === leg)
    .sort((a, b) => rank(a) - rank(b) || (b.updatedAt ?? 0) - (a.updatedAt ?? 0))[0]
}

function stepRow(r) {
  const inMs = r.arrivedAt ?? r.startedAt
  return {
    kind: 'step',
    stepId: r.stepId,
    name: r.name || r.stepId,
    task: r.task || '',
    round: r.round ?? null,
    inAt: clock(inMs),
    outAt: clock(r.endedAt),
    stay: stayOf(inMs, r.endedAt),
    work: workText(r.workSec, r.stdSec),
    result: r.result === 'OK' || r.result === 'NG' ? r.result : '', // 판정 안 한 공정은 빈 값
    note: r.note || '',
  }
}

function transportRow(leg, t, cell) {
  const start = t?.assignment?.assignedAt ?? null
  const end = t?.status === 'COMPLETED' ? t.updatedAt : null
  return {
    kind: 'transport',
    leg,
    name: legName(leg, cell),
    agvId: or(t?.assignment?.agvId ?? t?.agvId),
    inAt: clock(start),
    outAt: clock(end),
    stay: stayOf(start, end),
    work: DASH,
    result: '',
    note: !t ? '' : TASK_NOTE[t.status] || (t.status === 'COMPLETED' ? '' : '운반 중'),
  }
}

/**
 * @param {object} vehicle 차량(공정 이력 포함, mapVehicle 결과)
 * @param {object} layout 기준정보 배치 (공정 이름·기준 시간·셀 구분)
 * @param {object[]} tasks FMS 운송 작업 목록 (mapTask 결과). 다른 차체·키트 공급은 걸러낸다
 * @param {number} now 출력 시각(ms)
 */
export function vehicleTag(vehicle, layout, tasks, now = Date.now()) {
  const { head, rows } = vehicleRecord(vehicle, layout)
  const h = Object.fromEntries(head)
  const bodyNo = vehicle?.bodyNo ?? ''

  const verdictText = h['최종 판정'] || DASH
  const verdict = {
    text: verdictText,
    tone: verdictText.startsWith('불합격') ? 'fail' : verdictText === '합격' ? 'pass' : 'pending',
  }

  // 공정 줄 (Q1까지)
  let steps = rows
  const lastQ = rows.map((r) => r.stepId).lastIndexOf(LAST_STEP)
  if (lastQ >= 0) steps = rows.slice(0, lastQ + 1)
  const out = steps.map(stepRow)

  // 운반 줄 끼우기: 1구간은 BF 뒤, 2구간은 셀 뒤. 닻이 없으면 Q1 앞(없으면 맨 끝)
  const lastIdx = (pred) => out.map(pred).lastIndexOf(true)
  const cellRow = out.find((r) => r.kind === 'step' && isCell(layout, r.stepId))
  const hasCell = Boolean(cellRow)
  const cell = cellRow?.stepId || '셀'
  const firstQ = out.findIndex((r) => r.stepId === LAST_STEP)
  const fallback = firstQ >= 0 ? firstQ - 1 : out.length - 1
  const t1 = pickTask(tasks, bodyNo, 1)
  const t2 = pickTask(tasks, bodyNo, 2)
  const after1 = lastIdx((r) => r.stepId === 'BF')
  const afterCell = lastIdx((r) => r.kind === 'step' && isCell(layout, r.stepId))
  const inserts = [{ at: after1 >= 0 ? after1 : fallback, row: transportRow(1, t1, cell) }]
  if (hasCell || t2)
    inserts.push({ at: afterCell >= 0 ? afterCell : fallback, row: transportRow(2, t2, cell) })
  // 뒤에서부터 끼우면 앞쪽 위치가 밀리지 않는다 (같은 위치면 1구간이 먼저 오도록 stable 정렬)
  inserts
    .map((x, i) => ({ ...x, i }))
    .sort((a, b) => b.at - a.at || b.i - a.i)
    .forEach((x) => out.splice(x.at + 1, 0, x.row))

  return {
    bodyNo,
    spec: or(h['사양']),
    planId: or(h['계획 ID']),
    planSeq: or(h['계획 순번(서열)']),
    verdict,
    createdAt: monthDay(or(h['투입'])),
    finishedAt: monthDay(or(h['출고'])),
    leadTime: or(h['리드타임']),
    rework: or(h['재작업']),
    rows: bodyNo ? out : [],
    printedAt: ymdhms(now).slice(5, 16), // 'MM-DD HH:mm'
  }
}
