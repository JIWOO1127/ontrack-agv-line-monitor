// 기준정보 시트 읽기.
// server: GET /api/master-data/snapshot 한 번에 16개 시트(T3-VVV). 저장소 사본은 쓰지 않는다.
// fake  : src/api/fake/master-data/*.json (= docs/design/master-data 복사본. Docker 빌드가 frontend/ 만 보므로 복사해 둠)
import { apiMode } from './mode'
import { ApiError, request } from './http'

// 3D 배치·발생기에 꼭 필요한 시트
export const REQUIRED_SHEETS = [
  'zones',
  'stations',
  'nodes',
  'edges',
  'equipment',
  'agvs',
  'specs',
  'routing',
  'settings',
]
// 없어도 되는 시트 (서버에 없으면 빼고 돌려준다)
export const OPTIONAL_SHEETS = [
  'kits',
  'inventory_policy',
  'codes',
  'routes',
  'route_matrix',
  'production_plan',
  'tags',
]
export const MASTER_SHEETS = [...REQUIRED_SHEETS, ...OPTIONAL_SHEETS]

// 파일 이름(확장자 뺀 것) → 불러오는 함수. 서버 모드 빌드에서는 따로 떨어진 조각이라 받지 않는다.
const fakeLoaders = import.meta.glob('./fake/master-data/*.json', { import: 'default' })

function baseName(path) {
  return path
    .split('/')
    .pop()
    .replace(/\.json$/, '')
}

// 시트 응답 하나 → {sheet, columns, rows}
export function normalizeSheet(name, body) {
  if (body && Array.isArray(body.rows)) {
    const columns =
      Array.isArray(body.columns) && body.columns.length ? body.columns : columnsOf(body.rows)
    return { sheet: body.sheet ?? name, columns, rows: body.rows }
  }
  const rows = Array.isArray(body) ? body : Array.isArray(body?.items) ? body.items : null
  if (!rows)
    throw new ApiError({
      status: 0,
      code: 'MASTER_DATA_INVALID',
      message: `기준정보 ${name} 시트 응답 형식이 다릅니다.`,
    })
  return { sheet: body?.sheet ?? name, columns: columnsOf(rows), rows }
}

function columnsOf(rows) {
  const seen = new Set()
  for (const r of rows) for (const k of Object.keys(r || {})) seen.add(k)
  return [...seen]
}

// 가짜 모드에서 관리 화면(masterAdmin.js)이 바꾼 기준정보. 있으면 파일 대신 이것을 준다(새로 고치면 사라짐)
let fakeOverride = null
export function setFakeMasterOverride(sheets) {
  fakeOverride = sheets ? structuredClone(sheets) : null
}

async function fetchFakeSheets() {
  if (fakeOverride) return structuredClone(fakeOverride)
  const out = {}
  const entries = Object.entries(fakeLoaders)
  const loaded = await Promise.all(entries.map(([, load]) => load()))
  entries.forEach(([path], i) => {
    // 복사본을 돌려준다: 받은 쪽이 고쳐도 다음 호출에 영향 없게
    out[baseName(path)] = structuredClone(loaded[i])
  })
  return out
}

// 서버: GET /api/master-data/snapshot 하나로 16개 시트를 받는다(T3-VVV, interface.md §4).
//   {version, applied_at, sheets:[{sheet(키), sheet_name, columns, rows}]}. 한 버전에서 읽으므로 시트끼리 섞이지 않는다.
//   예전에는 시트마다 GET하고 404(허용 목록 밖) 시트를 저장소 사본(옛 지도)으로 채웠다 → 단방향 지도와 어긋났다.
//   이제 사본은 fake 모드에서만 쓴다. snapshot에 없는 시트(버전 0이면 전부)는 빈 시트로 둔다.
async function fetchServerSheets() {
  const body = await request('GET', '/api/master-data/snapshot')
  if (!Array.isArray(body?.sheets))
    throw new ApiError({
      status: 0,
      code: 'MASTER_DATA_INVALID',
      message: '기준정보 snapshot 응답 형식이 다릅니다.',
    })
  const byKey = new Map(body.sheets.map((s) => [s?.sheet, s]))
  const out = {}
  for (const name of MASTER_SHEETS) {
    const s = byKey.get(name)
    // sheet 필드는 fake JSON과 같게 한글 시트 이름(sheet_name)을 넣는다
    out[name] = s
      ? normalizeSheet(name, { sheet: s.sheet_name ?? name, columns: s.columns, rows: s.rows })
      : { sheet: name, columns: [], rows: [] }
  }
  return out
}

/**
 * 기준정보 시트 전부. 키는 시트 파일 이름(zones, stations, nodes, ...), 값은 {sheet, columns, rows}.
 * @returns {Promise<Record<string, {sheet:string, columns:string[], rows:object[]}>>}
 */
export async function fetchMasterSheets() {
  return apiMode() === 'server' ? fetchServerSheets() : fetchFakeSheets()
}
