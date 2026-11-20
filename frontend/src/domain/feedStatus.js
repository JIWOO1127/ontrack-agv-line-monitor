// 헤더 수신 상태 (T3-36, 목업 FE-COM-04): 연결 하나가 아니라 AGV·설비를 따로 보인다.
// - AGV: VDA 5050 state는 주기적으로 오므로 "가장 최근 받은 지 몇 초"가 곧 수신 상태
// - 설비: 상태가 바뀔 때만 오므로 경과 시간은 의미가 없다 → 통신 끊김 대수로 본다

export const AGV_DELAY_S = 5 // 이 이상이면 지연 (목업 기준값)
export const AGV_LOST_S = 10 // 이 이상이면 끊김

const list = (m) => (Array.isArray(m) ? m : Object.values(m || {}))

// → { ageS: number|null, tone: ''|'warning'|'critical'|'unknown' }
export function agvFeed(agvs, now = Date.now()) {
  let last = null
  for (const a of list(agvs)) {
    if (!a || a.comm === 'NONE') continue
    const t = a.updatedAt
    if (Number.isFinite(t) && (last == null || t > last)) last = t
  }
  if (last == null) return { ageS: null, tone: 'unknown' }
  const ageS = Math.max(0, (now - last) / 1000)
  const tone = ageS >= AGV_LOST_S ? 'critical' : ageS >= AGV_DELAY_S ? 'warning' : ''
  return { ageS, tone }
}

// → { total, lost, tone }
export function equipFeed(equipments) {
  const all = list(equipments).filter((e) => e && e.comm !== 'NOT_MONITORED')
  const lost = all.filter((e) => e.comm === 'LOST').length
  return { total: all.length, lost, tone: !all.length ? 'unknown' : lost ? 'critical' : '' }
}

// 경과 초 → '0.3s' · '12s' · '3분+'
export function ageText(s) {
  if (s == null) return '—'
  if (s < 10) return `${s.toFixed(1)}s`
  if (s < 60) return `${Math.floor(s)}s`
  return `${Math.floor(s / 60)}분+`
}
