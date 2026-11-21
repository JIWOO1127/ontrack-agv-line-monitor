import { describe, expect, it } from 'vitest'
import { code128Bars, code128Svg, code128Values } from '../code128'

// 폭 열(막대·빈칸 번갈아) 펼치기: 모듈마다 1(막대)/0(빈칸)
function modules(text) {
  const { bars, width } = code128Bars(text)
  const out = Array(width).fill(0)
  for (const b of bars) for (let i = 0; i < b.w; i++) out[b.x + i] = 1
  return out
}

describe('Code 128 B 인코딩', () => {
  it('알려진 값: 위키백과 예 PJJ123C 의 체크섬 (B 시작이면 55)', () => {
    // A 시작이면 (103 + 878-103) % 103 = 54, 시작 값만 바뀌어 B 는 55
    const v = code128Values('PJJ123C')
    expect(v[0]).toBe(104)
    expect(v.slice(1, 8)).toEqual([48, 42, 42, 17, 18, 19, 35])
    expect(v[8]).toBe(55)
    expect(v[9]).toBe(106)
  })

  it('차체 번호 PV5-261118-0003: 시작·글자·체크섬·끝', () => {
    const v = code128Values('PV5-261118-0003')
    expect(v).toHaveLength(1 + 15 + 1 + 1)
    // 손으로 계산: 104 + Σ(값×자리) mod 103
    const chars = [...'PV5-261118-0003'].map((c) => c.charCodeAt(0) - 32)
    const sum = 104 + chars.reduce((a, x, i) => a + x * (i + 1), 0)
    expect(v[16]).toBe(sum % 103)
  })

  it('모듈 수는 11 × (시작+글자+체크섬) + 끝 13', () => {
    for (const text of ['0', 'PV5-261118-0003', 'A b']) {
      const { width } = code128Bars(text)
      expect(width).toBe(11 * (text.length + 2) + 13)
    }
  })

  it('시작 B 패턴 211214 → 막대 2 · 빈칸 1 · 막대 1 · 빈칸 2 · 막대 1 · 빈칸 4', () => {
    expect(modules('0').slice(0, 11)).toEqual([1, 1, 0, 1, 0, 0, 1, 0, 0, 0, 0])
  })

  it('끝 패턴은 막대로 끝난다(2 3 3 1 1 1 2)', () => {
    const m = modules('0')
    expect(m.slice(-13)).toEqual([1, 1, 0, 0, 0, 1, 1, 1, 0, 1, 0, 1, 1])
  })

  it('다른 값은 다른 막대 (패턴 표 오타 방지)', () => {
    const seen = new Set()
    for (let c = 32; c < 127; c++) seen.add(modules(String.fromCharCode(c)).join(''))
    expect(seen.size).toBe(95)
  })

  it('값이 비었거나 쓸 수 없는 글자면 오류', () => {
    expect(() => code128Values('')).toThrow('쓸 값이 없습니다')
    expect(() => code128Values(null)).toThrow('쓸 값이 없습니다')
    expect(() => code128Values('차체')).toThrow('쓸 수 없는 글자')
    expect(() => code128Values('A\nB')).toThrow('쓸 수 없는 글자')
  })

  it('SVG 한 개: 막대 개수·여백·접근성 이름', () => {
    const svg = code128Svg('PV5-261118-0003')
    expect(svg.startsWith('<svg')).toBe(true)
    expect(svg).toContain('aria-label="PV5-261118-0003"')
    // 흰 바탕 rect 1 + 막대
    const rects = svg.match(/<rect /g).length
    expect(rects).toBe(1 + code128Bars('PV5-261118-0003').bars.length)
    expect(svg).toContain(`viewBox="0 0 ${code128Bars('PV5-261118-0003').width + 20} 40"`)
  })
})
