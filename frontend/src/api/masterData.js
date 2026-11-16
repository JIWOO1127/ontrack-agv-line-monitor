// 기준정보 시트 읽기.
// server: GET /api/master-data/{sheet} 시트마다. 응답은 {sheet, columns, rows} 또는 {items, total} 둘 다 받는다.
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

// 서버 API가 열어 두지 않은 시트(404)를 저장소 사본으로 채운 목록. 마지막 서버 읽기 기준
export let fallbackSheets = []

// 저장소 사본 한 시트 (docs/design/master-data 복사본, 서버가 시작할 때 읽는 파일과 같음)
async function bundledSheet(name) {
  const entry = Object.entries(fakeLoaders).find(([path]) => baseName(path) === name)
  return entry ? structuredClone(await entry[1]()) : null
}

// 서버는 허용 목록(11/16: zones, stations, nodes, edges, routes, equipment, agvs, specs, codes, routing, settings)만 준다
// (T3-11 #27). 나머지(kits, inventory_policy 등)는 404 → 저장소 사본으로 채운다. 서버가 열면 서버 값을 쓴다.
async function fetchServerSheets() {
  const out = {}
  const fallback = []
  await Promise.all(
    MASTER_SHEETS.map(async (name) => {
      try {
        const body = await request('GET', `/api/master-data/${encodeURIComponent(name)}`)
        out[name] = normalizeSheet(name, body)
      } catch (e) {
        if (!(e instanceof ApiError && e.status === 404)) throw e
        const copy = await bundledSheet(name)
        if (copy) {
          out[name] = normalizeSheet(name, copy)
          fallback.push(name)
        } else if (REQUIRED_SHEETS.includes(name)) {
          throw e
        }
      }
    }),
  )
  fallbackSheets = fallback.sort()
  if (fallback.length)
    console.warn(`[기준정보] 서버에 없는 시트는 저장소 사본 사용: ${fallbackSheets.join(', ')}`)
  return out
}

/**
 * 기준정보 시트 전부. 키는 시트 파일 이름(zones, stations, nodes, ...), 값은 {sheet, columns, rows}.
 * @returns {Promise<Record<string, {sheet:string, columns:string[], rows:object[]}>>}
 */
export async function fetchMasterSheets() {
  return apiMode() === 'server' ? fetchServerSheets() : fetchFakeSheets()
}
