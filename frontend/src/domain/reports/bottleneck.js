// 공정 병목 보고서 집계 (어느 공정 앞에서, 언제, 얼마나 기다렸나). 순수 함수: 같은 입력이면 같은 결과.
// 원천: 차량(공정 회차의 도착·시작·종료 시각) + 기준정보(구역 cycle_sec, BF 칸 수). 새 API를 쓰지 않는다.
//   대기 = arrived_at → started_at, 작업 = started_at → ended_at.
//   재작업 회차(round ≥ 2)는 arrived_at이 null이라 대기에서 빠진다. 시각이 하나라도 없는 구간은 세지 않는다.
import {
  MIN,
  MIN_SAMPLE,
  formatKst,
  inRange,
  isTime,
  round1,
  statusOf,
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
  mean,
  reportHead,
  sheetRows,
  zoneLabel,
  zoneTable,
} from './common'

export const LOAD_WARN_PCT = 85 // 부하율 '주의' 기준 (11/21 확정)
export const SOURCES = ['vehicles', 'master']
export const SOURCE_LABEL = {
  vehicles: '차량 GET /api/vehicles',
  master: '기준정보 GET /api/master-data (구역 사이클 시간·BF 칸 수)',
}

const waitMin = (a) =>
  isTime(a.arrivedAt) && isTime(a.startedAt) && a.startedAt >= a.arrivedAt
    ? (a.startedAt - a.arrivedAt) / MIN
    : null
const workMin = (a) =>
  isTime(a.startedAt) && isTime(a.endedAt) && a.endedAt >= a.startedAt
    ? (a.endedAt - a.startedAt) / MIN
    : null

/** 구간 목록에서 [from, to) 안 동시 최대 개수. 끝나는 시각에 시작하는 구간은 겹치지 않는다. */
function maxConcurrent(intervals, from, to) {
  const ev = []
  for (const iv of intervals) {
    const s = Math.max(iv.start, from)
    const e = Math.min(iv.end, to)
    if (e > s) ev.push([s, 1], [e, -1])
  }
  ev.sort((a, b) => a[0] - b[0] || a[1] - b[1]) // 같은 시각이면 끝(-1)을 먼저
  let cur = 0
  let max = 0
  for (const [, d] of ev) {
    cur += d
    if (cur > max) max = cur
  }
  return max
}

const overlapMs = (start, end, p) => Math.max(0, Math.min(end, p.to) - Math.max(start, p.from))

function bufferCapacity(master) {
  const row = sheetRows(master, 'settings').find((r) => String(r.item).includes('BF 버퍼 칸 수'))
  const n = Number(row?.value)
  return Number.isFinite(n) && n > 0 ? n : null
}

/**
 * @param {{fetchedAt: number, sources: Record<string, {ok: boolean, items?: object[], error?: string}>}} data
 * @param {{from: number, to: number, label: string}} period
 */
