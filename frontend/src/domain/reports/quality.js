// 공정 품질 보고서 집계 (어느 판정 공정에서 무슨 NG가, 언제, 어느 사양에서 나왔나). 순수 함수.
// 원천: 차량(공정 회차의 판정 result·ng_code·round, 재작업 횟수) + 기준정보(NG 사유 이름, 사양 이름).
//   판정 = result가 OK/NG인 회차(종료 시각이 기간 안). 1차 합격 = 재작업이 0번인 완료 차량.
//   NG 사유 순서 = 같은 차량의 round 순 ng_code. 불량의 물리적 원인은 데이터에 없다.
import {
  HOUR,
  MIN,
  MIN_SAMPLE,
  describe,
  inRange,
  isTime,
  pareto,
  round1,
  statusOf,
  tally,
  toKstInput,
} from '../report'
import {
  attemptsOfVehicle,
  bucketIndex,
  bucketsOf,
  byZoneOrder,
  coverageOf,
  dedupeVehicles,
  itemsOf,
  ngCodeNames,
  reportHead,
  reworkCountOf,
  sheetRows,
  zoneLabel,
  zoneTable,
} from './common'

export const FEW_JUDGMENTS = 20 // 판정이 이보다 적은 공정의 NG율은 흔들린다(연한 막대로 표시)
export const SOURCES = ['vehicles', 'master']
export const SOURCE_LABEL = {
  vehicles: '차량 GET /api/vehicles (공정 판정·NG 사유·재작업)',
  master: '기준정보 GET /api/master-data (NG 사유·사양 이름)',
}
const NO_CODE = '코드 없음'
const TOP_CODES = 5

const judgeTime = (a) => a.endedAt ?? a.startedAt ?? a.arrivedAt
const isJudged = (a) => a.result === 'OK' || a.result === 'NG'

/**
 * @param {{fetchedAt: number, sources: Record<string, {ok: boolean, items?: object[], error?: string}>}} data
 * @param {{from: number, to: number, label: string}} period
 */
