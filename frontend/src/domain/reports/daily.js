// 일일 실적 보고서 집계 (계획 대비 얼마나 끝냈나). 순수 함수: 같은 입력이면 같은 결과.
// 원천: 차량(완료·투입 시각, 재작업) + 투입 계획 목록(GET /api/plans의 total) + 기준정보(사양 이름).
// 사양·시간대별 계획 수량 API는 없다 → 계획선은 '기간 안에 발행된 계획 총량 ÷ 기간 길이'다(한계에 적는다).
import {
  HOUR,
  MIN,
  MIN_SAMPLE,
  boxStats,
  describe,
  histogram,
  inRange,
  isTime,
  round1,
  statusOf,
  toKstInput,
  upperFence,
} from '../report'
import {
  bucketIndex,
  bucketsOf,
  coverageOf,
  dedupeVehicles,
  itemsOf,
  reportHead,
  reworkCountOf,
  sheetRows,
} from './common'

export const SOURCES = ['vehicles', 'plans', 'master']
export const SOURCE_LABEL = {
  vehicles: '차량 GET /api/vehicles',
  plans: '투입 계획 GET /api/plans',
  master: '기준정보 GET /api/master-data (사양 이름)',
}

/** 사양 이름: 기준정보 사양 시트 → 없으면 코드 그대로 */
function specNames(master) {
  const out = {}
  for (const r of sheetRows(master, 'specs'))
    out[String(r.spec_code)] = String(r.spec_name ?? r.spec_code)
  return out
}

/**
 * @param {{fetchedAt: number, sources: Record<string, {ok: boolean, items?: object[], error?: string}>}} data
 * @param {{from: number, to: number, label: string}} period
 */
export function buildDaily(data, period) {
  const now = data.fetchedAt
  const src = data.sources || {}
  const p = { from: period.from, to: period.to }
  const coverage = coverageOf(src, SOURCE_LABEL)
  const vehiclesRaw = itemsOf(src, 'vehicles')
  const plansRaw = itemsOf(src, 'plans')
  const master = itemsOf(src, 'master')
  const base = { type: 'daily', coverage, ...reportHead({ period, now, stamps: [] }) }

  if (!vehiclesRaw)
    return {
      ...base,
      status: 'error',
      error: src.vehicles?.error || '조회 실패',
      limits: limitsOf({ plan: null, plansOk: Boolean(plansRaw) }),
      findings: [],
    }

  const vehicles = dedupeVehicles(vehiclesRaw)
  const names = specNames(master)
  const specName = (code) => names[code] ?? code ?? '사양 없음'
  const done = vehicles.filter((v) => v.status === 'DONE' && inRange(v.finishedAt, p))
  const started = vehicles.filter((v) => inRange(v.createdAt, p))
  const wipNow = vehicles.filter((v) => v.status !== 'DONE').length // 조회 시점 값
  const hours = (p.to - p.from) / HOUR

  // 계획: 기간 안에 발행된 계획의 total 합
  const plans = (plansRaw || []).filter((x) => x.status === 'RELEASED' && inRange(x.releasedAt, p))
  const planTotal = plansRaw && plans.length ? plans.reduce((n, x) => n + (x.total || 0), 0) : null
  const planIds = plans.map((x) => x.planId)

  // 시간대별 완료·누적·계획선
  const b = bucketsOf(p)
  const counts = b.items.map(() => 0)
  for (const v of done) {
    const i = bucketIndex(b, v.finishedAt)
    if (i >= 0) counts[i] += 1
  }
  let cum = 0
  const rows = b.items.map((it, i) => {
    cum += counts[i]
    const planCum =
      planTotal == null
        ? null
        : round1(planTotal * Math.min(1, Math.max(0, (it.to - p.from) / (p.to - p.from))))
    return {
      from: it.from,
      label: it.label,
      done: counts[i],
      cumDone: cum,
      planCum,
      diff: planCum == null ? null : round1(cum - planCum),
    }
  })
  const planPerBucket = planTotal == null ? null : round1((planTotal * b.widthMs) / (p.to - p.from))

  // 리드타임 (투입 → 완료)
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
          .sort((a, c) => c.min - a.min || a.bodyNo.localeCompare(c.bodyNo))
          .slice(0, 5)
          .map((x) => ({ ...x, specLabel: specName(x.spec), min: round1(x.min) }))

  // 재작업
  const reworked = done.filter((v) => reworkCountOf(v) > 0)
  const reworkTotal = done.reduce((n, v) => n + reworkCountOf(v), 0)

  // 사양별 완료
  const bySpec = {}
  for (const v of done) bySpec[v.spec ?? ''] = (bySpec[v.spec ?? ''] || 0) + 1
  const specRows = Object.entries(bySpec)
    .sort((a, c) => c[1] - a[1] || a[0].localeCompare(c[0]))
    .map(([code, count]) => ({
      code: code || null,
      label: specName(code || null),
      count,
      pct: round1((count / done.length) * 100),
    }))

  const stamps = vehicles.flatMap((v) => [v.createdAt, v.finishedAt])
  const report = {
    ...base,
    ...reportHead({ period, now, stamps }),
    type: 'daily',
    coverage,
    status: statusOf(done.length),
    vehicleCount: vehicles.length,
    plan: { total: planTotal, ids: planIds, ok: Boolean(plansRaw), perBucket: planPerBucket },
    kpi: {
      done: done.length,
      wipNow,
      planPct: planTotal ? round1((done.length / planTotal) * 100) : null,
      perHour: hours > 0 && done.length ? round1(done.length / hours) : null,
      planPerHour: planTotal != null && hours > 0 ? round1(planTotal / hours) : null,
      lead: describe(mins),
      reworkVehicles: reworked.length,
      reworkTotal,
      reworkPct: done.length ? round1((reworked.length / done.length) * 100) : null,
    },
    funnel: { plan: planTotal, started: started.length, done: done.length, wipNow },
    hourly: rows,
    bucketHours: b.widthMs / HOUR,
    leadBox: boxStats(mins),
    histogram: histogram(mins),
    fenceMin: fence == null ? null : round1(fence),
    outliers,
    specs: specRows,
    limits: limitsOf({ plan: planTotal, plansOk: Boolean(plansRaw) }),
  }
  report.findings = findingsOf(report)
  return report
}

