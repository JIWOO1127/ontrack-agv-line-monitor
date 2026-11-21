// 관제 근무 정리 보고서 집계 (T3-72). 경보·정지 권고 → 설비 → 차량 흐름 순. 순수 함수: 같은 입력이면 같은 결과.
// 입력은 실제 API 응답을 정규화한 모양(api/mappers.js)만 쓴다. 없는 값은 만들지 않고 status로 알린다.
//   status: 'ok' 집계함 · 'insufficient' 표본 부족 · 'none' 집계 없음(값·API 없음) · 'error' 조회 실패
// 시각: 모두 ms. 기간은 [from, to) (from 포함, to 제외). 날짜·시간대 경계는 KST(UTC+9, 서머타임 없음).

import { ALERT_KIND_LABEL } from '@/components/control/format'

export const KST_OFFSET_MS = 9 * 3600_000
export const HOUR = 3600_000
export const MIN_SAMPLE = 5 // 분위수·이상치를 말할 최소 건수
export const MAX_PERIOD_MS = 7 * 24 * HOUR // 브라우저 집계 한도 (서버 기간 API 전까지)
// 서버 보관 범위 (docs/api/alerts.md, docs/api/tracking.md)
export const RETENTION = {
  clearedAlerts: 50, // 해제 경보는 최근 50건
  taskAfterEndMs: 30 * 60_000, // 끝난 task는 30분
  equipEventsPerDevice: 20, // 설비별 상태 기록 최근 20개
}

export const isTime = (v) => typeof v === 'number' && Number.isFinite(v)
const pad = (n) => String(n).padStart(2, '0')

/* ───────── KST 시각 ───────── */
function kstDate(ms) {
  return new Date(ms + KST_OFFSET_MS) // UTC 필드 = KST 벽시계
}
/** ms → 'YYYY-MM-DD HH:mm' (KST) */
export function formatKst(ms) {
  if (!isTime(ms)) return '-'
  const d = kstDate(ms)
  return `${d.getUTCFullYear()}-${pad(d.getUTCMonth() + 1)}-${pad(d.getUTCDate())} ${pad(d.getUTCHours())}:${pad(d.getUTCMinutes())}`
}
/** ms → <input type=datetime-local> 값 'YYYY-MM-DDTHH:mm' (KST) */
export function toKstInput(ms) {
  return isTime(ms) ? formatKst(ms).replace(' ', 'T') : ''
}
/** 'YYYY-MM-DDTHH:mm' (KST로 읽음) → ms | null. 브라우저 시간대와 상관없다. */
export function parseKstInput(text) {
  const s = String(text ?? '').trim()
  const m = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})$/.exec(s)
  if (!m) return null
  const [y, mo, d, h, mi] = m.slice(1).map(Number)
  const ms = Date.UTC(y, mo - 1, d, h, mi) - KST_OFFSET_MS
  return toKstInput(ms) === s ? ms : null // 2월 30일·25시 같은 값은 거부
}
/** 그 시각이 든 KST 날짜의 0시 (ms) */
export function startOfKstDay(ms) {
  const d = kstDate(ms)
  return Date.UTC(d.getUTCFullYear(), d.getUTCMonth(), d.getUTCDate()) - KST_OFFSET_MS
}
/** 그 시각이 든 정시 (ms). KST는 UTC와 정수 시간 차이라 KST 정시와 같다 */
export const startOfHour = (ms) => Math.floor(ms / HOUR) * HOUR

/* ───────── 기간 ───────── */
// 교대 구간 (KST 시): 주간 08~16, 야간 16~24 (11/21 확정, docs/plan/T3-99.md)
export const SHIFTS = {
  'day-shift': { label: '오늘 주간조 08:00 ~ 16:00', fromHour: 8, toHour: 16 },
  'night-shift': { label: '오늘 야간조 16:00 ~ 24:00', fromHour: 16, toHour: 24 },
}

export const PERIOD_PRESETS = [
  { id: '1h', label: '최근 1시간' },
  { id: '8h', label: '최근 8시간' },
  { id: 'today', label: '오늘 (KST 0시부터)' },
  { id: 'custom', label: '직접 입력' },
]

