// @vitest-environment node
import { describe, it, expect, vi, afterEach } from 'vitest'
import { readdirSync, readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import process from 'node:process'
import { fallbackSheets, fetchMasterSheets, normalizeSheet, REQUIRED_SHEETS } from '../masterData'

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

describe('fetchMasterSheets (server)', () => {
  afterEach(() => {
    vi.unstubAllEnvs()
    vi.restoreAllMocks()
  })

  it('시트마다 GET, {items,total}과 {sheet,columns,rows} 둘 다 받는다', async () => {
    vi.stubEnv('VITE_API_MODE', 'server')
    globalThis.fetch = vi.fn(async (url) => {
      const name = url.split('/').pop()
      if (name === 'zones')
        return json(200, { sheet: '구역', columns: ['zone_id'], rows: [{ zone_id: 'BF' }] })
      return json(200, { items: [{ id: name, v: 1 }], total: 1 })
    })
    const s = await fetchMasterSheets()
    expect(s.zones).toEqual({ sheet: '구역', columns: ['zone_id'], rows: [{ zone_id: 'BF' }] })
    expect(s.nodes).toEqual({ sheet: 'nodes', columns: ['id', 'v'], rows: [{ id: 'nodes', v: 1 }] })
    expect(fallbackSheets).toEqual([])
  })

  it('서버가 열어 두지 않은 시트(404)는 저장소 사본으로 채운다 (서버 허용 목록 9개)', async () => {
    vi.stubEnv('VITE_API_MODE', 'server')
    vi.spyOn(console, 'warn').mockImplementation(() => {})
    const API = [
      'zones',
      'stations',
      'nodes',
      'edges',
      'routes',
      'equipment',
      'agvs',
      'specs',
      'codes',
    ]
    globalThis.fetch = vi.fn(async (url) => {
      const name = url.split('/').pop()
      if (API.includes(name))
        return json(200, { sheet: name, sheet_name: name, rows: [{ from: 'server' }] })
      return json(404, { status: 404, code: 'NOT_FOUND', message: '', errors: [] })
    })
    const s = await fetchMasterSheets()
    expect(s.zones.rows).toEqual([{ from: 'server' }])
    expect(s.routing.rows.length).toBeGreaterThan(0)
    expect(s.settings.rows.length).toBeGreaterThan(0)
    expect(fallbackSheets).toEqual([
      'inventory_policy',
      'kits',
      'production_plan',
      'route_matrix',
      'routing',
      'settings',
      'tags',
    ])
  })

  it('404가 아닌 오류는 그대로 던진다', async () => {
    vi.stubEnv('VITE_API_MODE', 'server')
    globalThis.fetch = vi.fn(async () =>
      json(500, { status: 500, code: 'INTERNAL_ERROR', message: '', errors: [] }),
    )
    await expect(fetchMasterSheets()).rejects.toMatchObject({ status: 500 })
  })

  it('normalizeSheet: 모양이 다르면 MASTER_DATA_INVALID, 빈 배열은 빈 시트', () => {
    expect(() => normalizeSheet('nodes', { foo: 1 })).toThrow('형식')
    expect(normalizeSheet('x', [])).toEqual({ sheet: 'x', columns: [], rows: [] })
  })
})