export function buildBottleneck(data, period) {
  const now = data.fetchedAt
  const src = data.sources || {}
  const p = { from: period.from, to: period.to }
  const coverage = coverageOf(src, SOURCE_LABEL)
  const vehiclesRaw = itemsOf(src, 'vehicles')
  const master = itemsOf(src, 'master')
  const zones = zoneTable(master)
  const head = { type: 'bottleneck', coverage, ...reportHead({ period, now, stamps: [] }) }

  if (!vehiclesRaw)
    return {
      ...head,
      status: 'error',
      error: src.vehicles?.error || '조회 실패',
      limits: limitsOf({ master: Boolean(master), bufferCap: null }),
      findings: [],
    }

  const vehicles = dedupeVehicles(vehiclesRaw)
  const buckets = bucketsOf(p)

  // 공정별 표본
  const steps = {}
  const stepOf = (id) =>
    (steps[id] ||= {
      stepId: id,
      waits: [],
      works: [],
      byBucket: buckets.items.map(() => []),
      runs: 0,
      queue: [],
      held: 0,
    })
  const both = { wait: 0, total: 0 }
  const waitRows = [] // 오래 기다린 차량 표용
  const stamps = []
  for (const v of vehicles) {
    stamps.push(v.createdAt, v.finishedAt)
    for (const a of attemptsOfVehicle(v)) {
      const st = stepOf(a.stepId)
      stamps.push(a.arrivedAt, a.startedAt, a.endedAt)
      const w = waitMin(a)
      const k = workMin(a)
      if (w != null && inRange(a.arrivedAt, p)) {
        st.waits.push(w)
        const bi = bucketIndex(buckets, a.arrivedAt)
        if (bi >= 0) st.byBucket[bi].push(w)
        waitRows.push({
          bodyNo: a.bodyNo,
          spec: a.spec,
          stepId: a.stepId,
          waitMin: w,
          arrivedAt: a.arrivedAt,
        })
        if (k != null && inRange(a.startedAt, p)) {
          both.wait += w
          both.total += w + k
        }
      }
      if (k != null && inRange(a.startedAt, p)) st.works.push(k)
      if (inRange(a.endedAt, p)) st.runs += 1
      // 대기열: 도착했고 아직 시작하지 않은 구간 (시작·종료가 다 없으면 지금도 기다리는 중)
      if (isTime(a.arrivedAt)) {
        const end = isTime(a.startedAt) ? a.startedAt : isTime(a.endedAt) ? null : now
        if (end != null && end > a.arrivedAt) st.queue.push({ start: a.arrivedAt, end })
      }
      // 칸 점유(BF): 도착(없으면 시작)부터 종료(없으면 지금)까지
      const from = a.arrivedAt ?? a.startedAt
      if (isTime(from)) st.held += overlapMs(from, isTime(a.endedAt) ? a.endedAt : now, p)
    }
  }

  const order = byZoneOrder(zones)
  const ids = Object.keys(steps)
    .filter(
      (id) =>
        steps[id].waits.length ||
        steps[id].works.length ||
        steps[id].queue.length ||
        steps[id].runs,
    )
    .sort(order)
  const stepNo = (id) => ({ id, label: zoneLabel(zones, id), name: zones[id]?.name ?? null })

  // 시간대 × 공정 열지도
  const heat = ids.map((id) => {
    const st = steps[id]
    return {
      ...stepNo(id),
      cells: st.byBucket.map((list) => ({ mean: mean(list), n: list.length })),
      avg: mean(st.waits),
      n: st.waits.length,
    }
  })
  const allCells = heat.flatMap((r) => r.cells).filter((c) => c.mean != null)
  const maxCell = allCells.reduce((m, c) => (c.mean > (m?.mean ?? -1) ? c : m), null)
  let maxCellAt = null
  if (maxCell)
    heat.forEach((r) =>
      r.cells.forEach((c, i) => {
        if (c === maxCell && !maxCellAt) maxCellAt = { stepId: r.id, bucket: i }
      }),
    )

  // 대기 + 작업 (대기 긴 순)
  const stack = ids
    .map((id) => {
      const st = steps[id]
      return {
        ...stepNo(id),
        wait: mean(st.waits),
        work: mean(st.works),
        nWait: st.waits.length,
        nWork: st.works.length,
      }
    })
    .sort((a, b) => (b.wait ?? -1) - (a.wait ?? -1) || order(a.id, b.id))

  // 대기열 (시간대별 최대 대수)
  const queueSteps = {}
  let peak = null
  for (const id of ids) {
    queueSteps[id] = buckets.items.map((b) => ({
      label: b.label,
      from: b.from,
      n: maxConcurrent(steps[id].queue, b.from, Math.min(b.to, p.to)),
    }))
    for (const q of queueSteps[id])
      if (q.n > (peak?.n ?? 0)) peak = { stepId: id, n: q.n, from: q.from, label: q.label }
  }

  // 부하율 = 처리 횟수 × 사이클 시간 ÷ 가용 시간. BF(버퍼)는 칸 점유율. 사이클 시간·칸 수를 모르면 뺀다
  const avail = p.to - p.from
  const cap = bufferCapacity(master)
  const load = []
  for (const id of ids) {
    const z = zones[id]
    if (z?.type === '버퍼') {
      if (cap && avail > 0)
        load.push({
          ...stepNo(id),
          kind: 'buffer',
          pct: round1((steps[id].held / (cap * avail)) * 100),
          basis: `${cap}칸`,
        })
    } else if (z?.cycleSec && avail > 0) {
      load.push({
        ...stepNo(id),
        kind: 'cycle',
        pct: round1(((steps[id].runs * z.cycleSec * 1000) / avail) * 100),
        basis: `${steps[id].runs}대 × ${z.cycleSec}초`,
      })
    }
  }
  load.sort((a, b) => b.pct - a.pct || order(a.id, b.id))
  for (const l of load) l.warn = l.pct >= LOAD_WARN_PCT

  const worstStep = stack.find((s) => s.nWait >= MIN_SAMPLE && s.wait != null) ?? null
  const waitCount = ids.reduce((n, id) => n + steps[id].waits.length, 0)
  const allWaits = ids.flatMap((id) => steps[id].waits)
  const longest = waitRows
    .sort(
      (a, b) =>
        b.waitMin - a.waitMin ||
        a.bodyNo.localeCompare(b.bodyNo) ||
        a.stepId.localeCompare(b.stepId),
    )
    .slice(0, 5)
    .map((r) => ({ ...r, waitMin: round1(r.waitMin) }))

  const kpi = {
    worst: worstStep && {
      stepId: worstStep.id,
      label: worstStep.label,
      name: worstStep.name,
      mean: worstStep.wait,
      n: worstStep.nWait,
    },
    avgWait: mean(allWaits),
    waitCount,
    stepCount: ids.length,
    peakQueue: peak,
    loadMax: load[0] ?? null,
    waitShare: both.total > 0 ? round1((both.wait / both.total) * 100) : null,
    waitTotalMin: round1(both.wait),
    stayTotalMin: round1(both.total),
  }

  const report = {
    ...head,
    ...reportHead({ period, now, stamps }),
    type: 'bottleneck',
    coverage,
    status: statusOf(waitCount),
    vehicleCount: vehicles.length,
    kpi,
    buckets: buckets.items.map((b) => ({ from: b.from, label: b.label })),
    bucketHours: buckets.widthMs / 3600_000,
    heat: { rows: heat, max: maxCell?.mean ?? null, maxAt: maxCellAt },
    stack,
    queue: {
      steps: queueSteps,
      defaultStep: worstStep?.id ?? ids[0] ?? null,
      peak,
      bufferCap: cap,
    },
    load,
    longest,
    limits: limitsOf({ master: Boolean(master), bufferCap: cap }),
  }
  report.findings = findingsOf(report)
  return report
}