/**
 * @param {{preset: string, from?: string, to?: string}} input from·to는 KST 'YYYY-MM-DDTHH:mm'
 * @param {number} now 기준 시각(ms)
 * @returns {{ok: true, from: number, to: number, label: string} | {ok: false, error: string}}
 */
export function resolvePeriod(input, now) {
  const preset = input?.preset ?? '1h'
  const shift = SHIFTS[preset]
  if (shift) {
    const day = startOfKstDay(now)
    const from = day + shift.fromHour * HOUR
    // 아직 끝나지 않은 조는 지금까지만 본다
    if (from >= now) return { ok: false, error: '이 조는 아직 시작하지 않았습니다.' }
    return { ok: true, from, to: Math.min(day + shift.toHour * HOUR, now), label: shift.label }
  }
  if (preset === '1h') return { ok: true, from: now - HOUR, to: now, label: '최근 1시간' }
  if (preset === '8h') return { ok: true, from: now - 8 * HOUR, to: now, label: '최근 8시간' }
  if (preset === 'today')
    return { ok: true, from: startOfKstDay(now), to: now, label: '오늘 (KST 0시부터)' }
  const from = parseKstInput(input?.from)
  const to = parseKstInput(input?.to)
  if (from == null || to == null)
    return { ok: false, error: '시작·끝 시각을 YYYY-MM-DD HH:mm 형식(KST)으로 넣어 주세요.' }
  if (from >= to) return { ok: false, error: '시작 시각이 끝 시각보다 앞이어야 합니다.' }
  if (to - from > MAX_PERIOD_MS) return { ok: false, error: '조회 기간은 최대 7일입니다.' }
  if (from >= now) return { ok: false, error: '시작 시각이 지금보다 뒤입니다.' }
  return { ok: true, from, to: Math.min(to, now), label: '직접 입력' }
}

/* ───────── 작은 도구 ───────── */
export const MIN = 60_000
export const inRange = (ts, p) => isTime(ts) && ts >= p.from && ts < p.to
export const round1 = (n) => Math.round(n * 10) / 10
const minTime = (list) => {
  const ts = list.filter(isTime)
  return ts.length ? Math.min(...ts) : null
}
export const statusOf = (n) => (n === 0 ? 'none' : n < MIN_SAMPLE ? 'insufficient' : 'ok')

