// 투입 계획 시트 입력·엑셀 붙여넣기 → 투입 계획 CSV (T3-66)
// 서버는 CSV 파일만 받는다(docs/api/plans.md 2). 시트에 적거나 붙여 넣은 표를 양식 CSV로 바꿔 기존 uploadPlan으로 보낸다.
// 검증은 서버(가짜 모드는 api/fake/planCsv.js)가 한다. 여기서는 읽기·열 맞추기·엑셀 시각 표시 고치기만 한다.
import { PLAN_COLUMNS } from './planTemplate'

const BOM = '﻿'
export const REQUIRED_COLUMNS = ['plan_id', 'seq', 'spec', 'qty', 'priority']
const OPTIONAL = ['planned_start', 'note']
// 시트 머리줄 아래 작은 글씨
export const COLUMN_LABELS = {
  plan_id: '계획 ID',
  seq: '순번',
  spec: '사양',
  qty: '수량',
  planned_start: '시작 시각',
  priority: '우선순위',
  note: '비고',
}
export const PRIORITY_OPTIONS = ['보통', '긴급']

export const blankRow = () => Object.fromEntries(PLAN_COLUMNS.map((c) => [c, '']))
export const isBlankRow = (r) => PLAN_COLUMNS.every((c) => !String(r?.[c] ?? '').trim())

// 열 이름 별칭 (공백·_·- 빼고 소문자로 비교)
const ALIASES = {
  plan_id: ['plan_id', '계획id', '계획번호', '계획'],
  seq: ['seq', '순번', '순서'],
  spec: ['spec', '사양'],
  qty: ['qty', '수량', '대수'],
  planned_start: ['planned_start', '시작', '시작시각', '계획시작', '투입시각'],
  priority: ['priority', '우선순위'],
  note: ['note', '비고', '메모'],
}
const keyOf = (s) =>
  String(s ?? '')
    .trim()
    .toLowerCase()
    .replace(/[\s_\-·.()*]/g, '')
const ALIAS_TO_COL = new Map()
for (const [col, names] of Object.entries(ALIASES))
  for (const n of names) ALIAS_TO_COL.set(keyOf(n), col)

const isBreak = (c) => c === '\t' || c === '\n' || c === '\r'

/**
 * 엑셀 클립보드 글자(text/plain) → 2차원 배열.
 * 칸은 탭, 줄은 줄바꿈. 칸 안에 탭·줄바꿈·따옴표가 있으면 엑셀이 "…"로 감싸고 "는 ""로 쓴다.
 */
export function parseTsv(text) {
  let s = String(text ?? '')
  if (s.charCodeAt(0) === 0xfeff) s = s.slice(1)
  const rows = []
  let row = []
  let i = 0
  const n = s.length
  while (i < n) {
    let cell = ''
    let quoted = false
    if (s[i] === '"') {
      // 감싼 칸: 닫는 따옴표 바로 뒤가 탭·줄바꿈·끝일 때만 감싼 것으로 본다
      let j = i + 1
      let v = ''
      while (j < n) {
        if (s[j] === '"' && s[j + 1] === '"') {
          v += '"'
          j += 2
        } else if (s[j] === '"') {
          if (j + 1 >= n || isBreak(s[j + 1])) {
            quoted = true
            j += 1
          }
          break
        } else v += s[j++]
      }
      if (quoted) {
        cell = v
        i = j
      }
    }
    if (!quoted) while (i < n && !isBreak(s[i])) cell += s[i++]
    row.push(cell)
    if (i >= n) break
    if (s[i] === '\t') {
      i++
      if (i >= n) row.push('')
      continue
    }
    if (s[i] === '\r' && s[i + 1] === '\n') i++
    i++
    rows.push(row)
    row = []
  }
  if (row.length) rows.push(row)
  return rows
}

// 엑셀이 보여 주는 시각 모양 → HH:mm:ss. 고칠 수 없으면 그대로 둔다 (서버가 오류로 알려 줌)
export function fixTime(v) {
  const t = String(v ?? '').trim()
  if (!t) return ''
  let m = /^(오전|오후|AM|PM)\s*(\d{1,2}):(\d{2})(?::(\d{2}))?$/i.exec(t)
  let ap = null
  let h
  let mi
  let se
  if (m) {
    ap = /오후|pm/i.test(m[1]) ? 'PM' : 'AM'
    ;[h, mi, se] = [+m[2], +m[3], +(m[4] ?? 0)]
  } else if ((m = /^(\d{1,2}):(\d{2})(?::(\d{2}))?\s*(AM|PM|오전|오후)?$/i.exec(t))) {
    if (m[4]) ap = /오후|pm/i.test(m[4]) ? 'PM' : 'AM'
    ;[h, mi, se] = [+m[1], +m[2], +(m[3] ?? 0)]
  } else if (/^0?\.\d+$/.test(t)) {
    // 시각 서식이 빠진 칸: 하루 비율 (0.375 = 09:00:00)
    const sec = Math.round(Number(t) * 86400)
    ;[h, mi, se] = [Math.floor(sec / 3600), Math.floor((sec % 3600) / 60), sec % 60]
  } else return t
  if (ap) {
    if (h < 1 || h > 12) return t
    if (ap === 'AM' && h === 12) h = 0
    if (ap === 'PM' && h !== 12) h += 12
  }
  if (h > 23 || mi > 59 || se > 59) return t
  const p = (x) => String(x).padStart(2, '0')
  return `${p(h)}:${p(mi)}:${p(se)}`
}

