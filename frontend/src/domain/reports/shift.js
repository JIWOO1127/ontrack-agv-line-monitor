// 교대 인수인계 보고서 집계 (다음 조가 지금 먼저 알아야 할 것). 순수 함수: 같은 입력이면 같은 결과.
// '현재 값'만 쓴다: 라인 안 차량, 열린 경보, 설비 상태, AGV 배터리, 키트 재고, 운송 작업.
// 기간은 '이번 교대 완료'와 '고장·정지 합계'에만 쓴다. 메모와 인수 확인은 화면에서만 쓰고 서버에 저장하지 않는다.
import { ALERT_KIND_LABEL, LEVEL_LABEL } from '@/components/control/format'
import { MIN, equipmentSection, inRange, isTime, round1, toKstInput } from '../report'
import { coverageOf, dedupeVehicles, itemsOf, reportHead, sheetRows, zoneTable } from './common'

export const SOURCES = ['vehicles', 'alerts', 'tasks', 'kitStocks', 'agvs', 'equipments', 'master']
export const SOURCE_LABEL = {
  vehicles: '차량 GET /api/vehicles',
  alerts: '경보·권고 GET /api/recommendations',
  tasks: '운송 작업 GET /api/tasks',
  kitStocks: '키트 재고 GET /api/kit-stocks',
  agvs: 'AGV GET /api/agvs',
  equipments: '설비 GET /api/equipments',
  master: '기준정보 GET /api/master-data (구역·AGV 배터리 기준·키트 이름)',
}
export const CROWDED_AT = 2 // 한 구역에 이만큼 이상 있으면 '대기 많음' (11/21 확정)
export const OPEN_BAR_MAX_MIN = 120 // 열린 시간 막대는 120분에서 끊는다
const FINISHED_TASK = new Set(['COMPLETED', 'FAILED', 'CANCELLED'])
const LEVEL_ORDER = { CRITICAL: 0, WARNING: 1, INFO: 2 }
const EQUIP_TEXT = { RUN: '가동', IDLE: '대기', STOP: '정지', DOWN: '고장' }

const ok = (extra = {}) => ({ status: 'ok', ...extra })
const failed = (src, key) => ({ status: 'error', error: src[key]?.error || '조회 실패' })

// 구역 묶음 (기준정보 zone_type). 기준정보가 없으면 차량이 있는 구역만 '구역' 한 묶음으로 보인다
const GROUPS = [
  { id: 'main', label: '메인 라인', has: (id, z) => id === 'IN' || z?.type === '컨베이어' },
  { id: 'buffer', label: '분기 버퍼', has: (id, z) => z?.type === '버퍼' },
  { id: 'cell', label: '셀', has: (id, z) => z?.type === '셀' },
  { id: 'inspect', label: '검사', has: (id, z) => z?.type === '검사' },
]

function bufferCapacity(master) {
  const row = sheetRows(master, 'settings').find((r) => String(r.item).includes('BF 버퍼 칸 수'))
  const n = Number(row?.value)
  return Number.isFinite(n) && n > 0 ? n : null
}

