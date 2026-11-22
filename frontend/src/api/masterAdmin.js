// 기준정보 관리 (docs/api/master-data-admin.md, 초안). 화면 T3-23 · 서버 T3-24.
// server: GET /api/master-data/versions, POST|PATCH|DELETE /api/master-data/{sheet}/rows[/{id}] (If-Match: 버전),
//         POST /api/master-data/imports?dry_run=true (검증) → POST /api/master-data/imports + If-Match: current_version (반영),
//         GET /api/master-data/export (XLSX)
// fake  : 기준정보 사본을 메모리에 두고, 바꿀 때마다 전체 검사(validateMaster)를 다시 돌린다.
//         원래 파일에 있던 오류는 빼고 새로 생긴 오류만 400으로 돌려준다. 바꾼 사본은 3D도 쓴다(새로 고치면 사라짐).
//         Excel 읽기는 라이브러리가 필요해서(AGENTS.md §10) 가짜 모드 올리기는 파일 형식만 보고 버전만 올린다.
//         Excel 내보내기는 지금 사본으로 .xlsx를 직접 만든다(domain/master/xlsxWrite, 의존성 없음, T3-57).
import { apiMode } from './mode'
import { ApiError, itemsOf, request, requestBlob } from './http'
import { mapMasterApplied, mapMasterVersion } from './mappers'
import { fetchMasterSheets, setFakeMasterOverride, OPTIONAL_SHEETS } from './masterData'
import { resetFakeGenerator } from './fake/runtime'
import { fakeCurrentUser } from './auth'
import { EDITABLE_SHEETS, checkRow, keyOf } from '@/domain/master/adminFields'
import { validateMaster } from '@/domain/master/validate'
import { SHEET_NAME } from '@/domain/master/sheetDefs'
import { XLSX_TYPE, masterXlsx } from '@/domain/master/xlsxWrite'

const isServer = () => apiMode() === 'server'
export const EXPORT_FILENAME = 'ontrack-master-data.xlsx'

const str = (v) => (v == null ? '' : String(v).trim())
const sheetLabel = (sheet) => EDITABLE_SHEETS[sheet]?.label ?? SHEET_NAME[sheet] ?? sheet

function assertEditable(sheet) {
  if (!EDITABLE_SHEETS[sheet])
    throw new ApiError({
      status: 400,
      code: 'VALIDATION_ERROR',
      message: `${sheet} 시트는 화면에서 고칠 수 없습니다. Excel 올리기를 쓰세요.`,
    })
}

const validationError = (errors, message = '기준정보 검증에 실패했습니다') =>
  new ApiError({ status: 400, code: 'VALIDATION_ERROR', message, errors })
const conflict = (message) => new ApiError({ status: 409, code: 'CONFLICT', message })
const notFound = (message) => new ApiError({ status: 404, code: 'NOT_FOUND', message })

/* ───────── fake 저장소 ───────── */
let fake = null // { sheets, baseline:Set<string>, versions:[] }

const sig = (e) => `${e.sheet}|${e.field}|${e.message}`
const checkAll = (sheets) => validateMaster(sheets, { optional: OPTIONAL_SHEETS })

async function fakeStore() {
  if (fake) return fake
  const sheets = await fetchMasterSheets()
  fake = {
    sheets,
    baseline: new Set(checkAll(sheets).errors.map(sig)),
    versions: [
      {
        version: 1,
        appliedAt: Date.now(),
        appliedBy: 'system',
        source: 'FILE',
        summary: '저장소 기준정보 파일',
      },
    ],
  }
  return fake
}

// 테스트용
export function resetFakeMasterAdmin() {
  fake = null
  setFakeMasterOverride(null)
}

const currentVersion = (store) => store.versions[0].version

function checkIfMatch(store, ifMatch) {
  if (ifMatch == null) return
  const now = currentVersion(store)
  if (Number(ifMatch) !== now)
    throw conflict(`다른 사람이 먼저 기준정보를 바꿨습니다 (지금 v${now}). 다시 읽고 시도하세요.`)
}

// 바꾼 사본으로 전체 검사 → 새 오류가 없으면 적용하고 새 버전
function applyFake(store, next, source, summary) {
  const fresh = checkAll(next).errors.filter((e) => !store.baseline.has(sig(e)))
  if (fresh.length)
    throw validationError(
      fresh.map((e) => ({
        sheet: e.sheet,
        row: e.row,
        field: e.field ?? '',
        reason: e.message,
      })),
    )
  const u = fakeCurrentUser()
  const v = {
    version: currentVersion(store) + 1,
    appliedAt: Date.now(),
    appliedBy: u?.employeeNo ?? '',
    source,
    summary,
  }
  store.sheets = next
  store.versions.unshift(v)
  setFakeMasterOverride(next)
  // 가짜 데이터 발생기도 새 기준정보로 다시 만든다 (관제 화면에 다시 들어가면 새 배치·AGV로 움직임)
  resetFakeGenerator(null)
  return v
}

