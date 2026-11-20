<script setup>
// 투입 계획 시트 (T3-66): 엑셀처럼 머리줄 = 양식 열, 칸에 바로 적거나 엑셀 표를 붙여 넣는다.
// - 칸에서 Ctrl+V: 여러 칸이면 그 칸부터 펼침(엑셀처럼). 머리줄까지 복사했으면 열 이름으로 맞춰 시트 전체를 바꿈
// - 화면 다른 곳의 Ctrl+V는 부모가 loadText()로 넘긴다
// - [검증하기]: 빈 행을 빼고 'upload'(행 목록). 부모가 CSV로 바꿔 uploadPlan
// 행 번호 = 엑셀 줄 번호(머리줄 1, 첫 행 2) = 검증 결과의 '행'. 검증에서 틀린 칸은 빨강, 고친 시각은 밑줄.
import { computed, nextTick, ref, watch } from 'vue'
import { PLAN_COLUMNS } from './planTemplate'
import { useControlLocale } from '@/domain/controlLocale'
import {
  COLUMN_LABELS,
  PRIORITY_OPTIONS,
  REQUIRED_COLUMNS,
  blankRow,
  fixTime,
  isBlankRow,
  parseTsv,
  planIdsOf,
  readPastedPlan,
  spreadInto,
} from './planPaste'
import './plans.css'

const START_ROWS = 5
const props = defineProps({
  errors: { type: Array, default: () => [] }, // 이 시트로 검증한 결과 errors [{row, field, reason}]
  busy: { type: Boolean, default: false },
})
const emit = defineEmits(['upload'])
const { t } = useControlLocale()
const columnLabel = (column) => {
  const translated = {
    plan_id: ['계획 ID', 'Plan ID', '計画ID', '计划ID'],
    seq: ['순번', 'Sequence', '順番', '序号'],
    spec: ['사양', 'Specification', '仕様', '规格'],
    qty: ['수량', 'Quantity', '数量', '数量'],
    priority: ['우선순위', 'Priority', '優先度', '优先级'],
    planned_start: ['계획 시작', 'Planned start', '開始予定', '计划开始'],
    note: ['비고', 'Note', '備考', '备注'],
  }
  return translated[column] ? t(...translated[column]) : COLUMN_LABELS[column]
}

const rows = ref(Array.from({ length: START_ROWS }, blankRow))
const fixes = ref(new Map()) // `${index}|${col}` → {from, to}
const stale = ref(new Set()) // 검증 뒤 고친 칸 (빨강을 끈다)
const notes = ref([])
const noteBad = ref(false)
const root = ref(null)
const required = new Set(REQUIRED_COLUMNS)

watch(
  () => props.errors,
  () => (stale.value = new Set()),
)

const filled = computed(() => rows.value.filter((r) => !isBlankRow(r)))
const planIds = computed(() => planIdsOf(filled.value))
const totalQty = computed(() =>
  filled.value.reduce(
    (s, r) => s + (Number.parseInt(r.qty, 10) > 0 ? Number.parseInt(r.qty, 10) : 0),
    0,
  ),
)
const errorAt = computed(() => {
  const m = new Map()
  for (const e of props.errors || []) {
    if (e?.row == null || !e.field) continue
    const k = `${e.row - 2}|${e.field}`
    m.set(k, [m.get(k), e.reason || e.message].filter(Boolean).join(' / '))
  }
  return m
})
const badCell = (i, c) => errorAt.value.has(`${i}|${c}`) && !stale.value.has(`${i}|${c}`)
const badRow = (i) => PLAN_COLUMNS.some((c) => badCell(i, c))
function cellTitle(i, c) {
  if (badCell(i, c)) return errorAt.value.get(`${i}|${c}`)
  const f = fixes.value.get(`${i}|${c}`)
  return f
    ? t(
        `엑셀 값 ${f.from} → ${f.to}`,
        `Excel value ${f.from} → ${f.to}`,
        `Excel値 ${f.from} → ${f.to}`,
        `Excel值 ${f.from} → ${f.to}`,
        `Giá trị Excel ${f.from} → ${f.to}`,
      )
    : undefined
}

