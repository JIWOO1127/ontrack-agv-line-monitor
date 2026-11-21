import { afterEach, describe, expect, it, vi } from 'vitest'
import { fetchReportSources, requestInterpretation } from '../report'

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

describe('보고서 원천 조회 (종류별 keys)', () => {
  it('keys에 적은 원천만 부른다 (가짜 모드에도 tasks·kitStocks·agvs·plans·master가 있다)', async () => {
    const r = await fetchReportSources({
      keys: ['tasks', 'kitStocks', 'agvs', 'plans', 'master'],
      now: () => 7,
    })
    expect(Object.keys(r.sources).sort()).toEqual(['agvs', 'kitStocks', 'master', 'plans', 'tasks'])
    expect(Object.values(r.sources).filter((x) => !x.ok)).toEqual([])
    // 기준정보는 시트 이름과 행 목록으로 담긴다
    const zones = r.sources.master.items.find((x) => x.name === 'zones')
    expect(zones.rows.some((z) => z.zone_id === 'M3')).toBe(true)
    expect(r.sources.agvs.items.length).toBeGreaterThan(0)
  })

  it('keys가 없으면 관제 근무 정리의 세 원천만 부른다', async () => {
    const r = await fetchReportSources({ now: () => 7 })
    expect(Object.keys(r.sources).sort()).toEqual(['alerts', 'equipments', 'vehicles'])
  })
})

