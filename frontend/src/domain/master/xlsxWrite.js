// 기준정보 → .xlsx (가짜 모드 Excel 내보내기, T3-57). vue 없이 쓰는 순수 모듈, 의존성 없음(AGENTS.md §10).
// 서버 내보내기(GET /api/master-data/export)와 같은 모양: 시트 이름(구역, 노드, …), 1행 = 열 이름, 2행부터 데이터.
// 압축하지 않은 ZIP(stored)에 최소한의 SpreadsheetML만 넣는다. 글자는 공유 문자열 대신 inlineStr.
import { SHEET_NAME } from './sheetDefs'

// 서버 내보내기·올리기 응답과 같은 시트 순서 (docs/api/master-data-admin.md)
export const EXPORT_ORDER = [
  'zones',
  'nodes',
  'edges',
  'stations',
  'equipment',
  'tags',
  'agvs',
  'specs',
  'routing',
  'kits',
  'inventory_policy',
  'codes',
  'settings',
  'production_plan',
  'routes',
  'route_matrix',
]

export const XLSX_TYPE = 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'

/* ───────── 셀 ───────── */

// XML 1.0에 넣을 수 없는 문자는 뺀다: 제어 문자(탭·줄바꿈·CR은 둠)와 U+FFFE·U+FFFF.
// 정규식에 제어 문자를 쓰지 않으려고(eslint no-control-regex) 문자 코드로 거른다
const xmlSafe = (s) =>
  Array.from(s)
    .filter((ch) => {
      const c = ch.charCodeAt(0)
      if (c === 0x09 || c === 0x0a || c === 0x0d) return true
      return c >= 0x20 && c !== 0xfffe && c !== 0xffff
    })
    .join('')
const esc = (s) =>
  xmlSafe(String(s))
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')

// 0 → A, 25 → Z, 26 → AA
export function colName(i) {
  let s = ''
  for (let n = i + 1; n > 0; n = Math.floor((n - 1) / 26))
    s = String.fromCharCode(65 + ((n - 1) % 26)) + s
  return s
}

function cell(ref, v) {
  if (v === null || v === undefined || v === '') return ''
  if (typeof v === 'number') return Number.isFinite(v) ? `<c r="${ref}"><v>${v}</v></c>` : ''
  if (typeof v === 'boolean') return `<c r="${ref}" t="b"><v>${v ? 1 : 0}</v></c>`
  const text = typeof v === 'object' ? JSON.stringify(v) : String(v)
  return `<c r="${ref}" t="inlineStr"><is><t xml:space="preserve">${esc(text)}</t></is></c>`
}

function sheetXml(columns, rows) {
  const lines = [columns, ...rows.map((r) => columns.map((c) => r?.[c]))]
  const body = lines
    .map((vals, i) => {
      const cells = vals.map((v, j) => cell(`${colName(j)}${i + 1}`, v)).join('')
      return `<row r="${i + 1}">${cells}</row>`
    })
    .join('')
  return (
    '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>' +
    '<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">' +
    `<sheetData>${body}</sheetData></worksheet>`
  )
}

/* ───────── 통합 문서 ───────── */

const NS_REL = 'http://schemas.openxmlformats.org/officeDocument/2006/relationships'
const XML = '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'

function workbookFiles(list) {
  const n = list.length
  const sheetIdx = Array.from({ length: n }, (_, i) => i + 1)
  return [
    [
      '[Content_Types].xml',
      XML +
        '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">' +
        '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>' +
        '<Default Extension="xml" ContentType="application/xml"/>' +
        '<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>' +
        '<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>' +
        sheetIdx
          .map(
            (i) =>
              `<Override PartName="/xl/worksheets/sheet${i}.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>`,
          )
          .join('') +
        '</Types>',
    ],
    [
      '_rels/.rels',
      XML +
        '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">' +
        `<Relationship Id="rId1" Type="${NS_REL}/officeDocument" Target="xl/workbook.xml"/>` +
        '</Relationships>',
    ],
    [
      'xl/workbook.xml',
      XML +
        `<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="${NS_REL}"><sheets>` +
        list
          .map((s, i) => `<sheet name="${esc(s.name)}" sheetId="${i + 1}" r:id="rId${i + 1}"/>`)
          .join('') +
        '</sheets></workbook>',
    ],
    [
      'xl/_rels/workbook.xml.rels',
      XML +
        '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">' +
        sheetIdx
          .map(
            (i) =>
              `<Relationship Id="rId${i}" Type="${NS_REL}/worksheet" Target="worksheets/sheet${i}.xml"/>`,
          )
          .join('') +
        `<Relationship Id="rId${n + 1}" Type="${NS_REL}/styles" Target="styles.xml"/>` +
        '</Relationships>',
    ],
    [
      'xl/styles.xml',
      XML +
        '<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">' +
        '<fonts count="1"><font><sz val="11"/><name val="Calibri"/></font></fonts>' +
        '<fills count="2"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill></fills>' +
        '<borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders>' +
        '<cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>' +
        '<cellXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/></cellXfs>' +
        '<cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles>' +
        '</styleSheet>',
    ],
    ...list.map((s, i) => [`xl/worksheets/sheet${i + 1}.xml`, sheetXml(s.columns, s.rows)]),
  ]
}