/** 오름차순 정렬된 값에서 분위수 (선형 보간) */
export function quantile(sorted, q) {
  if (!sorted.length) return null
  const pos = (sorted.length - 1) * q
  const lo = Math.floor(pos)
  const hi = Math.ceil(pos)
  return sorted[lo] + (sorted[hi] - sorted[lo]) * (pos - lo)
}
/** 분포 요약: 건수·중앙값·p90·최소·최대 (값이 MIN_SAMPLE 미만이면 중앙값만) */
export function describe(values) {
  const s = values.filter((v) => Number.isFinite(v)).sort((a, b) => a - b)
  const n = s.length
  if (!n) return { n: 0, median: null, p90: null, min: null, max: null }
  return {
    n,
    median: round1(quantile(s, 0.5)),
    p90: n >= MIN_SAMPLE ? round1(quantile(s, 0.9)) : null,
    min: round1(s[0]),
    max: round1(s[n - 1]),
  }
}
/** 상자 그림용 다섯 수 요약 {min, q1, median, q3, max}. 표본이 MIN_SAMPLE 미만이면 null */
export function boxStats(values) {
  const s = values.filter((v) => Number.isFinite(v)).sort((a, b) => a - b)
  if (s.length < MIN_SAMPLE) return null
  return {
    min: round1(s[0]),
    q1: round1(quantile(s, 0.25)),
    median: round1(quantile(s, 0.5)),
    q3: round1(quantile(s, 0.75)),
    max: round1(s[s.length - 1]),
  }
}
/** IQR 위쪽 울타리(Q3 + 1.5·IQR). 표본이 적으면 null */
export function upperFence(values) {
  const s = values.filter((v) => Number.isFinite(v)).sort((a, b) => a - b)
  if (s.length < MIN_SAMPLE) return null
  const q1 = quantile(s, 0.25)
  const q3 = quantile(s, 0.75)
  return q3 + 1.5 * (q3 - q1)
}
const NICE = [1, 2, 5, 10, 15, 20, 30, 60, 120]
/** 히스토그램: 보기 좋은 폭(분)으로 8칸 안팎 */
export function histogram(values) {
  const s = values.filter((v) => Number.isFinite(v)).sort((a, b) => a - b)
  if (s.length < MIN_SAMPLE) return []
  const span = s[s.length - 1] - s[0]
  const width = NICE.find((w) => span / w <= 8) ?? NICE.at(-1)
  const start = Math.floor(s[0] / width) * width
  const bins = []
  for (let b = start; b <= s[s.length - 1]; b += width)
    bins.push({ from: b, to: b + width, count: 0 })
  for (const v of s) bins[Math.min(bins.length - 1, Math.floor((v - start) / width))].count += 1
  return bins
}
/** 항목별 건수 → [{key, count, pct, cumPct}] 많은 순(같으면 이름순), 위에서 limit개 */
export function pareto(counts, limit = 5) {
  const rows = Object.entries(counts).sort(
    (a, b) => b[1] - a[1] || String(a[0]).localeCompare(String(b[0])),
  )
  const total = rows.reduce((n, [, c]) => n + c, 0)
  let cum = 0
  return rows.slice(0, limit).map(([key, count]) => {
    cum += count
    return { key, count, pct: round1((count / total) * 100), cumPct: round1((cum / total) * 100) }
  })
}
export function tally(items, keyOf) {
  const out = {}
  for (const it of items) {
    const k = keyOf(it)
    if (k != null) out[k] = (out[k] || 0) + 1
  }
  return out
}
/** 시간대별 칸: 기간 안의 KST 정시마다 {hour: ms, count} */
export function hourlyBuckets(timestamps, p) {
  const start = startOfHour(p.from)
  const out = []
  for (let h = start; h < p.to; h += HOUR) out.push({ hour: h, count: 0 })
  for (const ts of timestamps) {
    if (!inRange(ts, p)) continue
    const i = Math.floor((startOfHour(ts) - start) / HOUR)
    if (out[i]) out[i].count += 1
  }
  return out
}

/* ───────── 경보·정지 권고 ───────── */
export const STANDING_MS = 30 * MIN // 이보다 오래 열려 있으면 '오래 열린 경보'
const keyOfAlert = (a) => `${a.kind ?? '미분류'}|${a.target ?? '-'}`

