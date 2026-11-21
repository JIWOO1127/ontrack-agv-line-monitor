// 보고서를 결재 문서(기안문) 모양의 .docx 파일로 내려받는다 (T3-99).
// 위쪽에 문서 정보(문서번호·기안일자·기안부서·기안자)와 결재란(기안·검토·승인), 그 아래 제목, 번호 붙은 본문, 맺음말 순서다.
// 본문 글은 화면·Markdown과 같은 글(reports/markdown.js)을 블록으로 나눠(domain/reports/docBlocks.js) 그린다.
// docx 라이브러리는 무거워서 버튼을 눌렀을 때만 불러온다(import()).
import { formatKst } from '@/domain/report'
import { markdownToBlocks } from '@/domain/reports/docBlocks'

export const DOC_DEPARTMENT = '관제팀' // 기안부서 (로그인 정보에 부서가 없어서 고정값. 바꾸려면 여기)
const FONT = 'Malgun Gothic' // 맑은 고딕 (Windows Word·한글 기본 설치)
const PAGE = { width: 11906, height: 16838 } // A4, twip
const MARGIN = 1134 // 20mm
const CONTENT_W = PAGE.width - 2 * MARGIN // 9638
const LABEL_FILL = 'E7E6E6'
const HANGUL_ORDER = [
  '가',
  '나',
  '다',
  '라',
  '마',
  '바',
  '사',
  '아',
  '자',
  '차',
  '카',
  '타',
  '파',
  '하',
]

/** 문서번호: OT-날짜-시각-종류코드 (생성 시각, KST) */
export function docNumber(generatedAt, docCode) {
  const d = formatKst(generatedAt).replace(/\D/g, '') // YYYYMMDDHHmm
  return `OT-${d.slice(0, 8)}-${d.slice(8, 12)}-${docCode}`
}

// 글자 폭: 한글 등은 영문의 두 배로 센다
const dispLen = (s) =>
  [...String(s ?? '')].reduce((n, ch) => n + (ch.charCodeAt(0) > 255 ? 2 : 1), 0)

/** 표 열 폭(twip): 글이 긴 열을 넓게. 합은 total과 같다 */
export function columnWidths(header, rows, total) {
  if (!header.length) return []
  const weights = header.map((h, j) =>
    Math.min(40, Math.max(6, dispLen(h), ...rows.map((r) => dispLen(r[j])))),
  )
  const sum = weights.reduce((a, b) => a + b, 0)
  const widths = weights.map((w) => Math.floor((total * w) / sum))
  widths[widths.length - 1] += total - widths.reduce((a, b) => a + b, 0)
  return widths
}

/** 문서 틀을 만든다. 라이브러리는 import()로 불러와 같이 돌려준다(Packer를 쓰려고). */
export async function createReportDocx(params) {
  const docx = await import('docx')
  return { doc: buildDocument(docx, params), docx }
}

/** 문서를 만들어 바로 내려받는다 */
export async function exportReportDocx(params) {
  const { doc, docx } = await createReportDocx(params)
  const blob = await docx.Packer.toBlob(doc)
  downloadBlob(params.fileName, blob)
}

/** 브라우저에서 파일 내려받기 (API 호출 아님) */
export function downloadBlob(fileName, blob) {
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = fileName
  document.body.appendChild(a)
  a.click()
  a.remove()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}

/* ───────── 문서 만들기 ───────── */

