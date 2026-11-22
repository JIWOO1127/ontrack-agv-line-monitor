// 가짜 모드(VITE_API_MODE=fake) 정지 위험 여유시간 이력·원인 집계. 서버 응답 모양(snake_case) 그대로 (docs/api/line-margins.md)
// 값은 docs 예시 행을 쓰고, 30분 주기로 같은 모양이 되풀이된다. 시각(5초 칸)만으로 값이 정해지므로
// 같은 기간이면 같은 결과이고, 기간이 밀려도 같은 칸의 값은 같다(그래프가 옆으로 흐른다).
import { kstIso } from '../kstTime'

const BUCKET_MS = 5000
const CYCLE = 360 // 5초 × 360 = 30분

// docs 예시 1행(NUMBER, CELL_FULL)과 2행(CANNOT_CLEAR, AGV_SHORTAGE)의 계산 값
const NUMBER_ROW = {
  primary_cause: 'CELL_FULL',
  t_full_s: 176,
  t_clear_s: 120,
  eta_agv_s: 18,
  eta_cell_s: 120,
  bf_occupied: 1,
}
const CANNOT_CLEAR_ROW = {
  margin_s: null,
  margin_state: 'CANNOT_CLEAR',
  level: 'CRITICAL',
  primary_cause: 'AGV_SHORTAGE',
  t_full_s: 52,
  t_clear_s: null,
  eta_agv_s: null,
  eta_cell_s: 0,
  bf_occupied: 2,
}

// 주기 안의 칸 번호 k, 주기 번호 n → 행(없으면 null = 빈칸)
// 여유시간 분석 페이지(T3-107)용: 주기마다 정지 위험 구간 2개(1시간 4개), 결정 원인 3종이 보이게
// - 짧은 골(k 40~99): 여유 < 0 이 약 1분 30초. 원인은 짝수 주기 목적 셀 만차, 홀수 주기 AGV 진행 없음
// - 긴 구간(k 172~203): 여유 < 0 에서 비움 불가로 이어진다. 비움 불가의 원인은 셀 고장
function rowAt(k, n) {
  const number = (m, primaryCause = NUMBER_ROW.primary_cause) => ({
    ...NUMBER_ROW,
    primary_cause: primaryCause,
    margin_s: m,
    margin_state: 'NUMBER',
    level: m < 0 ? 'CRITICAL' : m < 124 ? 'WARNING' : null,
  })
  if (k >= 40 && k < 100) {
    // 300 − 2k 위에 삼각형 골(가장 깊은 곳 k 70, −72초)
    const dip = 8 * Math.min(k - 40, 99 - k)
    return number(300 - 2 * k - dip, n % 2 === 0 ? 'CELL_FULL' : 'AGV_STALLED')
  }
  if (k < 120) return number(k === 119 ? 56 : 300 - 2 * k) // 10분: 여유가 천천히 줄어 docs 예시 56초로
  if (k < 144) return null // 2분: 행 없음(통신 끊김 등)
  if (k < 180) return number(Math.floor(120 - (k - 144) * 4.4)) // 3분: 주의 → 정지 위험(−34초까지)
  if (k < 204)
    return { ...CANNOT_CLEAR_ROW, primary_cause: 'CELL_FAULT', eta_agv_s: 18, eta_cell_s: null } // 2분: 비움 불가(셀 고장)
  if (k < 240) return number(20 + (k - 204) * 5) // 3분: 회복
  if (k < 264) return { ...NUMBER_ROW, margin_s: null, margin_state: 'UNKNOWN', level: 'WARNING' } // 2분: 판단 불가
  if (k < 300) return number(200 - (k - 264)) // 3분
  return {
    margin_s: null,
    margin_state: 'NO_RISK',
    level: null,
    primary_cause: null,
    t_full_s: null,
    t_clear_s: 0,
    eta_agv_s: 0,
    eta_cell_s: 0,
    bf_occupied: 0,
  } // 5분: 라인에 차가 없어 만차 위험 없음
}

export function fakeLineMargins(fromMs, toMs) {
  const items = []
  for (let t = Math.ceil(fromMs / BUCKET_MS) * BUCKET_MS; t < toMs; t += BUCKET_MS) {
    const k = (((t / BUCKET_MS) % CYCLE) + CYCLE) % CYCLE
    const n = Math.abs(Math.floor(t / BUCKET_MS / CYCLE)) // 주기 번호(시각만으로 정해진다)
    const r = rowAt(k, n)
    if (r) items.push({ at: kstIso(t), ...r })
  }
  return { items, total: items.length }
}

// docs 예시 그대로 (정렬: 건수 내림차순, 같으면 이름순)
export function fakeLineStopCauses(fromMs, toMs) {
  return {
    from: kstIso(fromMs),
    to: kstIso(toMs),
    stop_risk: [
      {
        primary_cause: 'CELL_FAULT',
        count: 2,
        total_duration_s: 400,
        min_margin_s: null,
        min_margin_state: 'CANNOT_CLEAR',
      },
      {
        primary_cause: 'AGV_STALLED',
        count: 1,
        total_duration_s: 50,
        min_margin_s: -1,
        min_margin_state: 'NUMBER',
      },
    ],
    warning_only: [
      {
        primary_cause: 'AGV_SHORTAGE',
        count: 2,
        total_duration_s: 60,
        min_margin_s: 0,
        min_margin_state: 'NUMBER',
      },
    ],
  }
}