function alertSection(list, p, now) {
  const opened = list.filter((a) => inRange(a.openedAt, p))
  const hours = (p.to - p.from) / HOUR
  const ackSec = opened
    .filter((a) => isTime(a.ackedAt) && a.ackedAt >= a.openedAt)
    .map((a) => (a.ackedAt - a.openedAt) / 1000)
  const clearMin = opened
    .filter((a) => isTime(a.clearedAt) && a.clearedAt >= a.openedAt)
    .map((a) => (a.clearedAt - a.openedAt) / MIN)
  const hourly = hourlyBuckets(
    opened.map((a) => a.openedAt),
    p,
  )
  const peak = hourly.reduce((m, h) => (h.count > (m?.count ?? 0) ? h : m), null)
  const cleared = list.filter((a) => a.state === 'CLEARED')
  const oldestCleared = minTime(cleared.map((a) => a.openedAt))
  // 반복 경보(같은 종류·같은 대상) 상위 — ISA-18.2 'bad actor'
  const repeat = pareto(tally(opened, keyOfAlert)).map((r) => {
    const [kind, target] = r.key.split('|')
    return { ...r, kind, target }
  })
  // 지금도 열려 있는(해제 안 됨) 경보 중 30분 넘은 것 — 기간과 무관한 현재 값
  const standing = list
    .filter((a) => a.state !== 'CLEARED' && isTime(a.openedAt) && now - a.openedAt >= STANDING_MS)
    .sort((a, b) => a.openedAt - b.openedAt)
    .slice(0, 5)
    .map((a) => ({
      kind: a.kind,
      target: a.target,
      level: a.level,
      state: a.state,
      openMin: Math.round((now - a.openedAt) / MIN),
    }))
  return {
    status: opened.length === 0 ? 'none' : 'ok',
    count: opened.length,
    critical: opened.filter((a) => a.level === 'CRITICAL').length,
    perHour: hours > 0 ? round1(opened.length / hours) : null,
    hourly,
    // 차트용: 시간대별 위험/그 밖(주의·알림) 건수
    hourlyByLevel: hourly.map((h) => {
      const inHour = opened.filter((a) => startOfHour(a.openedAt) === h.hour)
      const critical = inHour.filter((a) => a.level === 'CRITICAL').length
      return { hour: h.hour, critical, other: inHour.length - critical }
    }),
    peak: peak && peak.count > 0 ? peak : null,
    repeat,
    top5Pct: repeat.length ? repeat.at(-1).cumPct : null,
    ackSec: describe(ackSec),
    clearMin: describe(clearMin),
    ackBox: boxStats(ackSec),
    clearBox: boxStats(clearMin),
    unackedNow: list.filter((a) => a.state === 'OPEN').length,
    ackedNow: list.filter((a) => a.state === 'ACKED').length, // 지금 확인했지만 해제 전
    standing,
    partial:
      cleared.length >= RETENTION.clearedAlerts && oldestCleared != null && oldestCleared > p.from,
  }
}

/* ───────── 설비 ───────── */
const DOWN_TYPES = new Set(['FAULT', 'DOWN'])
const COMM_TYPES = new Set(['COMM_LOST'])

export function equipmentSection(list, p, now) {
  const downMin = {}
  const intervals = {}
  const downCount = {}
  const commCount = {}
  let truncated = false
  for (const e of list) {
    const evs = (e.recentEvents || []).filter((x) => isTime(x.ts)).sort((a, b) => a.ts - b.ts)
    const oldest = evs[0]?.ts
    if (evs.length >= RETENTION.equipEventsPerDevice && oldest != null && oldest > p.from)
      truncated = true
    evs.forEach((ev, i) => {
      if (COMM_TYPES.has(ev.type) && inRange(ev.ts, p))
        commCount[e.equipId] = (commCount[e.equipId] || 0) + 1
      if (!DOWN_TYPES.has(ev.type)) return
      // 고장 구간 = 이 기록 ~ 다음 기록(없으면 지금). 기간 안에 든 부분만 센다
      const end = evs[i + 1]?.ts ?? now
      const from = Math.max(ev.ts, p.from)
      const to = Math.min(end, p.to)
      if (to > from) {
        downMin[e.equipId] = (downMin[e.equipId] || 0) + (to - from) / MIN
        ;(intervals[e.equipId] ||= []).push({ from, to })
      }
      if (inRange(ev.ts, p)) downCount[e.equipId] = (downCount[e.equipId] || 0) + 1
    })
  }
  const total = Object.values(downMin).reduce((a, b) => a + b, 0)
  const zoneOf = Object.fromEntries(list.map((e) => [e.equipId, e.zoneId]))
  const top = Object.entries(downMin)
    .sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0]))
    .slice(0, 5)
  let cum = 0
  return {
    status: total > 0 || Object.keys(commCount).length ? 'ok' : 'none',
    downTotalMin: round1(total),
    downEquip: Object.keys(downMin).length,
    downCount: Object.values(downCount).reduce((a, b) => a + b, 0),
    downTop: top.map(([equipId, m]) => {
      cum += m
      return {
        equipId,
        zoneId: zoneOf[equipId] ?? null,
        minutes: round1(m),
        count: downCount[equipId] || 0,
        pct: round1((m / total) * 100),
        cumPct: round1((cum / total) * 100),
      }
    }),
    commLost: Object.values(commCount).reduce((a, b) => a + b, 0),
    commTop: pareto(commCount, 3),
    // 차트용: 정지 시간 긴 순 상위 8대의 고장 구간 (기간으로 자른 ms)
    timeline: Object.entries(downMin)
      .sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0]))
      .slice(0, 8)
      .map(([equipId, m]) => ({
        equipId,
        zoneId: zoneOf[equipId] ?? null,
        minutes: round1(m),
        intervals: intervals[equipId],
      })),
    partial: truncated,
  }
}

