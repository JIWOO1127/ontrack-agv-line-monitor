// Code 128 B 바코드 (T3-102). 라이브러리 없이 SVG로 그린다. 순수 함수.
// 값 0~106 각각의 막대·빈칸 폭 패턴(막대, 빈칸, 막대, 빈칸, 막대, 빈칸 순서의 6자리). 값 106(끝)만 7자리.
const PATTERNS = [
  '212222', '222122', '222221', '121223', '121322', '131222', '122213', '122312',
  '132212', '221213', '221312', '231212', '112232', '122132', '122231', '113222',
  '123122', '123221', '223211', '221132', '221231', '213212', '223112', '312131',
  '311222', '321122', '321221', '312212', '322112', '322211', '212123', '212321',
  '232121', '111323', '131123', '131321', '112313', '132113', '132311', '211313',
  '231113', '231311', '112133', '112331', '132131', '113123', '113321', '133121',
  '313121', '211331', '231131', '213113', '213311', '213131', '311123', '311321',
  '331121', '312113', '312311', '332111', '314111', '221411', '431111', '111224',
  '111422', '121124', '121421', '141122', '141221', '112214', '112412', '122114',
  '122411', '142112', '142211', '241211', '221114', '413111', '241112', '134111',
  '111242', '121142', '121241', '114212', '124112', '124211', '411212', '421112',
  '421211', '212141', '214121', '412121', '111143', '111341', '131141', '114113',
  '114311', '411113', '411311', '113141', '114131', '311141', '411131', '211412',
  '211214', '211232', '2331112',
] // prettier-ignore

const START_B = 104
const STOP = 106
const QUIET = 10 // 양쪽 여백(모듈 수). 규격 최소값

/** 글자 → 코드 값 열(시작 B, 글자들, 체크섬, 끝). 쓸 수 없는 글자(공백~~ 밖)는 오류 */
export function code128Values(text) {
  const s = String(text ?? '')
  if (!s) throw new Error('바코드에 쓸 값이 없습니다')
  const values = [START_B]
  for (const ch of s) {
    const v = ch.codePointAt(0) - 32
    if (v < 0 || v > 94) throw new Error(`Code 128 B로 쓸 수 없는 글자: ${ch}`)
    values.push(v)
  }
  // 체크섬: 시작 값 + (글자 값 × 자리 번호, 1부터) 의 합을 103으로 나눈 나머지
  let sum = START_B
  for (let i = 1; i < values.length; i++) sum += values[i] * i
  values.push(sum % 103, STOP)
  return values
}

/** 값 열 → 막대 목록 [{ x, w }] (모듈 단위, 여백 제외)와 전체 폭 */
export function code128Bars(text) {
  const bars = []
  let x = 0
  for (const v of code128Values(text)) {
    let bar = true
    for (const digit of PATTERNS[v]) {
      const w = Number(digit)
      if (bar) bars.push({ x, w })
      x += w
      bar = !bar
    }
  }
  return { bars, width: x }
}

/**
 * SVG 한 개를 문자열로. 폭·높이는 모듈 단위 viewBox라 CSS로 크기를 정한다.
 * @param {string} text
 * @param {{ height?: number }} [opt] height: 막대 높이(모듈 수)
 */
export function code128Svg(text, { height = 40 } = {}) {
  const { bars, width } = code128Bars(text)
  const total = width + QUIET * 2
  const rects = bars.map(
    (b) => `<rect x="${b.x + QUIET}" y="0" width="${b.w}" height="${height}"/>`,
  )
  return (
    `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${total} ${height}" ` +
    `preserveAspectRatio="none" role="img" aria-label="${escapeAttr(text)}" shape-rendering="crispEdges">` +
    `<rect x="0" y="0" width="${total}" height="${height}" fill="#fff"/>` +
    `<g fill="#000">${rects.join('')}</g></svg>`
  )
}

const escapeAttr = (s) =>
  String(s).replace(
    /[&<>"']/g,
    (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c],
  )
