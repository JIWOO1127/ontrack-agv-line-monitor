// 투입 계획 CSV 검증 (가짜 모드에서 서버 대신. 규칙은 interface.md §4 "투입 계획 검증 규칙")
// 목업 ontrack-scada/src/data/planImport.js 를 옮겨 왔다. 순수 함수.
//  - 열 이름이 정확히 plan_id, seq, spec, qty, planned_start, priority, note (빠지거나 더 있으면 파일 거부)
//  - spec은 사양 시트에 있어야 함, qty는 1 이상 정수, seq는 1 이상 정수이고 겹치면 안 됨
//  - 빈 파일 거부, 틀린 행은 행 번호·열·이유를 모두 알려 줌 (첫 오류에서 멈추지 않음)

export const PLAN_COLUMNS = ['plan_id', 'seq', 'spec', 'qty', 'planned_start', 'priority', 'note']
// 기준정보 「투입 계획」 시트 형식 그대로: priority는 보통/긴급, planned_start는 09:00:00 (서버가 발행 때 날짜·숫자로 바꿈)
export const PRIORITIES = ['보통', '긴급']

/* ───────── CSV ───────── */
// 따옴표("), 따옴표 안 쉼표·줄바꿈, "" 이스케이프. BOM은 뗀다.
export function parseCsv(text) {
  let s = String(text ?? '')
  if (s.charCodeAt(0) === 0xfeff) s = s.slice(1)
  const rows = []
  let row = []
  let cell = ''
  let q = false
  for (let i = 0; i < s.length; i++) {
    const c = s[i]
    if (q) {
      if (c === '"') {
        if (s[i + 1] === '"') {
          cell += '"'
          i++
        } else q = false
      } else cell += c
    } else if (c === '"') q = true
    else if (c === ',') {
      row.push(cell)
      cell = ''
    } else if (c === '\n' || c === '\r') {
      if (c === '\r' && s[i + 1] === '\n') i++
      row.push(cell)
      rows.push(row)
      row = []
      cell = ''
    } else cell += c
  }
  if (cell !== '' || row.length) {
    row.push(cell)
    rows.push(row)
  }
  return rows
}

const isBlank = (v) => v === null || v === undefined || (typeof v === 'string' && v.trim() === '')

function toInt(v) {
  const t = String(v).trim().replace(/,/g, '')
  if (!/^[+-]?\d+(\.0+)?$/.test(t)) return NaN
  return Number(t)
}

// 'HH:mm:ss'만 (docs/api/plans.md 2.1). 09:00, 9:00:00, 24:00:00, ISO 날짜는 거부
function normTime(v) {
  const t = String(v).trim()
  const m = /^(\d{2}):(\d{2}):(\d{2})$/.exec(t)
  if (m) {
    const h = +m[1]
    const mi = +m[2]
    const se = +m[3]
    if (h > 23 || mi > 59 || se > 59) return { error: `없는 시각입니다 (${t})` }
    return { value: t }
  }
  return { error: `시각 형식이 아닙니다 (${t}). 09:00:00처럼 적어 주세요` }
}

// 보통·긴급만. 빈 값도 행 오류 (docs/api/plans.md 2.2)
function normPriority(v) {
  if (isBlank(v))
    return { error: `우선순위가 비어 있습니다. ${PRIORITIES.join('·')} 중 하나를 적어 주세요` }
  const t = String(v).trim()
  if (PRIORITIES.includes(t)) return { value: t }
  return { error: `우선순위는 ${PRIORITIES.join('·')} 중 하나입니다 (${t})` }
}

/**
 * 열 이름과 행(값 배열)을 검증한다.
 * @returns {{ ok:boolean, planId:string|null, rowCount:number, items:object[], errors:{row:number|null, field:string, reason:string}[] }}
 */