/* ───────── 차량 흐름 ───────── */
export const attemptsOf = (v) =>
  (v.steps || []).flatMap((s) => (s.attempts || []).map((a) => ({ ...a, stepId: s.stepId })))

function flowSection(vehicles, p) {
  const done = vehicles.filter((v) => v.status === 'DONE' && inRange(v.finishedAt, p))
  const lead = done
    .filter((v) => isTime(v.createdAt) && v.finishedAt >= v.createdAt)
    .map((v) => ({ bodyNo: v.bodyNo, spec: v.spec, min: (v.finishedAt - v.createdAt) / MIN }))
  const mins = lead.map((x) => x.min)
  const fence = upperFence(mins)
  const outliers =
    fence == null
      ? []
      : lead
          .filter((x) => x.min > fence)
          .sort((a, b) => b.min - a.min)
          .slice(0, 5)
          .map((x) => ({ ...x, min: round1(x.min) }))

  // 공정별 머문 시간: 도착(없으면 시작) ~ 끝, 끝난 시각이 기간 안인 회차만
  const dwell = {}
  const rework = {}
  for (const v of vehicles) {
    for (const a of attemptsOf(v)) {
      const start = a.arrivedAt ?? a.startedAt
      if (inRange(a.endedAt, p) && isTime(start) && a.endedAt >= start)
        (dwell[a.stepId] ||= []).push((a.endedAt - start) / MIN)
      if (a.round > 1 && inRange(a.startedAt ?? a.arrivedAt, p))
        rework[a.stepId] = (rework[a.stepId] || 0) + 1
    }
  }
  const steps = Object.entries(dwell)
    .map(([stepId, vals]) => ({
      stepId,
      ...describe(vals),
      box: boxStats(vals),
      rework: rework[stepId] || 0,
    }))
    .sort((a, b) => b.median - a.median || a.stepId.localeCompare(b.stepId))
  const hours = (p.to - p.from) / HOUR
  return {
    status: statusOf(done.length),
    completed: done.length,
    perHour: hours > 0 && done.length ? round1(done.length / hours) : null,
    started: vehicles.filter((v) => inRange(v.createdAt, p)).length,
    wipNow: vehicles.filter((v) => v.status !== 'DONE').length, // 현재 값
    lead: describe(mins),
    leadBox: boxStats(mins),
    histogram: histogram(mins),
    fenceMin: fence == null ? null : round1(fence),
    outliers,
    steps: steps.slice(0, 6),
    reworkTotal: Object.values(rework).reduce((a, b) => a + b, 0),
  }
}

/* ───────── 보고서 ───────── */
export const SOURCE_LABEL = {
  alerts: '경보·권고 GET /api/recommendations',
  equipments: '설비 GET /api/equipments',
  vehicles: '차량 GET /api/vehicles',
}

const errorSection = (src) => ({ status: 'error', error: src?.error || '조회 실패' })

/**
 * @param {{fetchedAt: number, sources: Record<string, {ok: boolean, items?: object[], error?: string}>}} data
 *   api/report.js fetchReportSources 결과
 * @param {{from: number, to: number, label: string}} period resolvePeriod 결과
 */