function say(list, bad = false) {
  notes.value = list.filter(Boolean)
  noteBad.value = bad
}
function setFixes(list) {
  const m = new Map()
  for (const f of list) m.set(`${f.index}|${f.field}`, f)
  fixes.value = m
}
function touch(i, c) {
  const k = `${i}|${c}`
  if (fixes.value.has(k)) {
    const m = new Map(fixes.value)
    m.delete(k)
    fixes.value = m
  }
  if (errorAt.value.has(k)) stale.value = new Set([...stale.value, k])
}
function setCell(i, c, v) {
  rows.value[i][c] = v
  touch(i, c)
}
function onChange(i, c) {
  if (c !== 'planned_start') return
  const v = rows.value[i][c]
  const t = fixTime(v)
  if (t !== v) rows.value[i][c] = t
}

function replaceAll(parsed) {
  const list = parsed.rows.map((r) => ({ ...r }))
  while (list.length < START_ROWS) list.push(blankRow())
  rows.value = list
  setFixes(parsed.fixes)
  stale.value = new Set(PLAN_COLUMNS.flatMap((c) => list.map((_, i) => `${i}|${c}`)))
  say([
    t(
      `${parsed.rows.length}행을 붙여 넣었습니다.`,
      `Pasted ${parsed.rows.length} rows.`,
      `${parsed.rows.length}行を貼り付けました。`,
      `已粘贴${parsed.rows.length}行。`,
      `Đã dán ${parsed.rows.length} hàng.`,
    ),
    !parsed.hasHeader &&
      t(
        `머리줄(열 이름)이 없어 양식 순서(${PLAN_COLUMNS.join(', ')})로 읽었습니다.`,
        `No header row was found. Read in template order (${PLAN_COLUMNS.join(', ')}).`,
        `ヘッダー行がないためテンプレート順（${PLAN_COLUMNS.join(', ')}）で読み込みました。`,
        `未找到表头，已按模板顺序（${PLAN_COLUMNS.join(', ')}）读取。`,
        `Không có hàng tiêu đề. Đã đọc theo thứ tự mẫu (${PLAN_COLUMNS.join(', ')}).`,
      ),
    parsed.dropped.length &&
      t(
        `양식에 없는 열은 뺐습니다: ${parsed.dropped.join(', ')}`,
        `Ignored columns outside the template: ${parsed.dropped.join(', ')}`,
        `テンプレート外の列を除外しました：${parsed.dropped.join(', ')}`,
        `已忽略模板外的列：${parsed.dropped.join(', ')}`,
        `Đã bỏ các cột ngoài mẫu: ${parsed.dropped.join(', ')}`,
      ),
    parsed.fixes.length &&
      t(
        `엑셀 시각 ${parsed.fixes.length}칸을 HH:mm:ss로 바꿨습니다 (밑줄 친 칸).`,
        `Converted ${parsed.fixes.length} Excel time cells to HH:mm:ss (underlined cells).`,
        `Excel時刻${parsed.fixes.length}セルをHH:mm:ssに変換しました（下線セル）。`,
        `已将${parsed.fixes.length}个Excel时间单元格转换为HH:mm:ss（带下划线）。`,
        `Đã chuyển ${parsed.fixes.length} ô thời gian Excel sang HH:mm:ss (ô gạch chân).`,
      ),
  ])
}

/** 화면 아무 곳의 Ctrl+V (부모가 부름). 머리줄 기준으로 시트 전체를 바꾼다 */
function loadText(text) {
  const parsed = readPastedPlan(text)
  if (!parsed.ok) {
    say([parsed.error], true)
    return false
  }
  replaceAll(parsed)
  return true
}

