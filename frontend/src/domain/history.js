// 이력 화면 계산 (화면 설계서 §4). 순수 함수: 받은 목록만 다루고, 서버를 부르지 않는다.
import { reworkCount } from '@/components/control/summary'

const isNum = (v) => typeof v === 'number' && Number.isFinite(v)

/** 해소 시간(초) = 해제 − 발생. 아직 열려 있거나 시각이 없으면 null */
export function resolveSec(alert) {
  if (!alert || !isNum(alert.openedAt) || !isNum(alert.clearedAt)) return null
  return Math.max(0, (alert.clearedAt - alert.openedAt) / 1000)
}

/** 초 → '45초', '3분 05초', '1시간 02분'. 없으면 '—' */
export function durText(sec) {
  if (!isNum(sec)) return '—'
  const s = Math.floor(sec)
  const pad = (n) => String(n).padStart(2, '0')
  if (s < 60) return `${s}초`
  if (s < 3600) return `${Math.floor(s / 60)}분 ${pad(s % 60)}초`
  return `${Math.floor(s / 3600)}시간 ${pad(Math.floor((s % 3600) / 60))}분`
}

/** 정렬: 발생 시각 최신순(없으면 마지막으로 바뀐 시각) */
const alertTime = (a) => a.openedAt ?? a.updatedAt ?? 0
export function sortAlerts(list) {
  return [...(list || [])].sort((a, b) => alertTime(b) - alertTime(a))
}

/**
 * 경보 거르기. filter: { state: ''|'OPEN'|'ACKED'|'CLEARED', kind: ''|type, text: 대상 검색 }
 */
export function filterAlerts(list, filter = {}) {
  const text = (filter.text || '').trim().toUpperCase()
  return (list || []).filter(
    (a) =>
      (!filter.state || a.state === filter.state) &&
      (!filter.kind || a.kind === filter.kind) &&
      (!text ||
        String(a.target ?? '')
          .toUpperCase()
          .includes(text)),
  )
}

/** 해제된 경보의 건수·평균·최대 해소 시간(초). 받은 목록 기준 */
export function resolveSummary(list) {
  const secs = (list || []).map(resolveSec).filter(isNum)
  if (!secs.length) return { count: 0, avgSec: null, maxSec: null }
  return {
    count: secs.length,
    avgSec: secs.reduce((s, x) => s + x, 0) / secs.length,
    maxSec: Math.max(...secs),
  }
}

/* ───────── 설비 ───────── */

// 서버는 바뀐 상태(to)를, 가짜 발생기는 이벤트 종류를 type에 담는다
export const EQUIP_EVENT_LABEL = {
  RUN: '가동',
  IDLE: '대기',
  STOP: '정지',
  FAULT: '고장',
  DOWN: '고장',
  COMM_LOST: '통신 끊김',
  RECOVER: '복구',
  STATE: '상태 변경',
  JUDGMENT: '판정',
  KIT_CONSUMED: '키트 사용',
}
const FAULT_TYPES = new Set(['FAULT', 'DOWN', 'COMM_LOST'])
export const isFaultEvent = (e) => FAULT_TYPES.has(e?.type)

/** 기준정보 설비 시트 → { equip_id: zone_id }. 서버 설비 응답에는 구역이 없다(docs/api/tracking.md) */
export function equipZoneMap(sheets) {
  const rows = Array.isArray(sheets?.equipment?.rows) ? sheets.equipment.rows : []
  return Object.fromEntries(
    rows.filter((r) => r.equip_id).map((r) => [r.equip_id, r.zone_id ?? null]),
  )
}

/** 설비마다 가진 최근 이벤트를 한 표로 펼친다. 최신순, 같은 시각이면 설비 ID 순.
 *  구역은 응답 값이 먼저, 없으면 zoneOf(equipZoneMap)에서 */
export function flattenEquipEvents(equipments, zoneOf = {}) {
  const rows = []
  for (const e of equipments || []) {
    const zoneId = e.zoneId ?? zoneOf[e.equipId] ?? null
    for (const [i, ev] of (e.recentEvents || []).entries()) {
      rows.push({
        key: `${e.equipId}#${i}#${ev.ts ?? ''}`,
        equipId: e.equipId,
        zoneId,
        ts: ev.ts ?? null,
        type: ev.type || '',
        detail: ev.detail || '',
      })
    }
  }
  return rows.sort((a, b) => (b.ts ?? 0) - (a.ts ?? 0) || a.equipId.localeCompare(b.equipId))
}

/** filter: { equipId, zoneId, faultOnly } */
export function filterEquipEvents(rows, filter = {}) {
  return (rows || []).filter(
    (r) =>
      (!filter.equipId || r.equipId === filter.equipId) &&
      (!filter.zoneId || r.zoneId === filter.zoneId) &&
      (!filter.faultOnly || isFaultEvent(r)),
  )
}

/* ───────── 차량 ───────── */

/** 재작업 횟수: 서버 rework_count가 있으면 그것, 없으면 공정 회차로 센다 */
export function vehicleReworks(v) {
  return isNum(v?.reworkCount) ? v.reworkCount : reworkCount(v)
}

/** 정렬: 투입 시각 최신순, 없으면 뒤로 */
export function sortVehicles(list) {
  return [...(list || [])].sort(
    (a, b) =>
      (b.createdAt ?? -Infinity) - (a.createdAt ?? -Infinity) || a.bodyNo.localeCompare(b.bodyNo),
  )
}

/** filter: { status, spec, text(차체 번호·계획 ID), reworkOnly } */
export function filterVehicles(list, filter = {}) {
  const text = (filter.text || '').trim().toUpperCase()
  return (list || []).filter(
    (v) =>
      (!filter.status || v.status === filter.status) &&
      (!filter.spec || v.spec === filter.spec) &&
      (!filter.reworkOnly || vehicleReworks(v) > 0) &&
      (!text ||
        String(v.bodyNo).toUpperCase().includes(text) ||
        String(v.planId ?? '')
          .toUpperCase()
          .includes(text)),
  )
}