export function buildReport(data, period) {
  const now = data.fetchedAt
  const src = data.sources || {}
  const items = (k) => (src[k]?.ok ? src[k].items || [] : null)
  const p = { from: period.from, to: period.to }

  const sections = {
    alerts: items('alerts') ? alertSection(items('alerts'), p, now) : errorSection(src.alerts),
    equipment: items('equipments')
      ? equipmentSection(items('equipments'), p, now)
      : errorSection(src.equipments),
    flow: items('vehicles') ? flowSection(items('vehicles'), p) : errorSection(src.vehicles),
  }

  // 데이터 최신 시각: 응답 안 사건 시각 중 조회 시각 이전의 가장 늦은 것
  const stamps = [
    ...(items('vehicles') || []).flatMap((v) => [v.createdAt, v.finishedAt]),
    ...(items('alerts') || []).map((a) => a.updatedAt),
    ...(items('equipments') || []).flatMap((e) => (e.recentEvents || []).map((x) => x.ts)),
  ].filter((t) => isTime(t) && t <= now)
  // 기록 시작: 기간 앞부분에 기록이 아예 없으면 알린다 (서버를 늦게 켰거나 다시 시작)
  const firstStamp = stamps.length ? Math.min(...stamps) : null

  const coverage = Object.keys(SOURCE_LABEL).map((k) => ({
    key: k,
    label: SOURCE_LABEL[k],
    ok: Boolean(src[k]?.ok),
    count: src[k]?.ok ? (src[k].items || []).length : null,
    error: src[k]?.ok ? null : (src[k]?.error ?? '조회하지 않음'),
  }))

  return {
    period: { ...p, label: period.label },
    generatedAt: now,
    latestDataAt: stamps.length ? Math.max(...stamps) : null,
    firstDataAt: firstStamp,
    coverage,
    sections,
    limits: limitsOf(sections, p, firstStamp),
    findings: findingsOf(sections),
  }
}

// 데이터 한계 (화면 접은 칸·내보내기 공통)
function limitsOf(s, p, firstStamp) {
  const out = [
    '시각은 KST, 기간은 시작 포함·끝 제외입니다. 서버 기간 조회 API가 없어, 지금 서버가 보관한 목록을 브라우저에서 기간으로 걸러 집계합니다.',
    "'지금' 표시 값(미확인 경보, 오래 열린 경보, 진행 중 차량)은 조회 시점 한 번의 값이며 기간 추세가 아닙니다.",
    'AGV 운송·재배정 기록은 조회 API가 없어 이 보고서에 넣지 않았습니다(운송 작업은 서버가 끝난 뒤 30분만 보관).',
    `중앙값·p90·이상치는 ${MIN_SAMPLE}건 이상일 때만 계산합니다. 이상치는 IQR 기준(Q3 + 1.5×IQR 초과)입니다.`,
  ]
  if (firstStamp != null && firstStamp > p.from + HOUR)
    out.push(
      `기록은 ${formatKst(firstStamp)}부터 있습니다. 그 앞 구간은 기록이 없어 시간당 값이 실제보다 낮게 보일 수 있습니다.`,
    )
  if (s.alerts.partial)
    out.push(
      '경보: 서버는 해제 경보를 최근 50건만 보관합니다. 기간 앞부분의 해제 경보가 빠졌을 수 있습니다.',
    )
  if (s.equipment.partial)
    out.push(
      '설비: 서버는 설비마다 최근 상태 기록 20개만 보관합니다. 기간 앞부분 고장 기록이 빠졌을 수 있습니다.',
    )
  return out
}

