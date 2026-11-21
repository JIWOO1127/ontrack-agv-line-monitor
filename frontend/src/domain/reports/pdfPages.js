// PDF 쪽 나눔 (T3-99). 순수 함수.
// 보고서 화면을 한 장의 긴 그림으로 찍은 뒤 A4 쪽으로 자를 때, 카드 중간에서 되도록 자르지 않게 자를 위치를 정한다.

const MIN_FILL = 0.4 // 쪽의 이만큼은 채워야 그 앞 경계에서 자른다 (너무 일찍 자르면 쪽이 휑해진다)

/**
 * 긴 그림(높이 totalH)을 쪽(높이 pageH)으로 나눈다. 높이는 모두 같은 단위(캔버스 px)다.
 * 한 쪽 안에 들어가는 카드 위쪽 경계(candidates) 중 가장 아래쪽에서 자르고,
 * 쓸 경계가 없으면(카드 하나가 쪽보다 길면) 쪽 높이에서 그냥 자른다.
 * @param {number} totalH
 * @param {number} pageH
 * @param {number[]} [candidates] 카드 위쪽 경계 위치 (순서·중복 상관없음)
 * @returns {Array<[number, number]>} 쪽마다 [시작, 끝). 이어서 처음부터 끝까지 빈틈·겹침이 없다
 */
export function planPageBreaks(totalH, pageH, candidates = []) {
  if (!(totalH > 0) || !(pageH > 0)) return []
  const cuts = [...new Set(candidates.filter(Number.isFinite).map(Math.floor))].sort(
    (a, b) => a - b,
  )
  const pages = []
  let start = 0
  while (start < totalH) {
    const limit = start + pageH
    if (limit >= totalH) {
      pages.push([start, totalH])
      break
    }
    // 이 쪽을 MIN_FILL 이상 채우면서 limit 안에 있는 가장 아래쪽 경계
    const min = start + pageH * MIN_FILL
    let end = limit
    for (const c of cuts) if (c > min && c <= limit) end = c
    pages.push([start, end])
    start = end
  }
  return pages
}