function lineSection(vehicles, equipments, master, zones) {
  const wip = vehicles.filter((v) => v.status !== 'DONE')
  const count = {}
  let unknown = 0
  for (const v of wip) {
    if (v.currentZone) count[v.currentZone] = (count[v.currentZone] || 0) + 1
    else unknown += 1
  }
  const eqState = {}
  for (const e of equipments || []) {
    if (!e.zoneId) continue
    const cur = eqState[e.zoneId]
    if (e.state === 'DOWN' || (e.state === 'STOP' && cur !== 'DOWN')) eqState[e.zoneId] = e.state
  }
  const cap = bufferCapacity(master)
  const hasMaster = Object.keys(zones).length > 0
  const ids = hasMaster
    ? Object.keys(zones).sort((a, b) => zones[a].seq - zones[b].seq)
    : Object.keys(count).sort()
  const cellOf = (id) => {
    const n = count[id] || 0
    const z = zones[id]
    const isBuffer = z?.type === '버퍼'
    let state = n === 0 ? 'empty' : 'ok'
    let text = n === 0 ? '비어 있음' : '정상'
    if (isBuffer && cap) {
      text = `${cap}칸 중 ${n}`
      if (n >= cap) {
        state = 'crowded'
        text = `${cap}칸 중 ${n} (만차)`
      }
    } else if (n >= CROWDED_AT) {
      state = 'crowded'
      text = '대기 많음'
    }
    if (eqState[id] === 'STOP') {
      state = 'stop'
      text = '정지'
    }
    if (eqState[id] === 'DOWN') {
      state = 'fault'
      text = '고장'
    }
    return { id, count: n, state, text }
  }
  const groups = hasMaster
    ? GROUPS.map((g) => ({
        id: g.id,
        label: g.label,
        cells: ids.filter((id) => g.has(id, zones[id])).map(cellOf),
      })).filter((g) => g.cells.length)
    : ids.length
      ? [{ id: 'all', label: '구역', cells: ids.map(cellOf) }]
      : []
  // 차량이 있는데 어느 묶음에도 없는 구역(예: OUT, 모르는 구역)
  const shown = new Set(groups.flatMap((g) => g.cells.map((c) => c.id)))
  const other = Object.keys(count)
    .filter((id) => !shown.has(id))
    .sort()
  if (other.length) groups.push({ id: 'other', label: '그 밖', cells: other.map(cellOf) })
  const faultZones = groups
    .flatMap((g) => g.cells)
    .filter((c) => c.state === 'fault')
    .map((c) => c.id)
  return ok({ total: wip.length, unknown, groups, faultZones })
}

function alertsSection(list, now) {
  const open = list
    .filter((a) => a.state !== 'CLEARED')
    .map((a) => ({
      level: a.level,
      levelLabel: LEVEL_LABEL[a.level] ?? a.level,
      kind: a.kind,
      kindLabel: ALERT_KIND_LABEL[a.kind] ?? a.kind,
      target: a.target ?? '-',
      state: a.state,
      acked: a.state === 'ACKED',
      openMin: isTime(a.openedAt) ? Math.max(0, Math.round((now - a.openedAt) / MIN)) : null,
    }))
    .sort(
      (a, b) =>
        (LEVEL_ORDER[a.level] ?? 3) - (LEVEL_ORDER[b.level] ?? 3) ||
        (b.openMin ?? -1) - (a.openMin ?? -1) ||
        String(a.target).localeCompare(String(b.target)),
    )
  return ok({
    open,
    count: open.length,
    critical: open.filter((a) => a.level === 'CRITICAL').length,
    warning: open.filter((a) => a.level !== 'CRITICAL').length,
    unacked: open.filter((a) => !a.acked).length,
  })
}

function agvSection(list, master) {
  const low = {}
  for (const r of sheetRows(master, 'agvs')) {
    const n = Number(r.battery_low_pct)
    if (Number.isFinite(n)) low[String(r.agv_id)] = n
  }
  const rows = list
    .map((a) => {
      const lowPct = low[a.agvId] ?? null
      const pct = Number.isFinite(a.batteryPct) ? a.batteryPct : null
      const below = pct != null && lowPct != null && pct < lowPct
      return {
        agvId: a.agvId,
        pct,
        lowPct,
        below,
        status: a.charging ? '충전 중' : below ? '기준 미만' : a.driving ? '운행 중' : '대기',
      }
    })
    .sort((a, b) => a.agvId.localeCompare(b.agvId))
  return ok({ rows, belowCount: rows.filter((r) => r.below && r.status !== '충전 중').length })
}