// 결정론적 관찰 (수치 근거만, 원인 단정 없음)
function findingsOf(s) {
  const out = []
  const al = s.alerts
  if (al.status === 'ok') {
    out.push(
      `경보 ${al.count}건(위험 ${al.critical}건), 시간당 ${al.perHour}건${al.peak ? `, 가장 많은 시간 ${formatKst(al.peak.hour).slice(11)}(${al.peak.count}건)` : ''}.`,
    )
    if (al.repeat[0] && al.repeat[0].count >= 2)
      out.push(
        `반복 경보 1위는 ${ALERT_KIND_LABEL[al.repeat[0].kind] ?? al.repeat[0].kind} · ${al.repeat[0].target} ${al.repeat[0].count}건(${al.repeat[0].pct}%).`,
      )
    if (al.ackSec.median != null)
      out.push(`확인까지 중앙값 ${al.ackSec.median}초(${al.ackSec.n}건).`)
  }
  if (al.status !== 'error' && (al.unackedNow > 0 || al.standing.length))
    out.push(`지금 미확인 ${al.unackedNow}건, 30분 넘게 열린 경보 ${al.standing.length}건.`)
  const eq = s.equipment
  if (eq.status === 'ok' && eq.downTop[0])
    out.push(
      `설비 고장 정지 합계 ${eq.downTotalMin}분(${eq.downEquip}대), 가장 긴 설비 ${eq.downTop[0].equipId} ${eq.downTop[0].minutes}분.`,
    )
  const fl = s.flow
  if (fl.status === 'ok' && fl.lead.median != null)
    out.push(
      `차량 리드타임 중앙값 ${fl.lead.median}분${fl.lead.p90 != null ? `(p90 ${fl.lead.p90}분)` : ''}, 이상치 ${fl.outliers.length}대.`,
    )
  if (fl.status !== 'error' && fl.steps[0])
    out.push(`머문 시간이 가장 긴 공정 ${fl.steps[0].stepId}(중앙값 ${fl.steps[0].median}분).`)
  return out
}

/* ───────── AI 해석에 보낼 요약 ───────── */
const isoKst = (ms) => (isTime(ms) ? `${toKstInput(ms)}:00+09:00` : null)
const hourRows = (rows) => rows.map((h) => ({ hour: formatKst(h.hour).slice(11), count: h.count }))
const errOnly = (sec) => (sec.status === 'error' ? { status: 'error' } : null)

/**
 * 서버 AI 해석에 보낼 요약 (docs/api/report-frontend.md 요청 B). 집계 수치·종류 이름·데이터 한계만 담는다.
 * 차체 번호·사번·설비/AGV ID(경보 대상 포함)·원시 기록은 넣지 않는다. 시각은 KST ISO.
 * @param {ReturnType<typeof buildReport>} report
 */
export function reportForAi(report) {
  const { alerts: al, equipment: eq, flow: fl } = report.sections
  return {
    report: 'ops', // 서버가 이 값으로 보고서 종류에 맞는 지시를 고른다 (비어 있어도 관제 근무 정리)
    period: {
      from: isoKst(report.period.from),
      to: isoKst(report.period.to),
      hours: round1((report.period.to - report.period.from) / HOUR),
    },
    alerts: errOnly(al) ?? {
      status: al.status,
      opened: al.count,
      critical: al.critical,
      per_hour: al.perHour,
      hourly: hourRows(al.hourly),
      repeat_top: al.repeat.map((r) => ({
        kind: ALERT_KIND_LABEL[r.kind] ?? r.kind,
        count: r.count,
        pct: r.pct,
      })),
      ack_sec: al.ackSec,
      clear_min: al.clearMin,
    },
    equipment: errOnly(eq) ?? {
      status: eq.status,
      down_total_min: eq.downTotalMin,
      down_equipment_count: eq.downEquip,
      down_events: eq.downCount,
      top_share_pct: eq.downTop[0]?.pct ?? null,
      comm_lost_events: eq.commLost,
    },
    vehicle_flow: errOnly(fl) ?? {
      status: fl.status,
      completed: fl.completed,
      lead_time_min: fl.lead,
      outlier_count: fl.outliers.length,
      step_dwell_min: fl.steps.map((x) => ({
        step: x.stepId,
        median: x.median,
        p90: x.p90,
        n: x.n,
      })),
      rework_total: fl.reworkTotal,
    },
    now_snapshot: {
      unacked_alerts: al.status === 'error' ? null : al.unackedNow,
      standing_alerts: al.status === 'error' ? null : al.standing.length,
      vehicles_in_progress: fl.status === 'error' ? null : fl.wipNow,
    },
    // findings는 설비 ID·경보 대상을 담으므로 보내지 않는다 (수치는 위에 다 있다)
    limits: report.limits,
  }
}
