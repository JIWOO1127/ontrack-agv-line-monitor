// @vitest-environment node
import { describe, it, expect, vi, afterEach } from 'vitest'
import { readdirSync, readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import process from 'node:process'
import { fetchMasterSheets, MASTER_SHEETS, normalizeSheet, REQUIRED_SHEETS } from '../masterData'

// vitest root = frontend/
const FAKE_DIR = resolve(process.cwd(), 'src/api/fake/master-data')
const DOCS_DIR = resolve(process.cwd(), '../docs/design/master-data')
const jsonFiles = (dir) =>
  readdirSync(dir)
    .filter((f) => f.endsWith('.json'))
    .sort()

const json = (status, body) => ({
  status,
  ok: status < 300,
  headers: new Headers({ 'content-type': 'application/json' }),
  text: async () => JSON.stringify(body),
})

describe('기준정보 fake 복사본', () => {
  it('src/api/fake/master-data 와 docs/design/master-data 내용이 같다 (원본을 고치면 복사본도 고칠 것)', () => {
    expect(jsonFiles(FAKE_DIR)).toEqual(jsonFiles(DOCS_DIR))
    for (const f of jsonFiles(DOCS_DIR)) {
      const a = JSON.parse(readFileSync(resolve(FAKE_DIR, f), 'utf8'))
      const b = JSON.parse(readFileSync(resolve(DOCS_DIR, f), 'utf8'))
      expect({ file: f, data: a }).toEqual({ file: f, data: b })
    }
  })
})

describe('fetchMasterSheets (fake)', () => {
  it('시트 파일 이름을 키로 {sheet, columns, rows}를 돌려준다', async () => {
    const s = await fetchMasterSheets()
    for (const name of REQUIRED_SHEETS) {
      expect(Object.keys(s)).toContain(name)
      expect(Array.isArray(s[name].rows)).toBe(true)
      expect(Array.isArray(s[name].columns)).toBe(true)
    }
    expect(s.agvs.rows.map((r) => r.agv_id)).toContain('AGV-B01')
  })

  it('복사본을 주므로 고쳐도 다음 호출에 영향이 없다', async () => {
    const a = await fetchMasterSheets()
    a.zones.rows.length = 0
    const b = await fetchMasterSheets()
    expect(b.zones.rows.length).toBeGreaterThan(0)
  })
})

// 서버 모드는 GET /api/master-data/snapshot 하나로 16개 시트를 받는다(T3-VVV, interface.md §4).
// 버전 하나에서 읽으므로 시트끼리 버전이 섞이지 않는다. 저장소 사본(옛 지도)은 fake 모드에서만 쓴다.
describe('fetchMasterSheets (server)', () => {
  afterEach(() => {
    vi.unstubAllEnvs()
    vi.restoreAllMocks()
  })

  const sheet = (key, sheetName, rows) => ({
    sheet: key,
    sheet_name: sheetName,
    columns: Object.keys(rows[0] ?? {}),
    rows,
  })

  it('GET /api/master-data/snapshot 한 번으로 16개 시트를 받는다', async () => {
    vi.stubEnv('VITE_API_MODE', 'server')
    const all = MASTER_SHEETS.map((k) => sheet(k, `이름-${k}`, [{ id: k }]))
    globalThis.fetch = vi.fn(async () =>
      json(200, { version: 1, applied_at: '2026-11-22T17:00:00+09:00', sheets: all }),
    )
    const s = await fetchMasterSheets()
    expect(globalThis.fetch).toHaveBeenCalledTimes(1)
    expect(globalThis.fetch.mock.calls[0][0]).toBe('/api/master-data/snapshot')
    expect(Object.keys(s).sort()).toEqual([...MASTER_SHEETS].sort())
    expect(s.zones).toEqual({ sheet: '이름-zones', columns: ['id'], rows: [{ id: 'zones' }] })
    expect(s.route_matrix.rows).toEqual([{ id: 'route_matrix' }])
  })

  it('snapshot에 없는 시트는 저장소 사본(옛 지도)으로 채우지 않고 빈 시트로 둔다', async () => {
    vi.stubEnv('VITE_API_MODE', 'server')
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {})
    globalThis.fetch = vi.fn(async () =>
      json(200, {
        version: 1,
        applied_at: null,
        sheets: [sheet('zones', '구역', [{ zone_id: 'BF' }])],
      }),
    )
    const s = await fetchMasterSheets()
    expect(s.zones.rows).toEqual([{ zone_id: 'BF' }])
    for (const name of ['routing', 'settings', 'route_matrix', 'kits']) {
      expect(s[name]).toEqual({ sheet: name, columns: [], rows: [] })
    }
    expect(warn).not.toHaveBeenCalled()
  })

  it('버전 0(sheets 빈 배열)이면 16개 시트가 모두 빈 시트다', async () => {
    vi.stubEnv('VITE_API_MODE', 'server')
    globalThis.fetch = vi.fn(async () => json(200, { version: 0, applied_at: null, sheets: [] }))
    const s = await fetchMasterSheets()
    expect(Object.keys(s).sort()).toEqual([...MASTER_SHEETS].sort())
    for (const name of MASTER_SHEETS) expect(s[name].rows).toEqual([])
  })

  it('오류는 그대로 던진다(404도 사본으로 바꾸지 않는다)', async () => {
    vi.stubEnv('VITE_API_MODE', 'server')
    globalThis.fetch = vi.fn(async () =>
      json(500, { status: 500, code: 'INTERNAL_ERROR', message: '', errors: [] }),
    )
    await expect(fetchMasterSheets()).rejects.toMatchObject({ status: 500 })
    globalThis.fetch = vi.fn(async () =>
      json(404, { status: 404, code: 'NOT_FOUND', message: '', errors: [] }),
    )
    await expect(fetchMasterSheets()).rejects.toMatchObject({ status: 404 })
  })

  it('snapshot 모양이 다르면 MASTER_DATA_INVALID', async () => {
    vi.stubEnv('VITE_API_MODE', 'server')
    globalThis.fetch = vi.fn(async () => json(200, { version: 1 }))
    await expect(fetchMasterSheets()).rejects.toMatchObject({ code: 'MASTER_DATA_INVALID' })
  })

  it('normalizeSheet: 모양이 다르면 MASTER_DATA_INVALID, 빈 배열은 빈 시트', () => {
    expect(() => normalizeSheet('nodes', { foo: 1 })).toThrow('형식')
    expect(normalizeSheet('x', [])).toEqual({ sheet: 'x', columns: [], rows: [] })
  })
})