// 칸 안의 Ctrl+V: 한 칸짜리는 그대로 두고, 여러 칸이면 펼친다
function onCellPaste(e, i, ci) {
  const text = e.clipboardData?.getData('text/plain') || ''
  if (!/[\t\r\n]/.test(text.replace(/[\r\n]+$/, ''))) return
  e.preventDefault()
  const parsed = readPastedPlan(text)
  if (parsed.ok && parsed.hasHeader) {
    replaceAll(parsed)
    return
  }
  const table = parseTsv(text)
  const { rows: next, fixes: fx } = spreadInto(rows.value, i, ci, table)
  rows.value = next
  const m = new Map(fixes.value)
  for (const f of fx) m.set(`${f.index}|${f.field}`, f)
  fixes.value = m
  const cols = PLAN_COLUMNS.slice(ci, ci + Math.max(...table.map((r) => r.length)))
  const touched = table.flatMap((_, dr) => cols.map((c) => `${i + dr}|${c}`))
  stale.value = new Set([...stale.value, ...touched])
  say([
    t(
      `${table.length}행 × ${cols.length}열을 붙여 넣었습니다.`,
      `Pasted ${table.length} rows × ${cols.length} columns.`,
      `${table.length}行 × ${cols.length}列を貼り付けました。`,
      `已粘贴${table.length}行 × ${cols.length}列。`,
      `Đã dán ${table.length} hàng × ${cols.length} cột.`,
    ),
    fx.length &&
      t(
        `엑셀 시각 ${fx.length}칸을 HH:mm:ss로 바꿨습니다 (밑줄 친 칸).`,
        `Converted ${fx.length} Excel time cells to HH:mm:ss (underlined cells).`,
        `Excel時刻${fx.length}セルをHH:mm:ssに変換しました（下線セル）。`,
        `已将${fx.length}个Excel时间单元格转换为HH:mm:ss（带下划线）。`,
        `Đã chuyển ${fx.length} ô thời gian Excel sang HH:mm:ss (ô gạch chân).`,
      ),
  ])
}

async function focusCell(i, ci) {
  await nextTick()
  root.value?.querySelector(`[data-cell="${i}-${ci}"]`)?.focus()
}
function onKey(e, i, ci) {
  if (e.isComposing) return
  if (e.key === 'Enter' || e.key === 'ArrowDown') {
    e.preventDefault()
    if (i + 1 >= rows.value.length) {
      if (e.key !== 'Enter') return
      rows.value.push(blankRow())
    }
    focusCell(i + 1, ci)
  } else if (e.key === 'ArrowUp' && i > 0) {
    e.preventDefault()
    focusCell(i - 1, ci)
  }
}

function addRow() {
  rows.value.push(blankRow())
  focusCell(rows.value.length - 1, 0)
}
function removeRow(i) {
  rows.value.splice(i, 1)
  if (!rows.value.length) rows.value.push(blankRow())
  setFixes([])
  stale.value = new Set(PLAN_COLUMNS.flatMap((c) => rows.value.map((_, k) => `${k}|${c}`)))
}
function clearAll() {
  rows.value = Array.from({ length: START_ROWS }, blankRow)
  setFixes([])
  stale.value = new Set()
  say([])
}

function upload() {
  const list = filled.value.map((r) => ({ ...r }))
  if (!list.length) {
    say(
      [
        t(
          '적은 행이 없습니다. 칸에 적거나 엑셀 표를 붙여 넣으세요.',
          'No rows were entered. Enter values or paste an Excel table.',
          '入力された行がありません。セルに入力するかExcel表を貼り付けてください。',
          '没有输入任何行。请输入内容或粘贴Excel表格。',
        ),
      ],
      true,
    )
    return
  }
  // 빈 행을 빼고 위로 당긴다 → 행 번호 = 올리는 CSV 줄 번호
  const keep = []
  rows.value.forEach((r, i) => !isBlankRow(r) && keep.push(i))
  const moved = new Map()
  for (const [k, f] of fixes.value) {
    const [i, c] = k.split('|')
    const n = keep.indexOf(Number(i))
    if (n >= 0) moved.set(`${n}|${c}`, f)
  }
  fixes.value = moved
  rows.value = list.map((r) => ({ ...r }))
  say([])
  emit('upload', list)
}