function limitsOf({ plan, plansOk }) {
  const out = [
    '시각은 KST, 기간은 시작 포함·끝 제외입니다. 서버 기간 조회 API가 없어, 지금 서버가 보관한 차량 목록을 브라우저에서 기간으로 걸러 집계합니다.',
    "완료 = 완료 시각이 기간 안인 차량, 투입 = 등록 시각이 기간 안인 차량입니다. '지금 진행 중'은 조회 시점 한 번의 값입니다.",
    `리드타임 분위수·이상치는 ${MIN_SAMPLE}건 이상일 때만 계산합니다. 이상치는 IQR 기준(Q3 + 1.5×IQR 초과)입니다.`,
  ]
  if (!plansOk) out.push('투입 계획 목록을 받지 못해 계획 대비 수치와 계획선을 뺐습니다.')
  else if (plan == null)
    out.push('기간 안에 발행된 투입 계획이 없어 계획 대비 수치와 계획선을 뺐습니다.')
  else
    out.push(
      '사양·시간대별 계획 수량을 주는 API가 없어, 계획선은 기간 안에 발행된 계획 총량을 기간 길이로 나눠 일정하게 편 값입니다. 계획이 시간대마다 다르면 실제 계획과 다릅니다.',
    )
  return out
}

function findingsOf(r) {
  const out = []
  const k = r.kpi
  if (r.status === 'none' && !r.vehicleCount) return out
  out.push(
    `완료 ${k.done}대${k.perHour != null ? `, 시간당 ${k.perHour}대` : ''}, 지금 진행 중 ${k.wipNow}대.`,
  )
  if (k.planPct != null)
    out.push(
      `계획 ${r.plan.total}대 대비 ${k.planPct}%(${k.done - r.plan.total >= 0 ? '+' : ''}${round1(k.done - r.plan.total)}대).`,
    )
  if (k.lead.median != null)
    out.push(
      `리드타임 중앙값 ${k.lead.median}분${k.lead.p90 != null ? `(p90 ${k.lead.p90}분)` : ''}.`,
    )
  if (k.reworkVehicles)
    out.push(`재작업 ${k.reworkTotal}회, ${k.reworkVehicles}대(완료의 ${k.reworkPct}%).`)
  const low = r.hourly.filter((h) => h.done === Math.min(...r.hourly.map((x) => x.done)))
  if (r.hourly.length > 1 && k.done > 0 && low.length === 1)
    out.push(`완료가 가장 적은 시간대는 ${low[0].label}(${low[0].done}대)입니다.`)
  return out
}

/** AI 해석에 보낼 요약: 집계 수치만 (차체 번호·사번 제외) */
export function dailyForAi(r) {
  if (r.status === 'error') return { report: 'daily', status: 'error', limits: r.limits }
  return {
    report: 'daily',
    period: {
      from: `${toKstInput(r.period.from)}:00+09:00`,
      to: `${toKstInput(r.period.to)}:00+09:00`,
      hours: round1((r.period.to - r.period.from) / HOUR),
    },
    status: r.status,
    completed: r.kpi.done,
    in_progress_now: r.kpi.wipNow,
    started: r.funnel.started,
    plan_total: r.plan.total,
    plan_pct: r.kpi.planPct,
    per_hour: r.kpi.perHour,
    plan_per_hour: r.kpi.planPerHour,
    lead_time_min: r.kpi.lead,
    outlier_count: r.outliers.length,
    rework: { vehicles: r.kpi.reworkVehicles, total: r.kpi.reworkTotal, pct: r.kpi.reworkPct },
    hourly_done: r.hourly.map((h) => ({ hour: h.label, done: h.done })),
    by_spec: r.specs.map((s) => ({ spec: s.label, count: s.count, pct: s.pct })),
    limits: r.limits,
  }
}
