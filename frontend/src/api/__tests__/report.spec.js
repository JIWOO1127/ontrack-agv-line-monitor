import { afterEach, describe, expect, it, vi } from 'vitest'
import { fetchReportSources } from '../report'

const json = (body, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { 'content-type': 'application/json' } })

describe('보고서 원천 조회 (server 모드)', () => {
  afterEach(() => {
    vi.unstubAllEnvs()
    vi.restoreAllMocks()
  })

  it('실제 조회 API를 부르고, 실패한 원천만 실패로 담는다', async () => {
    vi.stubEnv('VITE_API_MODE', 'server')
    const calls = []
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (url) => {
      const path = String(url).split('?')[0]
      calls.push(path)
      if (path === '/api/vehicles')
        return json({
          items: [
            {
              body_no: 'PV5-1',
              spec: 'CARGO',
              status: 'DONE',
              completed_at: '2026-11-18T10:00:00+09:00',
            },
          ],
          total: 1,
        })
      if (path === '/api/equipments')
        return json({ status: 500, code: 'INTERNAL_ERROR', message: '서버 오류' }, 500)
      return json({ items: [], total: 0 })
    })

    const r = await fetchReportSources({ now: () => 123 })

    expect(r.fetchedAt).toBe(123)
    for (const p of ['/api/vehicles', '/api/recommendations', '/api/equipments'])
      expect(calls).toContain(p)
    // 매퍼를 거친 정규화 모양
    expect(r.sources.vehicles.ok).toBe(true)
    expect(r.sources.vehicles.items[0]).toMatchObject({ bodyNo: 'PV5-1', status: 'DONE' })
    expect(r.sources.equipments).toEqual({ ok: false, error: '서버 오류' })
    expect(Object.keys(r.sources).sort()).toEqual(['alerts', 'equipments', 'vehicles'])
    expect(r.sources.alerts).toEqual({ ok: true, items: [] })
  })
})

describe('보고서 원천 조회 (주입)', () => {
  it('원천 함수의 예외를 그 원천의 오류로 바꾼다', async () => {
    const r = await fetchReportSources({
      now: () => 1,
      sources: { a: async () => [1, 2], b: async () => Promise.reject(new Error('끊김')) },
    })
    expect(r.sources).toEqual({ a: { ok: true, items: [1, 2] }, b: { ok: false, error: '끊김' } })
  })
})