describe('AI 해석 요청', () => {
  afterEach(() => {
    vi.unstubAllEnvs()
    vi.restoreAllMocks()
  })

  it('server 모드: POST /api/reports/interpretations {summary} → 모델 문장 그대로', async () => {
    vi.stubEnv('VITE_API_MODE', 'server')
    document.cookie = 'XSRF-TOKEN=t1'
    let sent
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (url, init) => {
      sent = { url: String(url), init }
      return json({
        model: 'llama3.2:latest',
        text: '  운영상 의미: 문장  ',
        generated_at: '2026-11-18T10:30:00+09:00',
        unverified_numbers: ['4.2'],
      })
    })
    const out = await requestInterpretation({ production: { status: 'ok' } })
    expect(sent.url).toBe('/api/reports/interpretations')
    expect(sent.init.method).toBe('POST')
    expect(JSON.parse(sent.init.body)).toEqual({ summary: { production: { status: 'ok' } } })
    expect(out).toEqual({
      model: 'llama3.2:latest',
      text: '운영상 의미: 문장',
      generatedAt: Date.parse('2026-11-18T10:30:00+09:00'),
      unverifiedNumbers: ['4.2'],
    })
  })

  it('server 모드: 503이면 서버 메시지로 실패한다', async () => {
    vi.stubEnv('VITE_API_MODE', 'server')
    document.cookie = 'XSRF-TOKEN=t1'
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(
      json({ status: 503, code: 'AI_UNAVAILABLE', message: '연결하지 못했습니다.' }, 503),
    )
    await expect(requestInterpretation({ a: 1 })).rejects.toMatchObject({
      status: 503,
      code: 'AI_UNAVAILABLE',
      message: '연결하지 못했습니다.',
    })
  })

  it('가짜 모드: 문장을 만들지 않고 실패한다', async () => {
    const spy = vi.spyOn(globalThis, 'fetch')
    await expect(requestInterpretation({ a: 1 })).rejects.toMatchObject({ code: 'AI_UNAVAILABLE' })
    expect(spy).not.toHaveBeenCalled()
  })

  describe('개발·발표용 AI 연결 (VITE_AI_URL, 개발 서버에서만)', () => {
    const URL_AI = 'http://127.0.0.1:8787/api/reports/interpretations'
    const okBody = {
      model: 'qwen3:4b',
      text: '병목 해석:\n문장',
      generated_at: '2026-11-21T13:00:00+09:00',
      unverified_numbers: [],
    }

    it('가짜 모드에서도 주소를 주면 그 서버로 {summary}를 보내 문장을 받는다 (로그인·CSRF 없이)', async () => {
      vi.stubEnv('VITE_AI_URL', URL_AI)
      let sent
      vi.spyOn(globalThis, 'fetch').mockImplementation(async (url, init) => {
        sent = { url: String(url), init }
        return json(okBody)
      })
      const out = await requestInterpretation({ report: 'bottleneck', completed: 12 })
      expect(sent.url).toBe(URL_AI)
      expect(sent.init.method).toBe('POST')
      expect(sent.init.headers).toEqual({ 'Content-Type': 'application/json' })
      expect(sent.init.credentials).toBeUndefined()
      expect(JSON.parse(sent.init.body)).toEqual({
        summary: { report: 'bottleneck', completed: 12 },
      })
      expect(out).toEqual({
        model: 'qwen3:4b',
        text: '병목 해석:\n문장',
        generatedAt: Date.parse('2026-11-21T13:00:00+09:00'),
        unverifiedNumbers: [],
      })
    })

    it('취소 신호(signal)를 넘긴다', async () => {
      vi.stubEnv('VITE_AI_URL', URL_AI)
      const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(json(okBody))
      const ctl = new AbortController()
      await requestInterpretation({ a: 1 }, { signal: ctl.signal })
      expect(spy.mock.calls[0][1].signal).toBe(ctl.signal)
    })

    it('서버가 오류로 답하면 그 상태·코드·메시지로 실패한다 (400 검증, 503 모델 실패)', async () => {
      vi.stubEnv('VITE_AI_URL', URL_AI)
      const spy = vi.spyOn(globalThis, 'fetch')
      spy.mockResolvedValueOnce(
        json(
          { status: 400, code: 'VALIDATION_ERROR', message: '알 수 없는 보고서 종류입니다.' },
          400,
        ),
      )
      await expect(requestInterpretation({ report: 'x' })).rejects.toMatchObject({
        status: 400,
        code: 'VALIDATION_ERROR',
        message: '알 수 없는 보고서 종류입니다.',
      })
      spy.mockResolvedValueOnce(
        json(
          { status: 503, code: 'AI_UNAVAILABLE', message: 'AI 해석 서버에 연결하지 못했습니다.' },
          503,
        ),
      )
      await expect(requestInterpretation({ a: 1 })).rejects.toMatchObject({
        status: 503,
        code: 'AI_UNAVAILABLE',
        message: 'AI 해석 서버에 연결하지 못했습니다.',
      })
    })

    it('JSON이 아닌 오류 응답도 상태로 알린다', async () => {
      vi.stubEnv('VITE_AI_URL', URL_AI)
      vi.spyOn(globalThis, 'fetch').mockResolvedValue(
        new Response('<html>oops</html>', { status: 502 }),
      )
      await expect(requestInterpretation({ a: 1 })).rejects.toMatchObject({
        status: 502,
        code: 'AI_UNAVAILABLE',
        message: expect.stringContaining('502'),
      })
    })

    it('서버가 꺼져 있으면(연결 실패) 켰는지 확인하라고 알린다', async () => {
      vi.stubEnv('VITE_AI_URL', URL_AI)
      vi.spyOn(globalThis, 'fetch').mockRejectedValue(new TypeError('Failed to fetch'))
      await expect(requestInterpretation({ a: 1 })).rejects.toMatchObject({
        status: 503,
        code: 'AI_UNAVAILABLE',
        message: expect.stringContaining('개발용 AI 연결 서버'),
      })
    })

    it('사용자가 취소하면 AbortError를 그대로 던진다 (오류 문구로 바꾸지 않는다)', async () => {
      vi.stubEnv('VITE_AI_URL', URL_AI)
      vi.spyOn(globalThis, 'fetch').mockRejectedValue(new DOMException('aborted', 'AbortError'))
      await expect(requestInterpretation({ a: 1 })).rejects.toMatchObject({ name: 'AbortError' })
    })

    it('빈 문장이면 실패한다', async () => {
      vi.stubEnv('VITE_AI_URL', URL_AI)
      vi.spyOn(globalThis, 'fetch').mockResolvedValue(json({ ...okBody, text: '   ' }))
      await expect(requestInterpretation({ a: 1 })).rejects.toMatchObject({
        code: 'AI_UNAVAILABLE',
        message: 'AI 해석이 비어 있습니다.',
      })
    })

    it('server 모드에서는 이 주소를 쓰지 않고 같은 출처의 실제 API를 부른다', async () => {
      vi.stubEnv('VITE_API_MODE', 'server')
      vi.stubEnv('VITE_AI_URL', URL_AI)
      document.cookie = 'XSRF-TOKEN=t1'
      const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(json(okBody))
      await requestInterpretation({ a: 1 })
      expect(String(spy.mock.calls[0][0])).toBe('/api/reports/interpretations')
    })

    it('배포 빌드(개발 서버가 아님)에서는 주소가 있어도 켜지지 않는다', async () => {
      vi.stubEnv('VITE_AI_URL', URL_AI)
      vi.stubEnv('DEV', false)
      const spy = vi.spyOn(globalThis, 'fetch')
      await expect(requestInterpretation({ a: 1 })).rejects.toMatchObject({
        code: 'AI_UNAVAILABLE',
      })
      expect(spy).not.toHaveBeenCalled()
    })

    it('주소가 비어 있거나 공백이면 기존처럼 꺼진 상태', async () => {
      vi.stubEnv('VITE_AI_URL', '   ')
      const spy = vi.spyOn(globalThis, 'fetch')
      await expect(requestInterpretation({ a: 1 })).rejects.toMatchObject({
        code: 'AI_UNAVAILABLE',
      })
      expect(spy).not.toHaveBeenCalled()
    })
  })
})