function limitsOf({ master, bufferCap }) {
  const out = [
    '시각은 KST, 기간은 시작 포함·끝 제외입니다. 서버 기간 조회 API가 없어, 지금 서버가 보관한 차량 목록(/api/vehicles)을 브라우저에서 기간으로 걸러 집계합니다.',
    '대기 = 공정 도착 → 작업 시작, 작업 = 시작 → 종료. 시각이 하나라도 없는 구간은 세지 않습니다. 재작업 회차는 도착 시각이 없어 대기에서 빠집니다.',
    `대기는 도착한 시각, 작업은 시작한 시각이 기간 안인 회차만 셉니다. 평균은 ${MIN_SAMPLE}건 미만이면 '표본 부족'으로 보고 순위에서 뺍니다.`,
    `부하율 = (기간 안 처리 횟수 × 공정 사이클 시간) ÷ 기간 길이. 처리 횟수는 종료 시각이 기간 안인 회차(재작업 포함)입니다. '주의' 기준은 ${LOAD_WARN_PCT}% 이상입니다.`,
    '대기열 = 도착했지만 아직 시작하지 않은 차량 수의 시간대별 최댓값입니다. 지금도 기다리는 차량은 지금까지 센 값입니다.',
  ]
  if (!master)
    out.push('기준정보를 받지 못해 공정 이름과 부하율을 표시하지 못했습니다(공정 번호만 표시).')
  else if (bufferCap)
    out.push(
      `BF는 작업 시간이 없는 버퍼라 부하율 대신 칸 점유율(칸 수 ${bufferCap}, 기준정보 '운영 기준')로 계산했습니다. 이 방식으로 확정했습니다(11/21).`,
    )
  else out.push('BF 칸 수를 기준정보에서 찾지 못해 BF 점유율은 계산하지 않았습니다.')
  return out
}

// 결정론적 관찰 (수치 근거만, 원인 단정 없음)
function findingsOf(r) {
  const out = []
  const k = r.kpi
  if (k.worst)
    out.push(
      `평균 대기가 가장 긴 공정은 ${k.worst.label}(${k.worst.mean}분, ${k.worst.n}건)입니다.`,
    )
  if (k.waitShare != null) out.push(`공정에서 보낸 시간의 ${k.waitShare}%가 대기였습니다.`)
  if (k.peakQueue && k.peakQueue.n > 0)
    out.push(
      `대기열이 가장 길었던 곳은 ${k.peakQueue.stepId} 앞 ${k.peakQueue.n}대(${formatKst(k.peakQueue.from).slice(5)})입니다.`,
    )
  if (k.loadMax) out.push(`부하율이 가장 높은 공정은 ${k.loadMax.label}(${k.loadMax.pct}%)입니다.`)
  return out
}

/** AI 해석에 보낼 요약: 공정 번호와 집계 수치만 (차체 번호·사번·설비 ID 제외) */
export function bottleneckForAi(r) {
  const hours = round1((r.period.to - r.period.from) / 3600_000)
  if (r.status === 'error') return { report: 'bottleneck', status: 'error', limits: r.limits }
  return {
    report: 'bottleneck',
    period: {
      from: `${toKstInput(r.period.from)}:00+09:00`,
      to: `${toKstInput(r.period.to)}:00+09:00`,
      hours,
    },
    status: r.status,
    vehicles: r.vehicleCount,
    wait_samples: r.kpi.waitCount,
    avg_wait_min: r.kpi.avgWait,
    wait_share_pct: r.kpi.waitShare,
    peak_queue: r.kpi.peakQueue && { step: r.kpi.peakQueue.stepId, vehicles: r.kpi.peakQueue.n },
    steps: r.stack.map((s) => ({
      step: s.id,
      wait_min: s.wait,
      work_min: s.work,
      n_wait: s.nWait,
      load_pct: r.load.find((l) => l.id === s.id)?.pct ?? null,
    })),
    load_warn_pct: LOAD_WARN_PCT,
    min_sample: MIN_SAMPLE, // 서버 지시가 '이 건수 미만이면 순위로 말하지 않는다'에 쓴다
    limits: r.limits,
  }
}
