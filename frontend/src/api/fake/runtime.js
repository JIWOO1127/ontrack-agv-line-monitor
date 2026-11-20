// 가짜 모드에서 앱 전체가 함께 쓰는 발생기 하나 (plant.js 조회와 realtime.js 메시지가 같은 상태를 본다)
// 시작 시각(T3-67): 기본은 5분 전부터 미리 돌린 상태. 헤더 '가짜 데이터' 메뉴에서 1시간·2시간 전, 근무 시작부터를 고르면
// 그 시각부터 지금까지 생산을 미리 돌려 이력·KPI(시간당 생산 등)가 채워진 상태로 시작한다. 고른 값은 이 브라우저 탭에만 남는다.
import { fetchMasterSheets } from '../masterData'
import { DEFAULT_CONFIG, createGenerator } from './generator'

let generator = null
let pending = null

const START_KEY = 'ontrack.fake.start'
const HOUR = 3600_000
const MAX_WARMUP_MS = 10 * HOUR // 미리 돌리는 시간 한도 (시작이 너무 느려지지 않게)
const KST = 9 * HOUR

export const FAKE_START_OPTIONS = [
  { id: '5m', label: '5분 전부터 (기본)' },
  { id: '1h', label: '1시간 전부터' },
  { id: '2h', label: '2시간 전부터' },
  { id: 'shift', label: '오늘 근무 시작부터' },
]

export function getFakeStart() {
  try {
    const v = sessionStorage.getItem(START_KEY)
    return FAKE_START_OPTIONS.some((o) => o.id === v) ? v : '5m'
  } catch {
    return '5m'
  }
}
export function setFakeStart(id) {
  try {
    if (id === '5m') sessionStorage.removeItem(START_KEY)
    else sessionStorage.setItem(START_KEY, id)
  } catch {
    // 저장이 막혀 있으면 기본(5분)으로 시작한다
  }
}

// 근무 시작 시각 → 오늘(한국 시간) 그 시각 ms. 운영 기준 '근무조'(예: '주간 1교대 08:30~17:30 …')의 첫 시각
export function shiftStartMs(sheets, now = Date.now()) {
  const row = (sheets?.settings?.rows || []).find((r) => String(r.item) === '근무조')
  const m = /(\d{1,2}):(\d{2})/.exec(String(row?.value ?? '')) || [null, '08', '30']
  const day = Math.floor((now + KST) / (24 * HOUR)) * 24 * HOUR - KST // 오늘 0시(한국)
  return day + Number(m[1]) * HOUR + Number(m[2]) * 60_000
}

/** 고른 시작 시각 → 미리 돌릴 시간(ms). 근무 시작 전이면 기본 5분 */
export function warmupMsFor(start, sheets, now = Date.now()) {
  if (start === '1h') return HOUR
  if (start === '2h') return 2 * HOUR
  if (start === 'shift') {
    const ms = now - shiftStartMs(sheets, now)
    if (ms > DEFAULT_CONFIG.warmupMs) return Math.min(ms, MAX_WARMUP_MS)
  }
  return DEFAULT_CONFIG.warmupMs
}

// 장면 바로가기 (확인·시연용): 주소에 ?scene=이름 → 화면을 열자마자 그 경보 장면.
// 한 번 쓰면 이 탭에서는 새로 고침해도 유지(sessionStorage). ?scene=off 로 끈다
// AGV 이상 심각도(T3-76, control/agvIssues.js)별로 하나씩:
//   stall        진행 없음·이유 모름 → 위험 (현장 확인 순서), 그 뒤로는 이유를 돌아가며
//   stall-error  AGV 오류 actionError(적재·하역 실패) → 위험
//   stall-loaded 작업 막힘 ORDER_CANCELLED_LOADED(적재한 채 취소) → 위험
//   stall-lost   작업 막힘 AGV_LOST(재배정 대기) → 주의
//   stall-cancel 작업 막힘 ORDER_CANCELLED(빈 차 취소) → 알림
//   comm         통신 끊김 경보 (끊길 때 싣고 있으면 위험, 아니면 주의). 20초 뒤 1분 동안
// BF 정지 위험 요약(T3-81)을 단계별로 고정해서 보는 장면 (다른 이상 흉내는 꺼서 장면만 보인다):
//   bf-warning       주의 (여유 1:20)
//   bf-critical      정지 위험·대응 필요 (여유 −0:20, BF 만차)
//   bf-acked         확인함 · 위험 지속 (위험을 확인만 한 상태)
//   bf-cleared       해소
//   bf-unknown       서버 margin_state=UNKNOWN(처음부터, 주의) → 확인 필요
//   bf-unknown-held  UNKNOWN 인데 위험(CRITICAL) 유지 → 확인 필요 · 직전 판정 유지
//   bf-cannot-clear  BF를 비울 수 없음(여유 무한대, 위험)
const SCENE_KEY = 'ontrack.fake.scene'
const now = { stallFirstMs: 0, stallAfterMs: 3000 }
const bf = (bfRiskScene) => ({ bfRiskScene, stallEveryMs: 0, commLossEveryMs: 0 })
export const SCENES = {
  stall: { ...now },
  'stall-error': { ...now, stallReasons: ['ACTION_ERROR'] },
  'stall-loaded': { ...now, stallReasons: ['CANCELLED_LOADED'] },
  'stall-lost': { ...now, stallReasons: ['AGV_LOST'] },
  'stall-cancel': { ...now, stallReasons: ['ORDER_CANCELLED'] },
  comm: { commLossEveryMs: 40000, commLossMs: 60000, stallEveryMs: 0 },
  'bf-warning': bf('warning'),
  'bf-critical': bf('critical'),
  'bf-acked': bf('acked'),
  'bf-cleared': bf('cleared'),
  'bf-unknown': bf('unknown'),
  'bf-unknown-held': bf('unknown-held'),
  'bf-cannot-clear': bf('cannot-clear'),
}
export function fakeSceneConfig(search, store) {
  let name
  try {
    name = new URLSearchParams(search || '').get('scene')
    if (name === 'off') store?.removeItem(SCENE_KEY)
    else if (name && SCENES[name]) store?.setItem(SCENE_KEY, name)
    else name = store?.getItem(SCENE_KEY) ?? null
  } catch {
    return {}
  }
  return SCENES[name] ? { ...SCENES[name] } : {}
}
function sceneFromPage() {
  try {
    return fakeSceneConfig(window.location.search, window.sessionStorage)
  } catch {
    return {}
  }
}

export function getFakeGenerator() {
  if (generator) return Promise.resolve(generator)
  if (!pending) {
    pending = fetchMasterSheets()
      .then((sheets) => {
        const warmupMs = warmupMsFor(getFakeStart(), sheets)
        // 오래 돌리면 출고 차량을 더 남겨야 시간당 생산·이력이 맞는다 (기본은 그대로)
        const config = {
          ...(warmupMs > DEFAULT_CONFIG.warmupMs
            ? { warmupMs, maxDoneVehicles: Math.max(DEFAULT_CONFIG.maxDoneVehicles, 1000) }
            : {}),
          ...sceneFromPage(), // 장면 바로가기 (T3-76)
        }
        generator = createGenerator(sheets, { config })
        return generator
      })
      .finally(() => {
        pending = null
      })
  }
  return pending
}

// 이미 만들어졌으면 돌려주고, 아니면 null (만들지 않는다)
export function peekFakeGenerator() {
  return generator
}

// 테스트용
export function resetFakeGenerator(gen = null) {
  generator = gen
  pending = null
}