// 시트 머리글 순서대로 모든 열을 채운 행 (validateMaster가 열 순서를 본다)
function orderedRow(columns, values) {
  return Object.fromEntries(columns.map((c) => [c, values[c] === undefined ? null : values[c]]))
}

function findIndex(sheetBody, key, id) {
  return sheetBody.rows.findIndex((r) => str(r[key]) === str(id))
}

async function fakeAdd(sheet, row, ifMatch) {
  const store = await fakeStore()
  checkIfMatch(store, ifMatch)
  const key = keyOf(sheet)
  const errs = checkRow(sheet, row)
  if (errs.length) throw validationError(errs)
  const body = store.sheets[sheet]
  if (findIndex(body, key, row[key]) >= 0)
    throw conflict(`${sheetLabel(sheet)} ${row[key]}는 이미 있습니다.`)
  const next = structuredClone(store.sheets)
  const added = orderedRow(body.columns, row)
  next[sheet].rows.push(added)
  const v = applyFake(store, next, 'EDIT', `${sheetLabel(sheet)} ${row[key]} 추가`)
  return { version: v.version, appliedAt: v.appliedAt, row: structuredClone(added) }
}

async function fakeUpdate(sheet, id, patch, ifMatch) {
  const store = await fakeStore()
  checkIfMatch(store, ifMatch)
  const key = keyOf(sheet)
  const body = store.sheets[sheet]
  const i = findIndex(body, key, id)
  if (i < 0) throw notFound(`${sheetLabel(sheet)} ${id}를 찾을 수 없습니다.`)
  if (key in patch && str(patch[key]) !== str(id))
    throw validationError([
      { field: key, reason: 'ID는 바꿀 수 없습니다. 새로 추가하고 옛 행을 지우세요' },
    ])
  const errs = checkRow(sheet, patch, { partial: true })
  if (errs.length) throw validationError(errs)
  const next = structuredClone(store.sheets)
  const merged = orderedRow(body.columns, { ...body.rows[i], ...patch })
  next[sheet].rows[i] = merged
  const changed = Object.keys(patch).filter((k) => k !== key)
  const v = applyFake(
    store,
    next,
    'EDIT',
    `${sheetLabel(sheet)} ${id} 수정 (${changed.join(', ') || '변경 없음'})`,
  )
  return { version: v.version, appliedAt: v.appliedAt, row: structuredClone(merged) }
}

// 지우면 참조가 끊기는 설비 (스테이션·태그)
function referencesTo(sheets, equipId) {
  const st = (sheets.stations?.rows ?? [])
    .filter((s) => str(s.equip_id) === str(equipId))
    .map((s) => s.station_id)
  const tags = (sheets.tags?.rows ?? []).filter((t) => str(t.equip_id) === str(equipId)).length
  return { st, tags }
}

async function fakeDelete(sheet, id, ifMatch) {
  const store = await fakeStore()
  checkIfMatch(store, ifMatch)
  const key = keyOf(sheet)
  const i = findIndex(store.sheets[sheet], key, id)
  if (i < 0) throw notFound(`${sheetLabel(sheet)} ${id}를 찾을 수 없습니다.`)
  if (sheet === 'equipment') {
    const { st, tags } = referencesTo(store.sheets, id)
    if (st.length || tags) {
      const who = [st.join(', '), tags ? `태그 ${tags}개` : ''].filter(Boolean).join(', ')
      throw conflict(`${who}가 ${id}를 참조합니다. 먼저 참조하는 행을 고치세요.`)
    }
  }
  // 작업 중인 AGV 삭제 막기(409)는 서버가 FMS 상태로 판단한다. 가짜 모드는 보지 않는다.
  const next = structuredClone(store.sheets)
  next[sheet].rows.splice(i, 1)
  const v = applyFake(store, next, 'EDIT', `${sheetLabel(sheet)} ${id} 삭제`)
  return { version: v.version, appliedAt: v.appliedAt, row: null }
}

const isXlsx = (file) => /\.xlsx$/i.test(file?.name ?? '')

async function fakeImport(file) {
  const store = await fakeStore()
  if (!isXlsx(file))
    throw validationError([
      { sheet: null, row: null, field: 'file', reason: 'xlsx 파일만 올릴 수 있습니다' },
    ])
  // 가짜 모드는 내용을 읽지 않는다 (라이브러리 없음). 서버 모드에서 실제로 반영된다.
  const v = applyFake(
    store,
    structuredClone(store.sheets),
    'IMPORT',
    `${file.name} 올림 (가짜 모드: 내용은 반영하지 않음)`,
  )
  return { version: v.version, appliedAt: v.appliedAt, row: null }
}

/* ───────── 공개 함수 ───────── */

