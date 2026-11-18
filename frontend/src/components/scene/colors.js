// 3D 색과 상태 → 색 결정 (순수 함수, three 없이 시험 가능).
// 원칙: 공장·설비는 흰색. 색은 AGV·운송물·경보에만. 정상 상태는 색을 쓰지 않는다.
// 값은 src/styles/tokens.css 변수와 같게 둔다 (three 재질은 CSS 변수를 못 읽음).

export const COLORS = {
  agvPart: '#2D6BB5', // 부품 AGV 본체 (--agv-part)
  agvBody: '#6A4FA3', // 차체 AGV 본체 (--agv-body)
  critical: '#D23C3C', // --critical
  warning: '#E39B2D', // --warning
  unknown: '#8B8B85', // --unknown
  select: '#1C1C1A', // 선택 강조 (--select)
  // 정적 요소 (흰색 계열만)
  floor: '#E6E6E2',
  ground: '#D9D9D4', // --bg-scene
  equipment: '#FBFBF9',
  edge: '#B8B8B2',
  aisleLine: '#FFFFFF',
  bodyOnLine: '#C4C4BE', // 라인 위 차체(제품): 흰 설비와 구분되는 회색
  conveyorRun: '#A3A39D', // 흐르는 컨베이어 윗면 (T3-59, ISA-101식 가동 = 채움). 멈추면 equipment(흰색). 라인 위 차체보다 진하게
  flowArrowRun: '#FFFFFF', // 흐르는 컨베이어 위 화살표 (진한 윗면 위 흰색)
  bodyEdge: '#5F5F5A',
  rack: '#9A9A94', // AGV 위 카트·받침
}

export const AGV_KIND = {
  PART: { label: '부품 AGV', color: COLORS.agvPart },
  BODY: { label: '차체 AGV', color: COLORS.agvBody },
}

export const agvColor = (kind) => AGV_KIND[kind]?.color || COLORS.agvPart

// 설비·구역 상태 글자
export const STATE_LABEL = {
  RUN: '가동',
  IDLE: '대기',
  STOP: '정지',
  DOWN: '고장',
  STARVED: '결품',
  BLOCKED: '막힘',
  UNKNOWN: '알 수 없음',
}

// 상태 → 경보 단계. 정상(가동·대기)은 null
export function stateTone(state) {
  if (state === 'DOWN') return 'critical'
  if (state === 'STOP' || state === 'STARVED' || state === 'BLOCKED') return 'warning'
  if (state === 'UNKNOWN') return 'unknown'
  return null
}

// 여러 상태 중 가장 나쁜 것. 모르는 값은 건너뜀, 없으면 null
const WORST = ['DOWN', 'STOP', 'BLOCKED', 'STARVED', 'UNKNOWN', 'IDLE', 'RUN']
export function worstState(states) {
  let best = null
  for (const s of states || []) {
    const i = WORST.indexOf(s)
    if (i >= 0 && (best == null || i < WORST.indexOf(best))) best = s
  }
  return best
}

// '#RRGGBB' 두 색을 t(0~1)만큼 섞음
export function mixHex(a, b, t) {
  const p = (h) => [1, 3, 5].map((i) => parseInt(h.slice(i, i + 2), 16))
  const x = p(a)
  const y = p(b)
  const k = Math.min(1, Math.max(0, t))
  return `#${x
    .map((v, i) =>
      Math.round(v + (y[i] - v) * k)
        .toString(16)
        .padStart(2, '0'),
    )
    .join('')
    .toUpperCase()}`
}

// 설비(구역) 3D 색: 정상 흰색, DOWN 빨강, STOP·STARVED·BLOCKED 주황, UNKNOWN 회색
const TONE_COLOR = {
  critical: mixHex(COLORS.equipment, COLORS.critical, 0.8),
  warning: mixHex(COLORS.equipment, COLORS.warning, 0.8),
  unknown: '#BDBDB7',
}
export function equipColor(state) {
  return toneColor(stateTone(state))
}
// 톤(critical·warning·unknown·null) → 3D 색. 상태 글자와 색을 따로 정할 때(계획 정지 등) 쓴다
export function toneColor(tone) {
  return TONE_COLOR[tone] || COLORS.equipment
}

// 통신 끊김이면 같은 밝기의 회색 ('#RRGGBB' → '#RRGGBB')
export function grayOf(hex) {
  const [r, g, b] = [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16) / 255)
  const l = (Math.max(r, g, b) + Math.min(r, g, b)) / 2
  const v = Math.round(l * 255)
    .toString(16)
    .padStart(2, '0')
    .toUpperCase()
  return `#${v}${v}${v}`
}
