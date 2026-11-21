// 서버 시각 파라미터: ISO-8601 오프셋 포함(docs/api/line-margins.md). 실행 PC 시간대와 관계없이 KST(+09:00)로 만든다
const KST_MS = 9 * 3600_000
const DAY_MS = 24 * 3600_000
const pad = (n) => String(n).padStart(2, '0')

/** ms → '2026-11-21T09:30:05+09:00' */
export function kstIso(ms) {
  const d = new Date(ms + KST_MS)
  return (
    `${d.getUTCFullYear()}-${pad(d.getUTCMonth() + 1)}-${pad(d.getUTCDate())}` +
    `T${pad(d.getUTCHours())}:${pad(d.getUTCMinutes())}:${pad(d.getUTCSeconds())}+09:00`
  )
}

/** 오늘(KST) [00:00, 다음 날 00:00) → [fromMs, toMs] */
export function kstDayRange(nowMs) {
  const start = Math.floor((nowMs + KST_MS) / DAY_MS) * DAY_MS - KST_MS
  return [start, start + DAY_MS]
}