function kitSection(list, master) {
  const names = {}
  for (const r of sheetRows(master, 'kits'))
    names[String(r.kit_code)] = String(r.kit_name ?? r.kit_code)
  const policy = {}
  for (const r of sheetRows(master, 'inventory_policy')) policy[`${r.zone_id}|${r.kit_code}`] = r
  const rows = list
    .map((k) => {
      const pol = policy[`${k.zoneId}|${k.kitCode}`]
      const reorder = Number.isFinite(k.reorderPoint)
        ? k.reorderPoint
        : pol
          ? Number(pol.reorder_point)
          : NaN
      const max = Number.isFinite(k.maxQty) ? k.maxQty : Number(pol?.max_stock)
      return {
        zoneId: k.zoneId,
        kitCode: k.kitCode,
        label: `${k.zoneId} ${names[k.kitCode] ?? k.kitCode ?? ''}`.trim(),
        qty: Number.isFinite(k.qty) ? k.qty : null,
        max: Number.isFinite(max) ? max : null,
        reorder: Number.isFinite(reorder) ? reorder : null,
        soon: Number.isFinite(k.qty) && Number.isFinite(reorder) && k.qty <= reorder,
      }
    })
    .sort(
      (a, b) =>
        a.zoneId.localeCompare(b.zoneId) || String(a.kitCode).localeCompare(String(b.kitCode)),
    )
  return ok({ rows, soonCount: rows.filter((r) => r.soon).length })
}

function equipmentPart(list, p, now) {
  const counts = { RUN: 0, IDLE: 0, STOP: 0, DOWN: 0, OTHER: 0 }
  for (const e of list) counts[e.state in counts ? e.state : 'OTHER'] += 1
  const stopped = list
    .filter((e) => e.state === 'DOWN' || e.state === 'STOP')
    .map((e) => ({
      equipId: e.equipId,
      zoneId: e.zoneId,
      state: e.state,
      stateText: EQUIP_TEXT[e.state],
      since: isTime(e.stateSince) ? e.stateSince : (e.recentEvents?.find((x) => x.ts)?.ts ?? null),
    }))
    .map((e) => ({
      ...e,
      minutes: isTime(e.since) ? Math.max(0, Math.round((now - e.since) / MIN)) : null,
    }))
    .sort(
      (a, b) =>
        (a.state === 'DOWN' ? 0 : 1) - (b.state === 'DOWN' ? 0 : 1) ||
        (b.minutes ?? 0) - (a.minutes ?? 0) ||
        a.equipId.localeCompare(b.equipId),
    )
  const down = equipmentSection(list, p, now)
  return ok({
    total: list.length,
    counts,
    stopped,
    downTotalMin: down.downTotalMin,
    downEquip: down.downEquip,
    downCount: down.downCount,
  })
}

function taskSection(list) {
  const active = list.filter((t) => !FINISHED_TASK.has(t.status))
  return ok({
    active: active.length,
    blocked: active
      .filter((t) => t.status === 'BLOCKED')
      .map((t) => ({
        type: t.type,
        agvId: t.agvId,
        from: t.fromStation,
        to: t.toStation,
        cause: t.blockCause,
      })),
  })
}

/**
 * @param {{fetchedAt: number, sources: Record<string, {ok: boolean, items?: object[], error?: string}>}} data
 * @param {{from: number, to: number, label: string}} period 이번 교대
 */
