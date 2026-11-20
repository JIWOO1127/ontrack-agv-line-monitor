// 관제 서랍·카드·투입 계획 화면 공용 도우미: 시각·시간 글자, 코드 → 한국어 이름, localStorage 안전 래퍼
// 코드 이름은 기준정보 공통 코드 시트(docs/design/master-data/codes.json)와 같은 말을 쓴다.
import { uiText } from './displayText'

const KST = 9 * 3600 * 1000 // 화면 시각은 한국 시간 고정 (브라우저 시간대와 무관)
const pad = (n) => String(n).padStart(2, '0')
const isNum = (v) => typeof v === 'number' && Number.isFinite(v)

// ms → 'HH:MM:SS' (한국 시간)
export function hms(ms) {
  if (!isNum(ms)) return '--:--:--'
  const d = new Date(ms + KST)
  return `${pad(d.getUTCHours())}:${pad(d.getUTCMinutes())}:${pad(d.getUTCSeconds())}`
}

// ms → 'MM-DD HH:MM' (한국 시간). 계획 목록용
export function mdhm(ms) {
  if (!isNum(ms)) return '—'
  const d = new Date(ms + KST)
  return `${pad(d.getUTCMonth() + 1)}-${pad(d.getUTCDate())} ${pad(d.getUTCHours())}:${pad(d.getUTCMinutes())}`
}

// ms → 'MM-DD HH:MM:SS' (한국 시간). 이력 화면용
export function mdhms(ms) {
  if (!isNum(ms)) return '—'
  return `${mdhm(ms)}:${pad(new Date(ms + KST).getUTCSeconds())}`
}

// 초 → 'm:ss'. 음수면 앞에 '−' (여유가 모자란 경우)
export function mss(sec) {
  if (!isNum(sec)) return '—'
  const s = Math.round(Math.abs(sec))
  const sign = sec < 0 && s > 0 ? '−' : ''
  return `${sign}${Math.floor(s / 60)}:${pad(s % 60)}`
}

// 두 시각 사이 초. 하나라도 없으면 null
export function secBetween(fromMs, toMs) {
  if (!isNum(fromMs) || !isNum(toMs)) return null
  return (toMs - fromMs) / 1000
}

// 0~100 사이로 자른 백분율 (분모 0이면 0)
export function pct(part, whole) {
  if (!isNum(part) || !isNum(whole) || whole <= 0) return 0
  return Math.max(0, Math.min(100, (part / whole) * 100))
}

export const SPEC_LABEL = { CARGO: '카고', PASSENGER: '패신저', WAV: 'WAV', CHASSIS: '샤시캡' }
export const LEVEL_LABEL = { INFO: '알림', WARNING: '주의', CRITICAL: '위험' }
export const ALERT_STATE_LABEL = { OPEN: '미확인', ACKED: '확인함', CLEARED: '해제' }
export const ALERT_KIND_LABEL = {
  LINE_STOP_RISK: '메인 라인 정지 위험', // 정지를 직접 권하지 않는다: 위험과 대응 필요를 알린다. 정지 여부는 작업자 HMI에서 판단 (T3-81)
  INSPECTION_IDLE: '검사 라인 대기 권고',
  LINE_BLOCKED: '라인 막힘',
  EQUIP_DOWN: '설비 고장',
  EQUIP_FAULT: '설비 고장',
  INV_TRIP: '인버터 트립',
  COMM_LOST: '통신 끊김',
  BATTERY_LOW: '배터리 부족',
  AGV_STALLED: 'AGV 진행 없음',
}
// 경보 조치 코드 (T3-75 actions[].code). 서버 message가 있으면 그 글자를 먼저 쓴다
export const ALERT_ACTION_LABEL = {
  FIELD_CHECK: '현장 확인',
  OBSTACLE_CHECK: '주변 장애물 확인',
  CALL_FMS: 'FMS 담당 호출',
}