/** JSON으로 고른 기준정보 적용 (T3-50, 목업 FE-MST-05). 가짜 모드 시연 전용.
 *  서버에는 JSON 반영 API가 없다(반영은 Excel 올리기) → 서버 모드면 NOT_AVAILABLE.
 *  sheets = 지금 기준정보에 올린 시트를 덮은 전체, keys = 올린 시트 키 */
export function canApplyJson() {
  return !isServer()
}
export async function applyMasterJson(sheets, keys = []) {
  if (isServer())
    throw new ApiError({
      status: 0,
      code: 'NOT_AVAILABLE',
      message: '서버 모드에서는 JSON으로 반영할 수 없습니다. Excel 올리기를 쓰세요.',
    })
  const store = await fakeStore()
  const names = keys.map((k) => sheetLabel(k)).join(', ') || '없음'
  // 화면이 넘긴 값은 Vue 반응형 프록시일 수 있어 structuredClone이 안 된다 → JSON으로 복사 (기준정보는 JSON 값뿐)
  const copy = JSON.parse(JSON.stringify(sheets))
  const v = applyFake(store, copy, 'FILE', `JSON 적용: ${names}`)
  return { version: v.version, appliedAt: v.appliedAt, row: null }
}
const ifMatchHeader = (version) => (version == null ? undefined : { 'If-Match': String(version) })
const rowUrl = (sheet, id) =>
  `/api/master-data/${encodeURIComponent(sheet)}/rows` +
  (id == null ? '' : `/${encodeURIComponent(id)}`)

/** 버전 목록 (최근 것이 위). @returns {Promise<{version, appliedAt, appliedBy, source, summary}[]>} */
export async function fetchVersions() {
  if (isServer())
    return itemsOf(await request('GET', '/api/master-data/versions'))
      .map(mapMasterVersion)
      .filter(Boolean)
      .sort((a, b) => b.version - a.version)
  const store = await fakeStore()
  return store.versions.map((v) => ({ ...v }))
}

/**
 * 행 추가. 성공 {version, appliedAt, row}. 검증 실패 400(errors[{field, reason}]), 중복 409.
 * @param {{version?: number}} [opts] version = 화면이 읽은 버전(If-Match)
 */
export async function addRow(sheet, row, { version } = {}) {
  assertEditable(sheet)
  if (!isServer()) return fakeAdd(sheet, row, version)
  return mapMasterApplied(
    await request('POST', rowUrl(sheet), { json: row, headers: ifMatchHeader(version) }),
  )
}

/** 행 수정. patch = 바꿀 필드만. 키 열은 못 바꿈(400). */
export async function updateRow(sheet, id, patch, { version } = {}) {
  assertEditable(sheet)
  if (!isServer()) return fakeUpdate(sheet, id, patch, version)
  return mapMasterApplied(
    await request('PATCH', rowUrl(sheet, id), { json: patch, headers: ifMatchHeader(version) }),
  )
}

/** 행 삭제. 참조 중이면 409(message에 이유). */
export async function deleteRow(sheet, id, { version } = {}) {
  assertEditable(sheet)
  if (!isServer()) return fakeDelete(sheet, id, version)
  return mapMasterApplied(
    await request('DELETE', rowUrl(sheet, id), { headers: ifMatchHeader(version) }),
  )
}

/**
 * Excel 통째로 반영. 실패 400 errors[{sheet, row, field, reason}].
 * 서버는 두 단계(master-data-admin.md 3.5): ① dry_run=true로 검증 → ② 응답 current_version을 If-Match에 넣어 반영.
 * 검증에서 틀린 곳이 있으면 ②를 보내지 않고, 반영 실패와 같은 400 모양으로 던진다(화면은 틀린 곳 표).
 */
export async function importWorkbook(file) {
  if (!isServer()) return fakeImport(file)
  const formOf = () => {
    const form = new FormData() // 요청마다 새로 만든다(본문은 한 번만 보낼 수 있다)
    form.append('file', file)
    return form
  }
  const check = await request('POST', '/api/master-data/imports', {
    form: formOf(),
    query: { dry_run: true },
  })
  if (!check?.ok)
    throw validationError(check?.errors ?? [], '기준정보 검증에 실패했습니다. 반영하지 않았습니다')
  return mapMasterApplied(
    await request('POST', '/api/master-data/imports', {
      form: formOf(),
      headers: ifMatchHeader(check.current_version), // 버전 0이어도 'If-Match: 0'
    }),
  )
}

/** Excel 내보내기. 가짜 모드는 지금 기준정보 사본(화면에서 고친 것 포함)으로 만든다.
 * @returns {Promise<{blob: Blob, filename: string}>} */
export async function exportWorkbook() {
  if (!isServer()) {
    const store = await fakeStore()
    const blob = new Blob([masterXlsx(store.sheets)], { type: XLSX_TYPE })
    return { blob, filename: EXPORT_FILENAME }
  }
  return requestBlob('/api/master-data/export', { fallbackName: EXPORT_FILENAME })
}