const csvCell = (v) => {
  const s = String(v ?? '')
  return /[",\r\n]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s
}

export const planIdsOf = (rows) => [
  ...new Set(rows.map((r) => String(r?.plan_id ?? '').trim()).filter(Boolean)),
]

// 행(열 이름 → 값) → 양식 CSV (UTF-8 BOM, CRLF). 값 앞뒤 공백은 뗀다
export function rowsToCsv(rows) {
  const lines = [
    PLAN_COLUMNS.join(','),
    ...rows.map((r) => PLAN_COLUMNS.map((c) => csvCell(String(r?.[c] ?? '').trim())).join(',')),
  ]
  return BOM + lines.join('\r\n') + '\r\n'
}

// 시트 행 → 올릴 파일 (이름은 계획 ID)
export function sheetFile(rows) {
  const name = `${planIdsOf(rows)[0] || '계획표'}.csv`
  return new File([rowsToCsv(rows)], name, { type: 'text/csv' })
}

/**
 * 붙여 넣은 글자 → 행 목록 (머리줄이 있으면 열 이름으로, 없으면 양식 순서로).
 * @returns {{ ok:boolean, error:string, hasHeader:boolean, rows:Object[],
 *   fixes:{index:number, field:string, from:string, to:string}[], dropped:string[], filled:string[] }}
 */
export function readPastedPlan(text) {
  const out = {
    ok: false,
    error: '',
    hasHeader: false,
    rows: [],
    fixes: [],
    dropped: [],
    filled: [],
  }
  let table = parseTsv(text)
    .map((r) => r.map((c) => c.trim()))
    .filter((r) => r.some((c) => c !== ''))
  if (!table.length) {
    out.error = '붙여 넣은 표가 비어 있습니다. 엑셀에서 표를 골라 Ctrl+C 한 뒤 다시 붙여 넣으세요.'
    return out
  }
  // 오른쪽 끝 빈 열 지우기
  const width = Math.max(...table.map((r) => r.length))
  let last = width - 1
  while (last > 0 && table.every((r) => !r[last])) last--
  table = table.map((r) => r.slice(0, last + 1))

  // 열 정하기: 첫 줄에 아는 열 이름이 있으면 머리줄
  const head = table[0].map((c) => ALIAS_TO_COL.get(keyOf(c)) ?? null)
  let colAt // 표의 열 번호 → 양식 열 이름 (null이면 뺀다)
  if (head.some(Boolean)) {
    out.hasHeader = true
    colAt = head
    const seen = new Set()
    for (let i = 0; i < head.length; i++) {
      const name = table[0][i]
      const col = head[i]
      if (!col) {
        if (name) out.dropped.push(name)
        continue
      }
      if (seen.has(col)) {
        out.error = `같은 열이 두 번 있습니다 (${name} → ${col}). 하나만 남기고 복사하세요.`
        return out
      }
      seen.add(col)
    }
    const missing = REQUIRED_COLUMNS.filter((c) => !seen.has(c))
    if (missing.length) {
      out.error = `꼭 있어야 하는 열이 없습니다: ${missing.join(', ')}. 머리줄(열 이름)까지 같이 복사했는지 확인하세요.`
      return out
    }
    out.filled = OPTIONAL.filter((c) => !seen.has(c))
    table = table.slice(1)
  } else if (table[0].length >= PLAN_COLUMNS.length - 1 && table[0].length <= PLAN_COLUMNS.length) {
    // 머리줄 없음 → 양식 순서 (마지막 note는 없어도 됨)
    colAt = PLAN_COLUMNS.slice(0, table[0].length)
    if (colAt.length < PLAN_COLUMNS.length) out.filled = ['note']
  } else {
    out.error = `열 이름(머리줄)을 찾지 못했습니다. 머리줄까지 같이 복사하거나, 양식 순서(${PLAN_COLUMNS.join(', ')})대로 ${PLAN_COLUMNS.length}칸을 복사하세요.`
    return out
  }
  if (!table.length) {
    out.error = '머리줄만 있고 계획 행이 없습니다.'
    return out
  }

  table.forEach((r, index) => {
    const values = blankRow()
    colAt.forEach((col, i) => {
      if (col) values[col] = r[i] ?? ''
    })
    const t = fixTime(values.planned_start)
    if (t !== values.planned_start) {
      out.fixes.push({ index, field: 'planned_start', from: values.planned_start, to: t })
      values.planned_start = t
    }
    out.rows.push(values)
  })
  out.ok = true
  return out
}

/**
 * 시트의 (startRow, startCol) 칸부터 붙여 넣은 표를 펼친다 (엑셀처럼). 모자란 행은 늘린다.
 * planned_start 칸은 엑셀 시각 표시를 고친다.
 * @returns {{ rows:Object[], fixes:{index:number, field:string, from:string, to:string}[] }}
 */
export function spreadInto(rows, startRow, startCol, table) {
  const out = rows.map((r) => ({ ...r }))
  const fixes = []
  table.forEach((cells, dr) => {
    const index = startRow + dr
    while (out.length <= index) out.push(blankRow())
    cells.forEach((raw, dc) => {
      const col = PLAN_COLUMNS[startCol + dc]
      if (!col) return
      let v = String(raw ?? '').trim()
      if (col === 'planned_start') {
        const t = fixTime(v)
        if (t !== v) fixes.push({ index, field: col, from: v, to: t })
        v = t
      }
      out[index][col] = v
    })
  })
  return { rows: out, fixes }
}

// 글자 입력 칸에서의 Ctrl+V는 화면 전체 붙여넣기로 가로채지 않는다
export function isTypingTarget(el) {
  if (!el || typeof el !== 'object') return false
  const tag = String(el.tagName || '').toUpperCase()
  return tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || !!el.isContentEditable
}
