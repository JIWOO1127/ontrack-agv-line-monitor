// 아래 서랍 KPI 카드의 목표·상태 (T3-39, 목업 06). 순수 함수.
// 목표는 기준정보 "운영 기준"에 있는 값만 쓴다. 기준이 없으면 target null(목표 줄 없음).
// tone: 'ok' 정상 · 'warning' 주의 · null 판단 못 함

const pctOf = (a, b) => (Number.isFinite(a) && b > 0 ? Math.round((a / b) * 100) : null)

// kpi: summary.kpis() 결과, settings: layout.SETTINGS
export function kpiTargets(kpi, settings) {
  const k = kpi || {}
  const agvTarget = Number.isFinite(settings?.agvTargetUtil)
    ? Math.round(settings.agvTargetUtil * 100)
    : null
  const agvUtil = pctOf(k.agvBusy, k.agvTotal)
  let agvTone = null
  if (k.agvLost) agvTone = 'warning'
  else if (agvUtil != null) agvTone = agvTarget != null && agvUtil > agvTarget ? 'warning' : 'ok'
  return {
    done: {
      target: k.planTotal ? `계획 ${k.planTotal}대` : null,
      tone: null, // 진행 중인 값이라 정상/주의를 가리지 않는다
    },
    wip: { target: null, tone: null },
    equip: {
      target: null,
      tone: k.equipDown ? 'warning' : k.equipKnown ? 'ok' : null,
    },
    agv: {
      target: agvTarget != null ? `가동률 ≤ ${agvTarget}% (운영 기준)` : null,
      util: agvUtil,
      tone: agvTone,
    },
  }
}

export const TONE_TEXT = { ok: '정상', warning: '주의' }