defineExpose({ loadText, rows })
</script>

<template>
  <div ref="root" class="sheet" data-test="plan-sheet">
    <div class="bar">
      <button
        type="button"
        class="pv-btn primary"
        data-test="sheet-upload"
        :disabled="busy"
        @click="upload"
      >
        {{
          busy
            ? t('검증하는 중…', 'Validating…', '検証中…', '正在验证…')
            : t('검증하기', 'Validate', '検証', '验证')
        }}
      </button>
      <button type="button" class="pv-btn" data-test="sheet-add" @click="addRow">
        {{ t('행 추가', 'Add row', '行を追加', '添加行') }}
      </button>
      <button type="button" class="pv-btn" data-test="sheet-clear" @click="clearAll">
        {{ t('모두 지우기', 'Clear all', 'すべて消去', '全部清除') }}
      </button>
      <span class="stat" data-test="sheet-stat">
        {{ filled.length }}{{ t('행', ' rows', '行', '行') }} ·
        {{ t('수량 합계', 'Total quantity', '数量合計', '数量合计') }}
        <b class="mono">{{ totalQty }}</b>
        <template v-if="planIds.length">
          · <span class="mono">{{ planIds.join(', ') }}</span></template
        >
        <span v-if="planIds.length > 1" class="warn">
          ·
          {{
            t(
              '계획 ID는 한 번에 하나만',
              'Only one plan ID at a time',
              '計画IDは一度に1つだけ',
              '每次只能使用一个计划ID',
            )
          }}</span
        >
      </span>
    </div>
    <ul v-if="notes.length" class="notes" :class="{ bad: noteBad }" data-test="sheet-notes">
      <li v-for="(n, k) in notes" :key="k">{{ n }}</li>
    </ul>

    <div class="grid-wrap">
      <table class="grid">
        <colgroup>
          <col class="c-no" />
          <col v-for="c in PLAN_COLUMNS" :key="c" :class="`c-${c}`" />
          <col class="c-del" />
        </colgroup>
        <thead>
          <tr>
            <th class="no">1</th>
            <th
              v-for="c in PLAN_COLUMNS"
              :key="c"
              :class="{ req: required.has(c) }"
              :title="
                required.has(c)
                  ? t('필수', 'Required', '必須', '必填')
                  : t('비워도 됨', 'Optional', '任意', '可选')
              "
            >
              <span class="mono">{{ c }}</span
              ><i v-if="required.has(c)" class="star">*</i>
              <small>{{ columnLabel(c) }}</small>
            </th>
            <th class="del" />
          </tr>
        </thead>
        <tbody>
          <tr
            v-for="(r, i) in rows"
            :key="i"
            :class="{ 'row-bad': badRow(i) }"
            data-test="sheet-row"
          >
            <td class="no mono">{{ i + 2 }}</td>
            <td
              v-for="(c, ci) in PLAN_COLUMNS"
              :key="c"
              :class="{ 'cell-bad': badCell(i, c), 'cell-fixed': fixes.has(`${i}|${c}`) }"
              :title="cellTitle(i, c)"
            >
              <input
                :value="r[c]"
                :data-cell="`${i}-${ci}`"
                :data-col="c"
                :list="c === 'priority' ? 'pv-priority-options' : undefined"
                :placeholder="i === 0 ? columnLabel(c) : ''"
                :class="{ mono: c !== 'note' && c !== 'priority' }"
                :aria-label="`${i + 2}${t('행', ' row', '行', '行')} ${columnLabel(c)}`"
                spellcheck="false"
                autocomplete="off"
                @input="setCell(i, c, $event.target.value)"
                @change="onChange(i, c)"
                @paste="onCellPaste($event, i, ci)"
                @keydown="onKey($event, i, ci)"
              />
            </td>
            <td class="del">
              <button
                type="button"
                class="x"
                :aria-label="
                  t(
                    `${i + 2}행 지우기`,
                    `Delete row ${i + 2}`,
                    `${i + 2}行を削除`,
                    `删除第${i + 2}行`,
                    `Xóa hàng ${i + 2}`,
                  )
                "
                :title="t('행 지우기', 'Delete row', '行を削除', '删除行')"
                @click="removeRow(i)"
              >
                ×
              </button>
            </td>
          </tr>
        </tbody>
      </table>
      <datalist id="pv-priority-options">
        <option v-for="p in PRIORITY_OPTIONS" :key="p" :value="p" />
      </datalist>
    </div>
  </div>