export function buildQuality(data, period) {
  const now = data.fetchedAt
  const src = data.sources || {}
  const p = { from: period.from, to: period.to }
  const coverage = coverageOf(src, SOURCE_LABEL)
  const vehiclesRaw = itemsOf(src, 'vehicles')
  const master = itemsOf(src, 'master')
  const base = { type: 'quality', coverage, ...reportHead({ period, now, stamps: [] }) }

  if (!vehiclesRaw)
    return {
      ...base,
      status: 'error',
      error: src.vehicles?.error || '조회 실패',
      limits: limitsOf(),
      findings: [],
    }

  const vehicles = dedupeVehicles(vehiclesRaw)
  const zones = zoneTable(master)
  const codeNames = ngCodeNames(master)
  const specNames = {}
  for (const r of sheetRows(master, 'specs'))
    specNames[String(r.spec_code)] = String(r.spec_name ?? r.spec_code)
  const codeName = (c) => codeNames[c] ?? (c === NO_CODE ? '사유 기록 없음' : c)
  const specName = (c) => specNames[c] ?? c ?? '사양 없음'

  const done = vehicles.filter((v) => v.status === 'DONE' && inRange(v.finishedAt, p))
  const clean = done.filter((v) => reworkCountOf(v) === 0)
  const reworked = done.filter((v) => reworkCountOf(v) > 0)

  // 판정 기록 (기간 안, 종료 시각 기준)
  const judged = []
  for (const v of vehicles)
    for (const a of attemptsOfVehicle(v))
      if (isJudged(a) && inRange(judgeTime(a), p)) judged.push({ ...a, at: judgeTime(a) })
  const ngs = judged.filter((a) => a.result === 'NG')

  // 공정별 NG율
  const byStep = {}
  for (const a of judged) {
    const s = (byStep[a.stepId] ||= { stepId: a.stepId, n: 0, ng: 0 })
    s.n += 1
    if (a.result === 'NG') s.ng += 1
  }
  const order = byZoneOrder(zones)
  const stepRows = Object.values(byStep)
    .map((s) => ({
      id: s.stepId,
      label: zoneLabel(zones, s.stepId),
      name: zones[s.stepId]?.name ?? null,
      n: s.n,
      ng: s.ng,
      pct: round1((s.ng / s.n) * 100),
      few: s.n < FEW_JUDGMENTS,
    }))
    .sort((a, b) => b.pct - a.pct || b.n - a.n || order(a.id, b.id))

  // 파레토: NG 사유
  const codeCounts = tally(ngs, (a) => a.ngCode || NO_CODE)
  const topRows = pareto(codeCounts, TOP_CODES).map((r) => ({
    ...r,
    code: r.key,
    label: codeName(r.key),
  }))
  const top3Pct = topRows.length ? topRows[Math.min(2, topRows.length - 1)].cumPct : null

  // 시간대별 NG
  const b = bucketsOf(p)
  const hourly = b.items.map((it) => ({ from: it.from, label: it.label, ng: 0 }))
  for (const a of ngs) {
    const i = bucketIndex(b, a.at)
    if (i >= 0) hourly[i].ng += 1
  }
  const avgNg = hourly.length ? round1(ngs.length / hourly.length) : null

  // 재작업 분포 (재작업 없는 차량은 뺀다)
  const reworkDist = Object.entries(tally(reworked, (v) => reworkCountOf(v)))
    .map(([times, vehiclesN]) => ({ times: Number(times), vehicles: vehiclesN }))
    .sort((a, c) => a.times - c.times)

  // 재작업이 리드타임에 준 영향
  const leadOf = (list) =>
    describe(
      list
        .filter((v) => isTime(v.createdAt) && v.finishedAt >= v.createdAt)
        .map((v) => (v.finishedAt - v.createdAt) / MIN),
    )
  const leadClean = leadOf(clean)
  const leadRework = leadOf(reworked)
  const leadDelta =
    leadClean.median != null && leadRework.median != null
      ? round1(leadRework.median - leadClean.median)
      : null

  // 사양 × NG 사유 (열은 위 파레토 상위 사유 순서)
  const cols = topRows.map((r) => ({
    code: r.code,
    label: r.code === NO_CODE ? NO_CODE : `${r.code} ${r.label}`,
  }))
  const specOf = new Map(vehicles.map((v) => [v.bodyNo, v.spec ?? null]))
  const specIds = [
    ...new Set([
      ...done.map((v) => v.spec ?? null),
      ...ngs.map((a) => specOf.get(a.bodyNo) ?? null),
    ]),
  ]
  const matrix = specIds
    .map((sp) => {
      const mine = ngs.filter((a) => (specOf.get(a.bodyNo) ?? null) === sp)
      const doneN = done.filter((v) => (v.spec ?? null) === sp).length
      return {
        spec: sp,
        label: specName(sp),
        cells: cols.map((c) => mine.filter((a) => (a.ngCode || NO_CODE) === c.code).length),
        total: mine.length,
        done: doneN,
        pct: doneN ? round1((mine.length / doneN) * 100) : null,
      }
    })
    .sort((a, c) => c.total - a.total || String(a.spec).localeCompare(String(c.spec)))

  // 재작업이 많은 차량 5대와 NG 사유 순서
  const reworkTable = [...reworked]
    .sort((a, c) => reworkCountOf(c) - reworkCountOf(a) || a.bodyNo.localeCompare(c.bodyNo))
    .slice(0, 5)
    .map((v) => ({
      bodyNo: v.bodyNo,
      spec: v.spec,
      specLabel: specName(v.spec),
      times: reworkCountOf(v),
      codes: attemptsOfVehicle(v)
        .filter((a) => a.result === 'NG')
        .sort((x, y) => x.round - y.round || (x.startedAt ?? 0) - (y.startedAt ?? 0))
        .map((a) => a.ngCode || NO_CODE),
      leadMin:
        isTime(v.createdAt) && v.finishedAt >= v.createdAt
          ? round1((v.finishedAt - v.createdAt) / MIN)
          : null,
    }))

  const stamps = vehicles.flatMap((v) => [v.createdAt, v.finishedAt])
  const report = {
    ...base,
    ...reportHead({ period, now, stamps }),
    type: 'quality',
    coverage,
    status: statusOf(done.length),
    vehicleCount: vehicles.length,
    kpi: {
      done: done.length,
      clean: clean.length,
      firstPassPct: done.length ? round1((clean.length / done.length) * 100) : null,
      ngTotal: ngs.length,
      judged: judged.length,
      judgeSteps: stepRows.length,
      reworkVehicles: reworked.length,
      reworkTotal: done.reduce((n, v) => n + reworkCountOf(v), 0),
      topCode: topRows[0]
        ? {
            code: topRows[0].code,
            label: topRows[0].label,
            count: topRows[0].count,
            pct: topRows[0].pct,
          }
        : null,
      leadDelta,
    },
    pareto: { rows: topRows, all: Object.keys(codeCounts).length, top3Pct },
    steps: stepRows,
    hourly,
    avgNg,
    reworkDist,
    lead: { clean: leadClean, rework: leadRework, delta: leadDelta },
    matrix: { cols, rows: matrix },
    reworkTable,
    limits: limitsOf(),
  }
  report.findings = findingsOf(report)
  return report
}

