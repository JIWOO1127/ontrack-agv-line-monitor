// PDF 내려받기 (T3-99): 화면을 캡처용 복사본으로 만드는 부분. 실제 그림 찍기·PDF 만들기는 브라우저 캔버스가 필요해서 여기서는 보지 않는다.
import { afterEach, describe, expect, it } from 'vitest'
import { prepareCapture } from '../pdfExport'

function dom() {
  document.body.innerHTML = `
    <div id="screen">
      <header id="head" class="page-head"><h1>공정 병목</h1><span class="meta">조회 범위</span></header>
      <div id="body" class="rp-body">
        <section class="card" id="c1"><h2>카드 1</h2><button class="pv-btn" type="button">다시 만들기</button></section>
        <section class="card rp-noprint" id="ai"><h2>AI 해석</h2><button class="pv-btn" type="button">AI 해석 만들기</button></section>
        <section class="card" id="c2">
          <textarea id="memo"></textarea>
          <input id="chk" type="checkbox" />
          <svg id="chart" width="100" height="40"><rect id="bar" width="50" height="10" /></svg>
        </section>
        <details class="card" id="limits"><summary>데이터 출처와 한계</summary><p>한계 문장</p></details>
      </div>
    </div>`
  const get = (id) => document.getElementById(id)
  get('memo').value = '메모 내용' // 사용자가 입력한 값(속성이 아니라 값)
  get('chk').checked = true
  return { head: get('head'), body: get('body'), get }
}

describe('prepareCapture', () => {
  afterEach(() => {
    document.body.innerHTML = ''
  })

  it('머리와 본문을 복사해 화면 밖 캡처용 칸(폭 고정, 높이 자동)에 둔다', () => {
    const { head, body } = dom()
    const { root } = prepareCapture(head, body)
    expect(document.body.contains(root)).toBe(true)
    expect(root.classList.contains('rp-page')).toBe(true) // 보고서 스타일(.rp-page 아래 규칙)이 그대로 먹게
    expect(root.style.width).toBe('1100px')
    expect(root.style.height).toBe('auto')
    expect(root.style.overflow).toBe('visible')
    expect(root.querySelector('h1').textContent).toBe('공정 병목')
    expect(root.querySelectorAll('.card').length).toBeGreaterThan(0)
  })

  it('화면 원본은 건드리지 않는다 (복사본만 바꾼다)', () => {
    const { head, body, get } = dom()
    prepareCapture(head, body)
    expect(get('c1').querySelector('.pv-btn')).not.toBeNull()
    expect(get('ai')).not.toBeNull()
    expect(get('limits').open).toBe(false)
    expect(document.querySelectorAll('#head').length).toBe(1) // 복사본에는 id가 겹치지 않게 지운다
  })

  it('종이에 필요 없는 버튼과 인쇄 제외 칸(AI 해석을 안 만든 경우)은 뺀다', () => {
    const { head, body } = dom()
    const { root } = prepareCapture(head, body)
    expect(root.querySelectorAll('.pv-btn').length).toBe(0)
    expect(root.querySelector('.rp-noprint')).toBeNull()
    expect(root.textContent).not.toContain('AI 해석')
  })

  it('접힌 "데이터 출처와 한계"는 펴서 담는다', () => {
    const { head, body } = dom()
    const { root } = prepareCapture(head, body)
    expect(root.querySelector('details').open).toBe(true)
  })

  it('접는 칸의 제목(summary)은 목록 표시 없이 그린다 (그림으로 찍을 때 "1."이 붙는다)', () => {
    const { head, body } = dom()
    const { root } = prepareCapture(head, body)
    const summary = root.querySelector('summary')
    expect(summary.style.display).toBe('block')
    expect(summary.style.listStyle).toBe('none')
  })

  it('사용자가 입력한 값(메모 글, 체크)을 복사본에 옮긴다', () => {
    const { head, body } = dom()
    const { root } = prepareCapture(head, body)
    expect(root.querySelector('textarea').value).toBe('메모 내용')
    expect(root.querySelector('input[type=checkbox]').checked).toBe(true)
  })

  it('SVG 차트도 복사해 담는다 (그림 속 색은 계산된 값으로 박아 넣는다)', () => {
    const { head, body } = dom()
    const { root } = prepareCapture(head, body)
    const bar = root.querySelector('svg rect')
    expect(bar).not.toBeNull()
    expect(bar.style.fill).not.toBeUndefined()
  })

  it('쪽 나눌 후보 위치(카드 위쪽 경계)를 돌려준다', () => {
    const { head, body } = dom()
    const { root, breakCandidates } = prepareCapture(head, body)
    const cands = breakCandidates()
    expect(Array.isArray(cands)).toBe(true)
    expect(cands.length).toBe(root.querySelectorAll('.card').length)
    for (const c of cands) expect(Number.isFinite(c)).toBe(true)
  })

  it('cleanup하면 캡처용 칸을 지운다 (여러 번 불러도 괜찮다)', () => {
    const { head, body } = dom()
    const { root, cleanup } = prepareCapture(head, body)
    cleanup()
    cleanup()
    expect(document.body.contains(root)).toBe(false)
  })
})