// 시작 시각부터 지금까지 → '45초째' · '3분째' · '1시간 5분째'. 시작을 모르면 ''
export function sinceText(fromMs, nowMs) {
  if (!isNum(fromMs) || !isNum(nowMs)) return ''
  const s = Math.max(0, Math.floor((nowMs - fromMs) / 1000))
  if (s < 60) return `${s}${uiText('초째')}`
  const m = Math.floor(s / 60)
  if (m < 60) return `${m}${uiText('분째')}`
  return `${Math.floor(m / 60)}${uiText('시간 ')}${m % 60}${uiText('분째')}`
}
export const EQUIP_STATE_LABEL = {
  RUN: '가동',
  IDLE: '대기',
  STOP: '정지',
  DOWN: '고장',
  STARVED: '결품',
  BLOCKED: '막힘',
  UNKNOWN: '알 수 없음',
}
export const ZONE_STATE_LABEL = {
  RUN: '가동',
  STOP: '정지',
  BLOCKED: '막힘',
  IDLE: '대기',
  UNKNOWN: '알 수 없음',
}
export const TASK_STATUS_LABEL = {
  PLANNED: '예정',
  REQUESTED: '요청됨',
  ASSIGNED: '배정됨',
  TO_PICKUP: '픽업 이동',
  LOADING: '적재',
  TO_DROPOFF: '운송',
  UNLOADING: '하역',
  COMPLETED: '완료',
  BLOCKED: '진행 불가',
  FAILED: '실패',
  CANCELLED: '취소',
}
export const TASK_TYPE_LABEL = {
  BODY_TRANSFER: '차체 운반',
  KIT_SUPPLY: '키트 공급',
  CHARGE: '충전',
}
export const VEHICLE_STATUS_LABEL = { IN_PROGRESS: '진행 중', DONE: '완료' }
export const NG_LABEL = {
  NG01: '체결 불량',
  NG02: '장착 위치 불량',
  NG03: '동작 시험 실패',
  NG04: '부품 누락',
  NG05: '갭·단차 초과',
  NG06: '외관 결함',
  NG07: '육안 불량',
}
export const PLAN_STATUS_LABEL = {
  VALIDATED: '검증됨',
  RELEASED: '발행',
  DONE: '완료',
  CANCELLED: '취소',
}
// FMS 배정 이유 (docs/api/tracking.md assignment.reason)
export const ASSIGN_REASON_LABEL = {
  NEAREST: '가장 가까움',
  REASSIGN_CELL_FAULT: '셀 고장 재배정',
  REASSIGN_AGV_LOST: '통신 끊김 재배정',
  REASSIGN_AGV_STALLED: '진행 없음 재배정',
  MANUAL: '수동 배정',
}
// 차체 운반 구간 (task.leg)
export const LEG_LABEL = { 1: 'BF → 셀', 2: '셀 → 검사' }
export const AGV_KIND_LABEL = { BODY: '차체 AGV', PART: '부품 AGV' }
export const LOAD_TYPE_LABEL = { BODY: '차체', KIT: '키트' }

export const label = (map, code) => (code == null ? '—' : uiText(map[code] || code))

// 'NG03' → 'NG03 동작 시험 실패'
export function ngText(code) {
  if (!code) return ''
  return NG_LABEL[code] ? `${code} ${uiText(NG_LABEL[code])}` : code
}

// 설비·구역 상태 → 색 클래스. 정상(가동·대기)은 무채색, 고장 빨강, 정지·결품·막힘 주황, 모름 회색
export function stateClass(state) {
  if (state === 'DOWN') return 'is-critical'
  if (state === 'STOP' || state === 'STARVED' || state === 'BLOCKED') return 'is-warning'
  if (state === 'UNKNOWN') return 'is-unknown'
  return ''
}

// localStorage: 사생활 모드 등에서 실패해도 화면은 동작해야 함
export function lsGet(key, fallback) {
  try {
    const raw = window.localStorage.getItem(key)
    return raw ? { ...fallback, ...JSON.parse(raw) } : fallback
  } catch {
    return fallback
  }
}
export function lsSet(key, value) {
  try {
    window.localStorage.setItem(key, JSON.stringify(value))
  } catch {
    /* 저장 실패는 무시 */
  }
}