export function buildShift(data, period) {
  const now = data.fetchedAt
  const src = data.sources || {}
  const p = { from: period.from, to: period.to }
  const coverage = coverageOf(src, SOURCE_LABEL)
  const master = itemsOf(src, 'master')
  const zones = zoneTable(master)
  const vehiclesRaw = itemsOf(src, 'vehicles')
  const vehicles = vehiclesRaw ? dedupeVehicles(vehiclesRaw) : null
  const alerts = itemsOf(src, 'alerts')
  const tasks = itemsOf(src, 'tasks')
  const kits = itemsOf(src, 'kitStocks')
  const agvs = itemsOf(src, 'agvs')
  const equipments = itemsOf(src, 'equipments')

  const sections = {
    line: vehicles ? lineSection(vehicles, equipments, master, zones) : failed(src, 'vehicles'),
    alerts: alerts ? alertsSection(alerts, now) : failed(src, 'alerts'),
    agvs: agvs ? agvSection(agvs, master) : failed(src, 'agvs'),
    kits: kits ? kitSection(kits, master) : failed(src, 'kitStocks'),
    equipment: equipments ? equipmentPart(equipments, p, now) : failed(src, 'equipments'),
    tasks: tasks ? taskSection(tasks) : failed(src, 'tasks'),
  }
  const doneThisShift = vehicles
    ? vehicles.filter((v) => v.status === 'DONE' && inRange(v.finishedAt, p)).length
    : null

  const stamps = [
    ...(vehicles || []).flatMap((v) => [v.createdAt, v.finishedAt]),
    ...(alerts || []).map((a) => a.updatedAt),
  ]
  const allFailed = Object.values(sections).every((s) => s.status === 'error')
  const report = {
    ...reportHead({ period, now, stamps }),
    type: 'shift',
    coverage,
    status: allFailed ? 'error' : 'ok',
    error: allFailed ? '조회한 원천이 모두 실패했습니다.' : null,
    sections,
    kpi: {
      doneThisShift,
      wip: sections.line.total ?? null,
      alertsOpen: sections.alerts.count ?? null,
      alertsCritical: sections.alerts.critical ?? null,
      alertsWarning: sections.alerts.warning ?? null,
      alertsUnacked: sections.alerts.unacked ?? null,
      downTotalMin: sections.equipment.downTotalMin ?? null,
      downEquip: sections.equipment.downEquip ?? null,
      downCount: sections.equipment.downCount ?? null,
      kitSoon: sections.kits.soonCount ?? null,
    },
    limits: limitsOf(),
  }
  report.suggestions = suggestionsOf(sections)
  report.checklist = checklistOf(sections)
  report.findings = findingsOf(report)
  return report
}

function limitsOf() {
  return [
    '시각은 KST. 이 보고서는 조회한 순간의 현재 값입니다(기간 추세가 아닙니다). 기간은 이번 교대 완료 대수와 고장·정지 합계에만 씁니다.',
    "경보는 해제되지 않은 것만 '열린 경보'입니다. 끝난 운송 작업은 서버가 30분만 보관하고, AGV 배터리는 현재 값만 있어 추이를 보여 주지 않습니다.",
    `'대기 많음'은 한 구역에 ${CROWDED_AT}대 이상 있을 때입니다. 부족 임박은 키트 재고가 재주문점 이하일 때입니다.`,
    '설비 고장·정지 합계는 서버가 설비마다 최근 상태 기록 20개만 보관해 기간 앞부분이 빠졌을 수 있습니다.',
    '메모와 인수 확인은 이 화면과 내려받는 문서·PDF에만 들어가고 서버에 저장하지 않습니다(저장소가 생기면 바꿉니다).',
  ]
}

// 메모에 눌러 넣는 제안 (사실만, 원인 단정 없음)
function suggestionsOf(s) {
  const out = []
  for (const a of s.alerts.open || [])
    if (a.level === 'CRITICAL') out.push(`${a.kindLabel} ${a.target} 계속`)
  for (const a of s.alerts.open || [])
    if (a.level !== 'CRITICAL' && !a.acked) out.push(`${a.kindLabel} ${a.target} 확인 필요`)
  for (const e of s.equipment.stopped || [])
    if (e.state === 'DOWN') out.push(`${e.equipId} 고장 계속`)
  for (const g of s.agvs.rows || []) if (g.below) out.push(`${g.agvId} 배터리 ${g.pct}%`)
  for (const k of s.kits.rows || []) if (k.soon) out.push(`${k.kitCode ?? k.zoneId} 재고 ${k.qty}`)
  return [...new Set(out)].slice(0, 6)
}

