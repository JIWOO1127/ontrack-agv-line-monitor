// 보고서 SVG 차트 공통 도구 (T3-72). 의존성 없음.

/** 0부터 max를 덮는 보기 좋은 눈금(1·2·5×10^n), 4~5개 안팎 */
export function niceTicks(max, target = 4) {
  if (!(max > 0)) return [0, 1]
  const raw = max / target
  const pow = 10 ** Math.floor(Math.log10(raw))
  const step = [1, 2, 5, 10].map((m) => m * pow).find((s) => s >= raw) ?? 10 * pow
  const top = Math.ceil(max / step) * step
  const ticks = []
  for (let v = 0; v <= top + step / 2; v += step) ticks.push(Math.round(v * 1e6) / 1e6)
  return ticks
}

/** 세로 막대: 위쪽(데이터 끝)만 둥근 사각형 경로 */
export function topRoundedBar(x, y, w, h, r = 4) {
  if (h <= 0 || w <= 0) return ''
  const rr = Math.min(r, h, w / 2)
  return `M${x},${y + h}V${y + rr}Q${x},${y} ${x + rr},${y}H${x + w - rr}Q${x + w},${y} ${x + w},${y + rr}V${y + h}Z`
}

/** 가로 막대: 오른쪽(데이터 끝)만 둥근 사각형 경로 */
export function rightRoundedBar(x, y, w, h, r = 4) {
  if (h <= 0 || w <= 0) return ''
  const rr = Math.min(r, w, h / 2)
  return `M${x},${y}H${x + w - rr}Q${x + w},${y} ${x + w},${y + rr}V${y + h - rr}Q${x + w},${y + h} ${x + w - rr},${y + h}H${x}Z`
}

export const fmt = (v) => (Number.isInteger(v) ? String(v) : String(Math.round(v * 10) / 10))