export function validatePlan(header, rows, { specs = [], rowNoStart = 2 } = {}) {
  const errors = []
  const items = []
  const bad = (row, field, reason) => errors.push({ row, field, reason })
  const cols = (header || []).map((h) => (h == null ? '' : String(h).trim()))

  // 1) 열 이름
  if (!cols.some((c) => c !== '')) {
    bad(null, 'file', '빈 파일입니다 (열 이름 줄이 없습니다)')
    return { ok: false, planId: null, rowCount: 0, items, errors }
  }
  const missing = PLAN_COLUMNS.filter((c) => !cols.includes(c))
  const extra = cols.filter((c) => c !== '' && !PLAN_COLUMNS.includes(c))
  const dup = [...new Set(cols.filter((c, i) => c !== '' && cols.indexOf(c) !== i))]
  if (missing.length) bad(1, missing.join(', '), `없는 열: ${missing.join(', ')}`)
  if (extra.length) bad(1, extra.join(', '), `양식에 없는 열: ${extra.join(', ')}`)
  if (dup.length) bad(1, dup.join(', '), `같은 열이 두 번 있습니다: ${dup.join(', ')}`)
  if (errors.length) return { ok: false, planId: null, rowCount: 0, items, errors }

  // 2) 행
  const idx = Object.fromEntries(PLAN_COLUMNS.map((c) => [c, cols.indexOf(c)]))
  const specSet = new Set(specs)
  const seqRow = new Map()
  const planIds = new Map()
  let rowCount = 0
  ;(rows || []).forEach((r, i) => {
    const rowNo = rowNoStart + i
    const get = (c) => r?.[idx[c]]
    if (PLAN_COLUMNS.every((c) => isBlank(get(c)))) return // 완전히 빈 줄은 건너뜀
    rowCount++
    let rowOk = true
    const fail = (field, reason) => {
      bad(rowNo, field, reason)
      rowOk = false
    }

    const planId = isBlank(get('plan_id')) ? '' : String(get('plan_id')).trim()
    if (!planId) fail('plan_id', '비어 있습니다')
    else if (!/^[A-Za-z0-9_-]{1,40}$/.test(planId))
      fail('plan_id', `영문·숫자·-·_만, 40자 이하로 적어 주세요 (${planId})`)
    else if (!planIds.has(planId)) planIds.set(planId, rowNo)

    const seq = isBlank(get('seq')) ? NaN : toInt(get('seq'))
    if (isBlank(get('seq'))) fail('seq', '비어 있습니다')
    else if (!Number.isInteger(seq) || seq < 1)
      fail('seq', `1 이상 정수여야 합니다 (${get('seq')})`)
    else if (seqRow.has(seq)) fail('seq', `순번 ${seq}이 ${seqRow.get(seq)}행과 겹칩니다`)
    else seqRow.set(seq, rowNo)

    const spec = isBlank(get('spec')) ? '' : String(get('spec')).trim()
    if (!spec) fail('spec', '비어 있습니다')
    else if (!specSet.has(spec)) {
      const hint = specSet.has(spec.toUpperCase())
        ? `. 대문자 ${spec.toUpperCase()}로 적으세요`
        : `. 쓸 수 있는 사양: ${specs.join(', ')}`
      fail('spec', `사양 시트에 없는 사양입니다 (${spec})${hint}`)
    }

    const qty = isBlank(get('qty')) ? NaN : toInt(get('qty'))
    if (isBlank(get('qty'))) fail('qty', '비어 있습니다')
    else if (!Number.isInteger(qty) || qty < 1)
      fail('qty', `1 이상 정수여야 합니다 (${get('qty')})`)

    let plannedStart = null
    if (!isBlank(get('planned_start'))) {
      const t = normTime(get('planned_start'))
      if (t.error) fail('planned_start', t.error)
      else plannedStart = t.value
    }

    const p = normPriority(get('priority'))
    if (p.error) fail('priority', p.error)

    const note = isBlank(get('note')) ? '' : String(get('note')).trim()
    if (rowOk) items.push({ seq, spec, qty, plannedStart, priority: p.value, note })
  })

  if (rowCount === 0) bad(null, 'file', '계획 행이 없습니다 (열 이름 줄만 있음)')
  if (planIds.size > 1) {
    const list = [...planIds.entries()].map(([id, r]) => `${id}(${r}행)`).join(', ')
    bad(
      [...planIds.values()][1],
      'plan_id',
      `한 파일에는 계획 하나(plan_id 하나)만 넣습니다: ${list}`,
    )
  }
  items.sort((a, b) => a.seq - b.seq)
  return {
    ok: errors.length === 0,
    planId: planIds.size ? [...planIds.keys()][0] : null,
    rowCount,
    items,
    errors,
  }
}

export function validateCsvText(text, opts) {
  const [header = [], ...rows] = parseCsv(text)
  return validatePlan(header, rows, opts)
}

// 같은 파일인지 볼 해시 (SHA-256, 안 되면 FNV-1a)
export async function hashText(text) {
  const subtle = globalThis.crypto?.subtle
  const buf = new TextEncoder().encode(text)
  if (subtle) {
    const d = await subtle.digest('SHA-256', buf)
    return [...new Uint8Array(d)].map((b) => b.toString(16).padStart(2, '0')).join('')
  }
  let h = 0x811c9dc5
  for (const b of buf) h = Math.imul(h ^ b, 0x01000193) >>> 0
  return `fnv-${h.toString(16)}-${buf.length}`
}
