// 공통 헤더 계산 (화면 설계서 §1, 목업 FE-COM-03·04). 순수 함수: 스토어 값만 읽는다.

const MAIN_LINE = ['IN', 'M1', 'M2', 'M3', 'M4', 'M5']

/**
 * 바디번호 찾기: 전체 번호(대소문자 무시)가 먼저, 아니면 끝이 같은 번호(예: '0003', '261116-0003').
 * 돌려주는 값: { bodyNo } 하나로 정해짐 | { candidates: [...] } 여러 개 | { bodyNo: null } 없음
 */
/**
 * 차체 번호 전체(예 PV5-261118-0003)인가. 바코드 스캐너가 "번호 + Enter"로 넣는 값을 알아보는 데 쓴다 (T3-102).
 * 뒷자리만(0003) 넣은 검색은 해당하지 않는다.
 */
export function isFullBodyNo(text) {
  return /^[A-Za-z0-9]+-\d{6}-\d{4,}$/.test(String(text ?? '').trim())
}

export function findVehicle(vehicles, text) {
  const q = String(text ?? '')
    .trim()
    .toUpperCase()
  if (!q) return { bodyNo: null }
  const list = Object.values(vehicles || {})
    .map((v) => v?.bodyNo)
    .filter(Boolean)
  const exact = list.find((no) => no.toUpperCase() === q)
  if (exact) return { bodyNo: exact }
  const ends = list.filter((no) => no.toUpperCase().endsWith(q))
  if (ends.length === 1) return { bodyNo: ends[0] }
  if (ends.length > 1) return { bodyNo: null, candidates: ends.sort() }
  return { bodyNo: null }
}

/**
 * 메인 라인 상태: 한 구역이라도 막힘이면 막힘, 정지면 정지, 모두 가동이면 가동. 받은 구역이 없으면 null.
 * BF: 점유 칸 / 전체 칸 (모르면 null)
 */
export function lineSummary(zones) {
  const byId = zones || {}
  const main = MAIN_LINE.map((id) => byId[id]).filter(Boolean)
  let state = null
  if (main.length) {
    if (main.some((z) => z.state === 'BLOCKED')) state = 'BLOCKED'
    else if (main.some((z) => z.state === 'STOP')) state = 'STOP'
    else if (main.every((z) => z.state === 'RUN' || z.state === 'IDLE')) state = 'RUN'
    else state = 'UNKNOWN'
  }
  const bf = byId.BF
  return {
    state,
    bfUsed: bf?.bufferUsed ?? null,
    bfCapacity: bf?.bufferCapacity ?? null,
  }
}

/**
 * UPH (목업 FE-COM-04 "UPH 29.0/29"): 최근 1시간 안에 출고(DONE)한 차량 수 / 정격 시간당 생산(기준정보 운영 기준).
 * 화면이 받은 차량 목록 기준이라 화면을 연 지 1시간이 안 됐으면 실제보다 작게 나온다.
 */
export const UPH_WINDOW_MS = 3600_000
export function uphSummary(vehicles, targetUph, now = Date.now()) {
  let actual = 0
  for (const v of Object.values(vehicles || {})) {
    const t = v?.finishedAt
    if (v?.status === 'DONE' && Number.isFinite(t) && t <= now && now - t < UPH_WINDOW_MS) actual++
  }
  return { actual, target: Number.isFinite(targetUph) ? targetUph : null }
}
