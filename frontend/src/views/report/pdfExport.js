// 보고서 화면을 PDF 파일로 바로 내려받는다 (T3-99).
// 화면(머리 + 본문)을 복사해 화면 밖에서 한 장의 긴 그림으로 찍고(html2canvas), A4 쪽으로 잘라 PDF로 묶는다(jsPDF).
// 그림으로 만들기 때문에 한글·차트가 화면 그대로 나오지만 글자를 선택·검색할 수는 없다.
// 두 라이브러리는 무거워서 버튼을 눌렀을 때만 불러온다(import()).
import { planPageBreaks } from '@/domain/reports/pdfPages'

export const CAPTURE_WIDTH = 1100 // css px. 화면 크기와 상관없이 늘 같은 모양으로 찍는다
const MAX_CANVAS_PX = 16000 // 브라우저 캔버스 높이 한계 아래로 (넘으면 배율을 낮춘다)
const A4 = { w: 210, h: 297 } // mm
const MARGIN = 10 // mm

// SVG 차트의 색·글자 모양은 CSS 변수·클래스로 정해져서, SVG만 따로 그림으로 바뀔 때 사라진다. 계산된 값을 직접 박아 둔다
const SVG_PROPS = [
  'fill',
  'stroke',
  'stroke-width',
  'stroke-dasharray',
  'stroke-linecap',
  'opacity',
  'fill-opacity',
  'stroke-opacity',
  'font-size',
  'font-family',
  'font-weight',
  'text-anchor',
  'dominant-baseline',
]

/**
 * 화면의 머리·본문을 복사해 화면 밖 캡처용 칸에 둔다. 화면 원본은 건드리지 않는다.
 * 종이에 필요 없는 버튼·인쇄 제외 칸은 빼고, 접힌 칸은 펴고, 입력한 값(메모·체크)은 옮긴다.
 * @returns {{root: HTMLElement, breakCandidates: () => number[], cleanup: () => void}}
 */
export function prepareCapture(head, body) {
  const root = document.createElement('div')
  root.className = 'rp-page rp-pdf-capture' // 보고서 스타일(.rp-page 아래 규칙)이 그대로 먹게
  Object.assign(root.style, {
    position: 'fixed',
    left: '-10000px',
    top: '0',
    width: `${CAPTURE_WIDTH}px`,
    height: 'auto',
    overflow: 'visible',
    background: '#fff',
    zIndex: '-1',
  })

  const originals = []
  const clones = []
  for (const el of [head, body]) {
    if (!el) continue
    const copy = el.cloneNode(true)
    root.appendChild(copy)
    originals.push(el)
    clones.push(copy)
  }

  // cloneNode는 입력 칸의 지금 값·체크를 옮기지 않는다
  originals.forEach((orig, k) => {
    const from = orig.querySelectorAll('textarea, input, select')
    const to = clones[k].querySelectorAll('textarea, input, select')
    from.forEach((src, i) => {
      const dst = to[i]
      if (!dst) return
      if (src.type === 'checkbox' || src.type === 'radio') dst.checked = src.checked
      else dst.value = src.value
    })
  })

  root.querySelectorAll('.pv-btn, .rp-noprint').forEach((n) => n.remove())
  root.querySelectorAll('details').forEach((d) => {
    d.open = true
  })
  // html2canvas는 <summary>를 목록 항목으로 그려 "1."을 붙인다. 목록 표시 없이 일반 줄로 그린다
  root.querySelectorAll('summary').forEach((s) => {
    s.style.display = 'block'
    s.style.listStyle = 'none'
  })
  root.querySelectorAll('[id]').forEach((n) => n.removeAttribute('id')) // 원본과 id가 겹치지 않게
  document.body.appendChild(root)

  root.querySelectorAll('svg').forEach((svg) => {
    for (const el of [svg, ...svg.querySelectorAll('*')]) {
      const cs = getComputedStyle(el)
      for (const p of SVG_PROPS) {
        const v = cs.getPropertyValue(p)
        if (v) el.style.setProperty(p, v)
      }
    }
  })

  // 카드 위쪽 경계: 쪽을 나눌 때 되도록 여기서 자른다
  const breakCandidates = () => {
    const top = root.getBoundingClientRect().top
    return [...root.querySelectorAll('.card')].map((n) => n.getBoundingClientRect().top - top)
  }
  return { root, breakCandidates, cleanup: () => root.remove() }
}

/**
 * 화면을 PDF 파일로 내려받는다.
 * @param {{head: HTMLElement|null, body: HTMLElement, fileName: string}} opts
 */
export async function exportReportPdf({ head, body, fileName }) {
  const { root, breakCandidates, cleanup } = prepareCapture(head, body)
  try {
    const [{ default: html2canvas }, { jsPDF }] = await Promise.all([
      import('html2canvas'),
      import('jspdf'),
    ])
    await document.fonts?.ready // 글꼴이 다 올라온 뒤에 찍는다

    const height = Math.max(root.scrollHeight, 1)
    const scale = Math.max(0.5, Math.min(2, MAX_CANVAS_PX / height))
    const candidates = breakCandidates().map((c) => c * scale)
    const canvas = await html2canvas(root, {
      scale,
      backgroundColor: '#ffffff',
      logging: false,
      windowWidth: CAPTURE_WIDTH,
    })

    const contentW = A4.w - 2 * MARGIN
    const pxPerMm = canvas.width / contentW
    const pageH = Math.floor((A4.h - 2 * MARGIN) * pxPerMm)
    const pages = planPageBreaks(canvas.height, pageH, candidates)

    const pdf = new jsPDF({ unit: 'mm', format: 'a4', orientation: 'portrait', compress: true })
    pdf.setProperties({ title: fileName.replace(/\.pdf$/, '') })
    pages.forEach(([y0, y1], i) => {
      if (i > 0) pdf.addPage()
      const h = y1 - y0
      const slice = document.createElement('canvas')
      slice.width = canvas.width
      slice.height = h
      const ctx = slice.getContext('2d')
      ctx.fillStyle = '#ffffff' // JPEG는 투명이 검게 나온다
      ctx.fillRect(0, 0, slice.width, slice.height)
      ctx.drawImage(canvas, 0, y0, canvas.width, h, 0, 0, canvas.width, h)
      pdf.addImage(
        slice.toDataURL('image/jpeg', 0.92),
        'JPEG',
        MARGIN,
        MARGIN,
        contentW,
        h / pxPerMm,
      )
      pdf.setFontSize(8)
      pdf.setTextColor(120)
      pdf.text(`${i + 1} / ${pages.length}`, A4.w / 2, A4.h - 5, { align: 'center' })
    })
    pdf.save(fileName)
  } finally {
    cleanup()
  }
}