function limitsOf() {
  return [
    '시각은 KST, 기간은 시작 포함·끝 제외입니다. 서버 기간 조회 API가 없어, 지금 서버가 보관한 차량 목록을 브라우저에서 기간으로 걸러 집계합니다.',
    '판정 = 결과가 OK·NG인 공정 회차(종료 시각이 기간 안). 1차 합격 = 재작업이 0번인 완료 차량입니다. 완료 시각이 기간 안인 차량만 셉니다.',
    `NG율 = NG 건수 ÷ 판정 건수. 판정이 ${FEW_JUDGMENTS}건 미만인 공정은 비율이 흔들려 연하게 표시합니다. 건수 ${MIN_SAMPLE} 미만은 '표본 부족'입니다.`,
    '한 차량이 여러 번 NG면 사양별 NG 건수가 완료 대수보다 많아질 수 있습니다.',
    '불량의 물리적 원인은 데이터에 없습니다. NG 사유 코드와 재작업 횟수까지만 말할 수 있고, 원인은 사람이 확인해야 합니다.',
  ]
}

function findingsOf(r) {
  const out = []
  const k = r.kpi
  if (k.firstPassPct != null)
    out.push(
      `1차 합격률 ${k.firstPassPct}%(${k.clean}/${k.done}대), 재작업 ${k.reworkTotal}회·${k.reworkVehicles}대.`,
    )
  if (k.ngTotal) out.push(`NG ${k.ngTotal}건(판정 ${k.judged}건).`)
  if (k.topCode)
    out.push(
      `가장 많은 NG 사유는 ${k.topCode.code} ${k.topCode.label} ${k.topCode.count}건(${k.topCode.pct}%)입니다.`,
    )
  if (r.steps[0] && r.steps[0].ng > 0)
    out.push(
      `NG율이 가장 높은 판정 공정은 ${r.steps[0].id}(${r.steps[0].ng}/${r.steps[0].n}, ${r.steps[0].pct}%)입니다.`,
    )
  if (k.leadDelta != null)
    out.push(
      `재작업한 차량의 리드타임 중앙값이 ${k.leadDelta >= 0 ? '+' : ''}${k.leadDelta}분 깁니다.`,
    )
  return out
}

/** AI 해석에 보낼 요약: 집계 수치와 NG 사유 코드만 (차체 번호·사번 제외) */
export function qualityForAi(r) {
  if (r.status === 'error') return { report: 'quality', status: 'error', limits: r.limits }
  return {
    report: 'quality',
    period: {
      from: `${toKstInput(r.period.from)}:00+09:00`,
      to: `${toKstInput(r.period.to)}:00+09:00`,
      hours: round1((r.period.to - r.period.from) / HOUR),
    },
    status: r.status,
    completed: r.kpi.done,
    first_pass_pct: r.kpi.firstPassPct,
    ng_total: r.kpi.ngTotal,
    judged: r.kpi.judged,
    rework: { vehicles: r.kpi.reworkVehicles, total: r.kpi.reworkTotal },
    ng_reason_top: r.pareto.rows.map((x) => ({
      code: x.code,
      count: x.count,
      pct: x.pct,
      cum_pct: x.cumPct,
    })),
    ng_rate_by_step: r.steps.map((s) => ({ step: s.id, ng: s.ng, judged: s.n, pct: s.pct })),
    ng_hourly: r.hourly.map((h) => ({ hour: h.label, ng: h.ng })),
    rework_distribution: r.reworkDist,
    lead_median_min: { without_rework: r.lead.clean.median, with_rework: r.lead.rework.median },
    min_judged: FEW_JUDGMENTS, // 서버 지시가 '판정이 이 수 미만인 공정의 NG율은 순위로 말하지 않는다'에 쓴다
    limits: r.limits,
  }
}
