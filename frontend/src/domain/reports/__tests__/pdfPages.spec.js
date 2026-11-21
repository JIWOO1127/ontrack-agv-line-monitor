// PDF 쪽 나눔 (T3-99): 긴 보고서 그림을 카드 중간에서 되도록 자르지 않고 쪽으로 나눈다. 순수 함수.
import { describe, expect, it } from 'vitest'
import { planPageBreaks } from '../pdfPages'

// 모든 쪽이 빈틈·겹침 없이 처음부터 끝까지 이어지는지
function expectContiguous(pages, total) {
  expect(pages[0][0]).toBe(0)
  expect(pages.at(-1)[1]).toBe(total)
  for (let i = 1; i < pages.length; i++) expect(pages[i][0]).toBe(pages[i - 1][1])
  for (const [a, b] of pages) expect(b).toBeGreaterThan(a)
}

describe('planPageBreaks', () => {
  it('한 쪽에 들어가면 한 쪽', () => {
    expect(planPageBreaks(800, 1000, [300, 600])).toEqual([[0, 800]])
  })

  it('쪽 높이를 넘으면, 그 안에 있는 가장 아래쪽 카드 경계에서 자른다', () => {
    // 쪽 높이 1000: 경계 400·700·950 중 950이 마지막으로 들어간다
    const pages = planPageBreaks(1800, 1000, [400, 700, 950, 1300])
    expect(pages[0]).toEqual([0, 950])
    expect(pages[1]).toEqual([950, 1800])
    expectContiguous(pages, 1800)
  })

  it('다음 쪽도 같은 규칙으로 이어진다', () => {
    const pages = planPageBreaks(3200, 1000, [900, 1800, 2700])
    expect(pages).toEqual([
      [0, 900],
      [900, 1800],
      [1800, 2700],
      [2700, 3200],
    ])
  })

  it('경계가 너무 위라서 쪽이 휑해지면(40% 미만) 그 경계는 쓰지 않고 쪽 높이에서 자른다', () => {
    const pages = planPageBreaks(1500, 1000, [200])
    expect(pages[0]).toEqual([0, 1000])
    expectContiguous(pages, 1500)
  })

  it('카드 하나가 쪽보다 길면(쓸 경계가 없으면) 쪽 높이에서 그냥 자른다', () => {
    const pages = planPageBreaks(2500, 1000, [])
    expect(pages).toEqual([
      [0, 1000],
      [1000, 2000],
      [2000, 2500],
    ])
  })

  it('경계가 쪽 시작과 같거나 쪽 밖이면 무시한다 (빈 쪽이 생기지 않는다)', () => {
    const pages = planPageBreaks(2200, 1000, [0, 1000, 1000, 1500, 5000])
    expectContiguous(pages, 2200)
    expect(pages[0]).toEqual([0, 1000]) // 1000은 limit과 같아서 그 자리에서 자름
  })

  it('경계가 정렬돼 있지 않아도, 중복돼 있어도 같은 결과', () => {
    const a = planPageBreaks(1800, 1000, [950, 400, 700, 950, 1300])
    const b = planPageBreaks(1800, 1000, [400, 700, 950, 1300])
    expect(a).toEqual(b)
  })

  it('같은 입력을 두 번 넣어도 같다', () => {
    const args = [4100, 1000, [450, 980, 1700, 2900]]
    expect(planPageBreaks(...args)).toEqual(planPageBreaks(...args))
  })

  it('높이가 0 이하이거나 쪽 높이가 0 이하면 쪽이 없다', () => {
    expect(planPageBreaks(0, 1000, [])).toEqual([])
    expect(planPageBreaks(-5, 1000, [])).toEqual([])
    expect(planPageBreaks(1000, 0, [])).toEqual([])
    expect(planPageBreaks(1000, -1, [])).toEqual([])
    expect(planPageBreaks(Number.NaN, 1000, [])).toEqual([])
  })

  it('소수 경계는 정수로 내려서 쓴다 (캔버스 좌표)', () => {
    const pages = planPageBreaks(1800, 1000, [950.7])
    expect(pages[0]).toEqual([0, 950])
    expectContiguous(pages, 1800)
  })
})