/* ───────── ZIP (stored) ───────── */

const CRC_TABLE = (() => {
  const t = new Uint32Array(256)
  for (let n = 0; n < 256; n++) {
    let c = n
    for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1
    t[n] = c >>> 0
  }
  return t
})()

export function crc32(bytes) {
  let c = 0xffffffff
  for (let i = 0; i < bytes.length; i++) c = CRC_TABLE[(c ^ bytes[i]) & 0xff] ^ (c >>> 8)
  return (c ^ 0xffffffff) >>> 0
}

export function zipStored(files) {
  const enc = new TextEncoder()
  const parts = []
  const central = []
  let offset = 0
  for (const [name, text] of files) {
    const nameB = enc.encode(name)
    const data = typeof text === 'string' ? enc.encode(text) : text
    const crc = crc32(data)
    const local = new DataView(new ArrayBuffer(30))
    local.setUint32(0, 0x04034b50, true)
    local.setUint16(4, 20, true) // 필요한 버전
    local.setUint16(6, 0x0800, true) // 이름 UTF-8
    local.setUint16(8, 0, true) // stored
    local.setUint32(14, crc, true)
    local.setUint32(18, data.length, true)
    local.setUint32(22, data.length, true)
    local.setUint16(26, nameB.length, true)
    parts.push(new Uint8Array(local.buffer), nameB, data)

    const cd = new DataView(new ArrayBuffer(46))
    cd.setUint32(0, 0x02014b50, true)
    cd.setUint16(4, 20, true)
    cd.setUint16(6, 20, true)
    cd.setUint16(8, 0x0800, true)
    cd.setUint16(10, 0, true)
    cd.setUint32(16, crc, true)
    cd.setUint32(20, data.length, true)
    cd.setUint32(24, data.length, true)
    cd.setUint16(28, nameB.length, true)
    cd.setUint32(42, offset, true)
    central.push(new Uint8Array(cd.buffer), nameB)

    offset += 30 + nameB.length + data.length
  }
  const cdSize = central.reduce((a, b) => a + b.length, 0)
  const end = new DataView(new ArrayBuffer(22))
  end.setUint32(0, 0x06054b50, true)
  end.setUint16(8, files.length, true)
  end.setUint16(10, files.length, true)
  end.setUint32(12, cdSize, true)
  end.setUint32(16, offset, true)
  const all = [...parts, ...central, new Uint8Array(end.buffer)]
  const out = new Uint8Array(all.reduce((a, b) => a + b.length, 0))
  let p = 0
  for (const a of all) {
    out.set(a, p)
    p += a.length
  }
  return out
}

/**
 * 기준정보 시트들 → .xlsx 바이트.
 * @param {Record<string, {sheet?: string, columns?: string[], rows: object[]}>} sheets 시트 키 → 시트
 * @returns {Uint8Array}
 */
export function masterXlsx(sheets) {
  const keys = [
    ...EXPORT_ORDER.filter((k) => sheets?.[k]),
    ...Object.keys(sheets || {}).filter((k) => !EXPORT_ORDER.includes(k)),
  ]
  const list = keys.map((k) => {
    const s = sheets[k]
    const rows = s.rows || []
    const columns = s.columns?.length
      ? s.columns
      : [...new Set(rows.flatMap((r) => Object.keys(r || {})))]
    return { name: SHEET_NAME[k] ?? s.sheet ?? k, columns, rows }
  })
  return zipStored(workbookFiles(list))
}