// 받는 조가 하나씩 확인할 목록 (있는 것만)
function checklistOf(s) {
  const out = []
  if (s.alerts.count)
    out.push(
      `열린 경보 ${s.alerts.count}건을 읽었다${s.alerts.unacked ? ` (확인 안 한 ${s.alerts.unacked}건 포함)` : ''}`,
    )
  if (s.line.status === 'ok')
    out.push(
      `라인 안 차량 ${s.line.total}대${s.line.faultZones.length ? `와 고장 공정(${s.line.faultZones.join(', ')})` : ''}을 확인했다`,
    )
  const low = (s.agvs.rows || []).filter((g) => g.below)
  if (low.length)
    out.push(`배터리가 기준 미만인 ${low.map((g) => g.agvId).join(', ')} 충전을 확인했다`)
  for (const k of (s.kits.rows || []).filter((r) => r.soon))
    out.push(`${k.kitCode ?? k.zoneId} 키트 재고 ${k.qty}를 확인했다`)
  out.push('위 메모를 읽었다')
  return out
}

function findingsOf(r) {
  const out = []
  const k = r.kpi
  if (k.doneThisShift != null)
    out.push(`이번 교대 완료 ${k.doneThisShift}대, 지금 라인 안 ${k.wip ?? '-'}대.`)
  if (k.alertsOpen)
    out.push(
      `열린 경보 ${k.alertsOpen}건(위험 ${k.alertsCritical}, 확인 안 한 것 ${k.alertsUnacked}).`,
    )
  if (k.downTotalMin)
    out.push(`고장·정지 합계 ${k.downTotalMin}분(설비 ${k.downEquip}대, ${k.downCount}회).`)
  if (k.kitSoon) out.push(`키트 재고가 재주문점 이하인 곳 ${k.kitSoon}건.`)
  return out
}

/** AI 해석에 보낼 요약: 집계 수치만 (설비·AGV ID, 차체 번호, 사번 제외) */
export function shiftForAi(r) {
  if (r.status === 'error') return { report: 'shift', status: 'error', limits: r.limits }
  const s = r.sections
  return {
    report: 'shift',
    period: {
      from: `${toKstInput(r.period.from)}:00+09:00`,
      to: `${toKstInput(r.period.to)}:00+09:00`,
      hours: round1((r.period.to - r.period.from) / 3600_000),
    },
    status: r.status,
    completed_this_shift: r.kpi.doneThisShift,
    vehicles_in_line_now: r.kpi.wip,
    line_cells: (s.line.groups || []).flatMap((g) =>
      g.cells
        .filter((c) => c.count > 0 || c.state === 'fault')
        .map((c) => ({ zone: c.id, vehicles: c.count, state: c.text })),
    ),
    open_alerts:
      s.alerts.status === 'ok'
        ? {
            total: s.alerts.count,
            critical: s.alerts.critical,
            warning: s.alerts.warning,
            unacked: s.alerts.unacked,
            kinds: s.alerts.open.map((a) => ({
              kind: a.kindLabel,
              level: a.levelLabel,
              open_min: a.openMin,
            })),
          }
        : null,
    equipment:
      s.equipment.status === 'ok'
        ? {
            counts: s.equipment.counts,
            down_total_min: s.equipment.downTotalMin,
            stopped: s.equipment.stopped.length,
          }
        : null,
    agv_battery_below_threshold: s.agvs.status === 'ok' ? s.agvs.belowCount : null,
    agv_count: s.agvs.status === 'ok' ? s.agvs.rows.length : null,
    kit_stock_low:
      s.kits.status === 'ok'
        ? s.kits.rows
            .filter((x) => x.soon)
            .map((x) => ({ zone: x.zoneId, qty: x.qty, reorder_point: x.reorder }))
        : null,
    transport_tasks_active: s.tasks.status === 'ok' ? s.tasks.active : null,
    limits: r.limits,
  }
}
