// 보고서 종류들이 같이 쓰는 계산 도구 (T3-72 틀). 순수 함수: 같은 입력이면 같은 결과.
// 규칙은 근무 정리와 같다: 건수 5 미만은 '표본 부족'(MIN_SAMPLE), 못 세면 '집계 없음', 시각은 KST.
import { HOUR, KST_OFFSET_MS, formatKst, inRange, isTime, round1 } from '../report'

/**
 * 같은 차체 번호가 두 번 와도 한 번만 센다 (같은 입력 두 번 = 같은 결과).
 * 중복이면 공정 기록이 더 많은 쪽, 같으면 나중에 온 쪽을 쓴다.
 */
export function dedupeVehicles(list) {
  const by = new Map()
  for (const v of list || []) {
    if (!v || v.bodyNo == null) continue
    const old = by.get(v.bodyNo)
    const size = (x) => (x.steps || []).reduce((n, s) => n + (s.attempts?.length || 0), 0)
    if (!old || size(v) >= size(old)) by.set(v.bodyNo, v)
  }
  return [...by.values()]
}

/** 차량의 재작업 횟수: 서버 값과 공정 회차(round ≥ 2) 중 큰 쪽 (둘 중 하나만 오는 응답이 있다) */
export function reworkCountOf(v) {
  const fromSteps = (v.steps || []).reduce(
    (n, s) => n + (s.attempts || []).filter((a) => a.round > 1).length,
    0,
  )
  return Math.max(Number.isFinite(v.reworkCount) ? v.reworkCount : 0, fromSteps)
}

/** 모든 공정 회차를 {...회차, stepId, bodyNo, spec}로 평평하게 */
export function attemptsOfVehicle(v) {
  return (v.steps || []).flatMap((s) =>
    (s.attempts || []).map((a) => ({ ...a, stepId: s.stepId, bodyNo: v.bodyNo, spec: v.spec })),
  )
}

/**
 * 시간대 칸. 기간이 하루 이하면 1시간, 그보다 길면 6시간 칸(열이 너무 많아지지 않게).
 * 칸은 KST 정시에 맞춘다. 마지막 칸은 기간 끝에서 자르지 않는다(칸 폭은 항상 같다).
 * @returns {{widthMs: number, items: {from: number, to: number, label: string}[]}}
 */
export function bucketsOf(p) {
  const widthMs = p.to - p.from <= 24 * HOUR ? HOUR : 6 * HOUR
  // KST 정시(6시간 칸이면 0·6·12·18시)에 맞춘다
  const start = Math.floor((p.from + KST_OFFSET_MS) / widthMs) * widthMs - KST_OFFSET_MS
  const items = []
  for (let t = start; t < p.to; t += widthMs) {
    const text = formatKst(t) // YYYY-MM-DD HH:mm
    items.push({
      from: t,
      to: t + widthMs,
      label: widthMs === HOUR ? text.slice(11) : text.slice(5),
    })
  }
  return { widthMs, items, start }
}

/** 시각이 든 칸 번호. 칸 밖이면 -1 */
export function bucketIndex(b, ms) {
  if (!isTime(ms)) return -1
  const i = Math.floor((ms - b.start) / b.widthMs)
  return i >= 0 && i < b.items.length ? i : -1
}

/** 평균(소수 1자리). 값이 없으면 null */
export function mean(values) {
  const v = values.filter((x) => Number.isFinite(x))
  return v.length ? round1(v.reduce((a, b) => a + b, 0) / v.length) : null
}

/** 원천 한 줄씩의 받은 상태 (화면 '데이터 출처'와 내려받기 글 공통) */
export function coverageOf(src, labels) {
  return Object.keys(labels).map((k) => ({
    key: k,
    label: labels[k],
    ok: Boolean(src[k]?.ok),
    count: src[k]?.ok ? (src[k].items || []).length : null,
    error: src[k]?.ok ? null : (src[k]?.error ?? '조회하지 않음'),
  }))
}

/** 원천이 성공이면 목록, 실패·없음이면 null */
export const itemsOf = (src, key) => (src?.[key]?.ok ? src[key].items || [] : null)

/** 기준정보 시트의 행 목록. 시트가 없으면 [] (master 원천 = [{name, rows}]) */
export function sheetRows(masterItems, name) {
  return (masterItems || []).find((s) => s?.name === name)?.rows || []
}

/**
 * 구역 정보표: {zoneId → {name, seq, type, cycleSec}}. cycle_sec가 숫자가 아니면(예: S4 '사양별 셀과 같음') null.
 */
export function zoneTable(masterItems) {
  const out = {}
  for (const r of sheetRows(masterItems, 'zones')) {
    const cycle = Number(r.cycle_sec)
    out[String(r.zone_id)] = {
      name: String(r.zone_name ?? r.zone_id),
      seq: Number.isFinite(Number(r.seq)) ? Number(r.seq) : 999,
      type: r.zone_type ?? null,
      cycleSec: Number.isFinite(cycle) && cycle > 0 ? cycle : null,
    }
  }
  return out
}

/** 구역 번호 순서(기준정보 seq)로 정렬하는 비교 함수. 모르는 구역은 뒤로, 같으면 이름순 */
export const byZoneOrder = (zones) => (a, b) =>
  (zones[a]?.seq ?? 999) - (zones[b]?.seq ?? 999) || String(a).localeCompare(String(b))

/** 'M3 크래시패드·헤드라이닝' → 'M3 크래시패드·헤드…' (좁은 칸용). 이름이 없으면 번호만 */
export function zoneLabel(zones, id, max = 12) {
  const name = zones[id]?.name
  if (!name) return String(id)
  const full = `${id} ${name}`
  return full.length > max ? `${full.slice(0, max - 1)}…` : full
}

/** 기준정보 NG 사유 {코드 → 이름} */
export function ngCodeNames(masterItems) {
  const out = {}
  for (const r of sheetRows(masterItems, 'codes'))
    if (r.code_group === 'NG 사유') out[String(r.code)] = String(r.code_name ?? r.code)
  return out
}

/** 보고서 머리 공통 부분 */
export function reportHead({ period, now, stamps }) {
  const times = stamps.filter((t) => isTime(t) && t <= now)
  return {
    period: { from: period.from, to: period.to, label: period.label },
    generatedAt: now,
    latestDataAt: times.length ? Math.max(...times) : null,
  }
}

export { inRange }