function buildDocument(
  d,
  { title, docCode, markdown, generatedAt, author = '', department = DOC_DEPARTMENT },
) {
  const { Document, Footer, Header, AlignmentType, PageNumber, Paragraph, TextRun } = d
  const { blocks } = markdownToBlocks(markdown)
  const docNo = docNumber(generatedAt, docCode)
  const dateText = formatKst(generatedAt).slice(0, 10)
  const heading = `${title} 보고서`

  // 조회 범위 (머리말 '조회 범위: A ~ B (KST, …)' 에서 괄호 앞까지)
  const periodItem =
    blocks[0]?.type === 'bullets' && blocks[0].items.find((i) => i.key === '조회 범위')
  const period = periodItem ? periodItem.value.replace(/\s*\(.*$/, '') : ''

  const children = [
    new Paragraph({
      alignment: AlignmentType.CENTER,
      spacing: { before: 120, after: 280 },
      children: [new TextRun({ text: heading, bold: true, size: 40, characterSpacing: 60 })],
    }),
    headerTable(d, { docNo, dateText, department, author }),
    spacer(d, 160),
    titleTable(d, period ? `${title} 보고 (${period})` : `${title} 보고`),
    spacer(d, 200),
    ...bodyChildren(d, blocks),
    new Paragraph({
      spacing: { before: 400, after: 80 },
      children: [new TextRun({ text: '위와 같이 보고합니다.', size: 22 })],
    }),
    new Paragraph({
      alignment: AlignmentType.RIGHT,
      children: [new TextRun({ text: '끝.', size: 22 })],
    }),
  ]

  return new Document({
    creator: 'OnTrack',
    title: heading,
    description: `${heading} (${docNo})`,
    styles: {
      default: {
        document: {
          run: { font: { ascii: FONT, hAnsi: FONT, eastAsia: FONT, cs: FONT }, size: 20 },
          paragraph: { spacing: { line: 300 } },
        },
      },
    },
    sections: [
      {
        properties: {
          page: {
            size: { width: PAGE.width, height: PAGE.height },
            margin: {
              top: MARGIN,
              bottom: MARGIN,
              left: MARGIN,
              right: MARGIN,
              header: 567,
              footer: 567,
            },
          },
        },
        headers: {
          default: new Header({
            children: [
              new Paragraph({
                alignment: AlignmentType.RIGHT,
                children: [new TextRun({ text: docNo, size: 16, color: '7F7F7F' })],
              }),
            ],
          }),
        },
        footers: {
          default: new Footer({
            children: [
              new Paragraph({
                alignment: AlignmentType.CENTER,
                children: [
                  new TextRun({ text: '- ', size: 18 }),
                  new TextRun({ children: [PageNumber.CURRENT], size: 18 }),
                  new TextRun({ text: ' / ', size: 18 }),
                  new TextRun({ children: [PageNumber.TOTAL_PAGES], size: 18 }),
                  new TextRun({ text: ' -', size: 18 }),
                ],
              }),
            ],
          }),
        },
        children,
      },
    ],
  })
}

const spacer = (d, after) => new d.Paragraph({ spacing: { after }, children: [] })

const line = (d, size = 4, color = '000000') => ({ style: d.BorderStyle.SINGLE, size, color })
function borders(d, size, color) {
  const b = line(d, size, color)
  return { top: b, bottom: b, left: b, right: b }
}
function noBorders(d) {
  const none = { style: d.BorderStyle.NONE, size: 0, color: 'FFFFFF' }
  return {
    top: none,
    bottom: none,
    left: none,
    right: none,
    insideHorizontal: none,
    insideVertical: none,
  }
}

// 글자 칸 하나
function cell(d, text, { width, bold = false, fill, align = 'left', size = 18, extra = {} } = {}) {
  const { TableCell, Paragraph, TextRun, AlignmentType, ShadingType, VerticalAlign } = d
  const al = { left: AlignmentType.LEFT, right: AlignmentType.RIGHT, center: AlignmentType.CENTER }[
    align
  ]
  return new TableCell({
    width: { size: width, type: d.WidthType.DXA },
    verticalAlign: VerticalAlign.CENTER,
    margins: { top: 50, bottom: 50, left: 90, right: 90 },
    borders: borders(d),
    ...(fill ? { shading: { type: ShadingType.CLEAR, fill, color: 'auto' } } : {}),
    ...extra,
    children: [
      new Paragraph({
        alignment: al,
        spacing: { line: 240 },
        children: [new TextRun({ text: String(text ?? ''), bold, size })],
      }),
    ],
  })
}

function row(d, cells, { height, header = false } = {}) {
  return new d.TableRow({
    cantSplit: true,
    tableHeader: header,
    ...(height ? { height: { value: height, rule: d.HeightRule.ATLEAST } } : {}),
    children: cells,
  })
}

// 문서 정보 + 결재란 (위쪽, 테두리 없는 2칸 표 안에 표 두 개)
function headerTable(d, { docNo, dateText, department, author }) {
  const {
    Table,
    TableRow,
    TableCell,
    Paragraph,
    WidthType,
    TableLayoutType,
    AlignmentType,
    TextDirection,
  } = d
  const infoW = [1300, 3900]
  const info = new Table({
    width: { size: 5200, type: WidthType.DXA },
    columnWidths: infoW,
    layout: TableLayoutType.FIXED,
    rows: [
      ['문서번호', docNo],
      ['기안일자', dateText],
      ['기안부서', department],
      ['기안자', author],
    ].map(([k, v]) =>
      row(d, [
        cell(d, k, { width: infoW[0], bold: true, fill: LABEL_FILL, align: 'center' }),
        cell(d, v, { width: infoW[1] }),
      ]),
    ),
  })

  const aw = [500, 1200, 1200, 1200] // 결재(세로 글자) | 기안 | 검토 | 승인
  const md = dateText.slice(5).replace('-', '/') // 11/21
  const approval = new Table({
    width: { size: 4100, type: WidthType.DXA },
    columnWidths: aw,
    layout: TableLayoutType.FIXED,
    alignment: AlignmentType.RIGHT,
    rows: [
      row(d, [
        cell(d, '결재', {
          width: aw[0],
          bold: true,
          fill: LABEL_FILL,
          align: 'center',
          extra: { rowSpan: 3, textDirection: TextDirection.TOP_TO_BOTTOM_RIGHT_TO_LEFT },
        }),
        ...['기안', '검토', '승인'].map((t, i) =>
          cell(d, t, { width: aw[i + 1], bold: true, fill: LABEL_FILL, align: 'center' }),
        ),
      ]),
      row(
        d,
        [
          cell(d, author, { width: aw[1], align: 'center', size: 16 }), // 기안자 이름은 미리 찍어 두고 검토·승인은 비워 둔다
          cell(d, '', { width: aw[2] }),
          cell(d, '', { width: aw[3] }),
        ],
        { height: 900 },
      ),
      row(d, [
        cell(d, md, { width: aw[1], align: 'center', size: 16 }),
        cell(d, '/', { width: aw[2], align: 'center', size: 16 }),
        cell(d, '/', { width: aw[3], align: 'center', size: 16 }),
      ]),
    ],
  })

  const none = noBorders(d)
  const outerCell = (width, table) =>
    new TableCell({
      width: { size: width, type: WidthType.DXA },
      margins: { top: 0, bottom: 0, left: 0, right: 0 }, // 칸 안 표가 아래 제목 표와 같은 줄에서 시작하게
      borders: { top: none.top, bottom: none.bottom, left: none.left, right: none.right },
      children: [table, new Paragraph('')], // 칸 안 표 뒤에는 문단이 꼭 있어야 Word가 연다
    })
  return new Table({
    width: { size: CONTENT_W, type: WidthType.DXA },
    columnWidths: [5400, CONTENT_W - 5400],
    layout: TableLayoutType.FIXED,
    borders: none,
    rows: [
      new TableRow({ children: [outerCell(5400, info), outerCell(CONTENT_W - 5400, approval)] }),
    ],
  })
}

// 제목 줄: [제목 | 보고서 제목 (조회 기간)]
function titleTable(d, text) {
  const w = [1300, CONTENT_W - 1300]
  return new d.Table({
    width: { size: CONTENT_W, type: d.WidthType.DXA },
    columnWidths: w,
    layout: d.TableLayoutType.FIXED,
    rows: [
      row(d, [
        cell(d, '제목', { width: w[0], bold: true, fill: LABEL_FILL, align: 'center', size: 20 }),
        cell(d, text, { width: w[1], bold: true, size: 20 }),
      ]),
    ],
  })
}

/* ───────── 본문 ───────── */

function bodyChildren(d, blocks) {
  const out = []
  let n = 0 // 절 번호
  let sub = 0 // 하위 절 번호
  const sectionHead = (level, text) => {
    if (level === 2) {
      n += 1
      sub = 0
    } else sub += 1
    const label =
      level === 2 ? `${n}. ${text}` : `${HANGUL_ORDER[(sub - 1) % HANGUL_ORDER.length]}. ${text}`
    return new d.Paragraph({
      keepNext: true,
      spacing: { before: level === 2 ? 280 : 160, after: 100 },
      indent: level === 2 ? undefined : { left: 200 },
      children: [new d.TextRun({ text: label, bold: true, size: level === 2 ? 24 : 21 })],
    })
  }

  blocks.forEach((b, i) => {
    if (b.type === 'section') out.push(sectionHead(b.level, b.text))
    else if (b.type === 'bullets') {
      // 첫 절 앞의 머리말은 '개요' 절로 묶는다
      if (i === 0) out.push(sectionHead(2, '개요'))
      out.push(
        ...(b.items.every((it) => it.key) && i === 0
          ? [overviewTable(d, b.items)]
          : bulletParagraphs(d, b.items)),
      )
    } else if (b.type === 'table') out.push(dataTable(d, b), spacer(d, 80))
    else if (b.type === 'quote') out.push(quote(d, b.text))
    else out.push(paragraph(d, b.text))
  })
  return out
}

function bulletParagraphs(d, items) {
  return items.map((it) => {
    const runs = []
    if (it.checked != null)
      runs.push(new d.TextRun({ text: `${it.checked ? '☑' : '☐'} `, size: 20 }))
    else runs.push(new d.TextRun({ text: '○ ', size: 20 }))
    if (it.key) {
      runs.push(new d.TextRun({ text: `${it.key}: `, bold: true, size: 20 }))
      runs.push(new d.TextRun({ text: it.value, size: 20 }))
    } else runs.push(new d.TextRun({ text: it.text, size: 20 }))
    return new d.Paragraph({
      indent: { left: 360, hanging: 260 },
      spacing: { after: 40 },
      children: runs,
    })
  })
}

// 개요: 이름 | 내용 2칸 표
function overviewTable(d, items) {
  const w = [2300, CONTENT_W - 2300]
  return new d.Table({
    width: { size: CONTENT_W, type: d.WidthType.DXA },
    columnWidths: w,
    layout: d.TableLayoutType.FIXED,
    rows: items.map((it) =>
      row(d, [
        cell(d, it.key, { width: w[0], bold: true, fill: LABEL_FILL, align: 'center' }),
        cell(d, it.value, { width: w[1] }),
      ]),
    ),
  })
}

function dataTable(d, { header, align, rows }) {
  const w = columnWidths(header, rows, CONTENT_W)
  const size = header.length > 8 ? 15 : 18 // 칸이 많은 표(열지도)는 글자를 줄인다
  return new d.Table({
    width: { size: CONTENT_W, type: d.WidthType.DXA },
    columnWidths: w,
    layout: d.TableLayoutType.FIXED,
    rows: [
      row(
        d,
        header.map((h, j) =>
          cell(d, h, { width: w[j], bold: true, fill: LABEL_FILL, align: 'center', size }),
        ),
        { header: true },
      ),
      ...rows.map((r) =>
        row(
          d,
          header.map((_, j) =>
            cell(d, r[j] ?? '', { width: w[j], align: align[j] ?? 'left', size }),
          ),
        ),
      ),
    ],
  })
}

const paragraph = (d, text) =>
  new d.Paragraph({ spacing: { after: 60 }, children: [new d.TextRun({ text, size: 20 })] })

function quote(d, text) {
  return new d.Paragraph({
    indent: { left: 360 },
    spacing: { after: 60 },
    border: { left: { style: d.BorderStyle.SINGLE, size: 12, color: 'A6A6A6', space: 8 } },
    children: [new d.TextRun({ text, size: 19, italics: true, color: '595959' })],
  })
}
