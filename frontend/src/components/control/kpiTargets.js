// 아래 서랍 KPI 카드의 목표·상태 (T3-39 → T3-67 6개). 순수 함수.
// 목표는 기준정보 "운영 기준"에 있는 값만 쓴다. 기준이 없으면 target null(목표 줄·목표선 없음).
// tone: 'ok' 정상 · 'warning' 주의 · null 판단 안 함
// bar: 목표 대비 막대 { pct: 0~100 채움, goal: 0~100 목표선 위치 | null }

const pctOf = (a, b) => (Number.isFinite(a) && b > 0 ? Math.round((a / b) * 100) : null)
const clamp = (v) => Math.max(0, Math.min(100, v))
const fin = (v) => typeof v === 'number' && Number.isFinite(v)

// kpi: summary.kpis() 결과, settings: layout.SETTINGS
export function kpiTargets(kpi, settings) {
  const k = kpi || {}
  const s = settings || {}

  // 1. 계획 달성 (오늘 계획 대비 완료)
  const planDone = k.planTotal && k.planDone != null ? k.planDone : k.done
  const planPct = k.planTotal ? pctOf(planDone, k.planTotal) : null

  // 2. 시간당 생산 (최근 60분, 목표 = 정격 시간당 생산)
  const uphTarget = fin(s.targetUph) ? s.targetUph : null
  let uphTone = null
  let uphHold = ''
  if (k.uph != null && uphTarget != null) {
    if (!k.uphSettled) uphHold = '첫 투입 뒤 60분이 안 지나 판단 보류'
    else uphTone = k.uph < uphTarget ? 'warning' : 'ok'
  }

  // 3. 직행률 (오늘, 목표 = 직행률 목표 0~1)
  const fpyGoal = fin(s.fpyTarget) ? Math.round(s.fpyTarget * 1000) / 10 : null
  const fpyTone = k.fpyPct == null || fpyGoal == null ? null : k.fpyPct < fpyGoal ? 'warning' : 'ok'

  // 4. 재공 (지금, BF 만차면 주의)
  const bfFull =
    fin(k.bufferCapacity) && k.bufferCapacity > 0 && fin(k.bufferUsed)
      ? k.bufferUsed >= k.bufferCapacity
      : null

  // 5. 설비 가동률 (서버 누적, 없으면 지금 RUN 비율)
  const equipPct = k.equipUtilPct ?? k.equipRunPct ?? null

  // 6. AGV 가동률 (지금, 목표 = 이하)
  const agvTarget = fin(s.agvTargetUtil) ? Math.round(s.agvTargetUtil * 100) : null
  const agvUtil = pctOf(k.agvBusy, k.agvTotal)
  let agvTone = null
  if (k.agvLost) agvTone = 'warning'
  else if (agvUtil != null) agvTone = agvTarget != null && agvUtil > agvTarget ? 'warning' : 'ok'

  return {
    plan: {
      value: planPct,
      done: planDone ?? null,
      total: k.planTotal ?? null,
      target: k.planTotal ? `계획 ${k.planTotal}대` : null,
      bar: planPct == null ? null : { pct: clamp(planPct), goal: 100 },
      tone: null, // 진행 중인 값이라 정상/주의를 가리지 않는다
    },
    uph: {
      value: k.uph ?? null,
      target: uphTarget != null ? `${uphTarget}대/h (정격 시간당 생산)` : null,
      tone: uphTone,
      hold: uphHold,
      bins: k.uphBins ?? null,
      // 10분 칸 하나의 목표 = 시간당 목표 ÷ 칸 수
      binGoal: uphTarget != null && k.uphBins ? uphTarget / k.uphBins.length : null,
    },
    fpy: {
      value: k.fpyPct ?? null,
      ok: k.fpyOk ?? null,
      total: k.doneToday ?? null,
      target: fpyGoal != null ? `${fpyGoal}% (운영 기준)` : null,
      bar: k.fpyPct == null ? null : { pct: clamp(k.fpyPct), goal: fpyGoal },
      tone: fpyTone,
    },
    wip: {
      value: k.wip ?? null,
      bf: fin(k.bufferCapacity) ? `${k.bufferUsed ?? '—'}/${k.bufferCapacity}칸` : null,
      target: null,
      tone: bfFull == null ? null : bfFull ? 'warning' : 'ok',
    },
    equip: {
      value: equipPct,
      live: k.equipUtilPct == null && k.equipRunPct != null, // 누적 값이 없어 지금 RUN 비율
      target: null,
      bar: equipPct == null ? null : { pct: clamp(equipPct), goal: null },
      tone: k.equipDown ? 'warning' : k.equipKnown ? 'ok' : null,
    },
    agv: {
      value: agvUtil,
      target: agvTarget != null ? `${agvTarget}% 이하 (운영 기준)` : null,
      bar: agvUtil == null ? null : { pct: clamp(agvUtil), goal: agvTarget },
      util: agvUtil,
      tone: agvTone,
    },
  }
}

export const TONE_TEXT = { ok: '정상', warning: '주의' }