</template>

<style scoped>
.sheet {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.bar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.stat {
  margin-left: auto;
  color: var(--text-2);
  font-size: var(--fs-sm);
}
.stat .warn,
.notes .warn {
  color: var(--warning);
}
.notes {
  margin: 0;
  padding: 6px 10px 6px 26px;
  border-left: 3px solid var(--line-strong);
  background: var(--surface-2);
  color: var(--text-2);
  font-size: var(--fs-sm);
  line-height: 1.6;
}
.notes.bad {
  border-left-color: var(--critical);
  background: var(--critical-bg);
  color: var(--critical);
}
.grid-wrap {
  max-height: 420px;
  overflow: auto;
  border: 1px solid var(--line-strong);
  border-radius: 2px;
}
.grid {
  width: 100%;
  min-width: 860px;
  border-collapse: collapse;
  table-layout: fixed;
  font-size: var(--fs-md);
}
.c-no {
  width: 40px;
}
.c-seq,
.c-qty {
  width: 70px;
}
.c-spec,
.c-priority {
  width: 120px;
}
.c-planned_start {
  width: 120px;
}
.c-plan_id {
  width: 170px;
}
.c-del {
  width: 32px;
}
.grid th,
.grid td {
  height: 30px;
  padding: 0;
  border: 1px solid var(--line);
}
.grid thead th {
  position: sticky;
  top: 0;
  z-index: 1;
  padding: 4px 8px;
  background: var(--surface-2);
  color: var(--text-2);
  font-size: var(--fs-sm);
  font-weight: 600;
  text-align: left;
  line-height: 1.25;
}
.grid thead th.req {
  background: var(--surface-3);
  color: var(--text);
}
.grid thead th small {
  display: block;
  font-weight: 400;
  color: var(--text-3);
  font-size: var(--fs-xs);
}
.star {
  margin-left: 2px;
  color: var(--critical);
  font-style: normal;
}
.grid .no {
  background: var(--surface-2);
  color: var(--text-3);
  font-size: var(--fs-xs);
  text-align: center;
}
.grid input {
  display: block;
  width: 100%;
  height: 100%;
  min-height: 30px;
  padding: 0 8px;
  border: 0;
  background: transparent;
  color: var(--text);
  font: inherit;
  box-sizing: border-box;
}
.grid input.mono {
  font-family: var(--font-mono);
  font-variant-numeric: tabular-nums;
}
.grid input::placeholder {
  color: var(--text-3);
}
.grid input:focus {
  outline: 2px solid var(--text);
  outline-offset: -2px;
  background: var(--surface);
}
.row-bad .no {
  color: var(--critical);
  font-weight: 600;
}
.cell-bad {
  background: var(--critical-bg);
}
.cell-bad input {
  color: var(--critical);
}
.cell-fixed input {
  text-decoration: underline dotted;
  text-underline-offset: 3px;
}
.grid .del {
  text-align: center;
  background: var(--surface-2);
}
.x {
  width: 100%;
  height: 100%;
  border: 0;
  background: transparent;
  color: var(--text-3);
  cursor: pointer;
  font-size: 15px;
}
.x:hover {
  color: var(--critical);
}
</style>
