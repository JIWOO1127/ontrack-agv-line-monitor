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

export function getFakeGenerator() {
  if (generator) return Promise.resolve(generator)
  if (!pending) {
    pending = fetchMasterSheets()
      .then((sheets) => {
        const warmupMs = warmupMsFor(getFakeStart(), sheets)
        // 오래 돌리면 출고 차량을 더 남겨야 시간당 생산·이력이 맞는다 (기본은 그대로)
        const config =
          warmupMs > DEFAULT_CONFIG.warmupMs
            ? { warmupMs, maxDoneVehicles: Math.max(DEFAULT_CONFIG.maxDoneVehicles, 1000) }
            : undefined
        generator = createGenerator(sheets, config ? { config } : {})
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
