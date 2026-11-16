import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import {
  ApiError,
  itemsOf,
  request,
  resetHttpState,
  setUnauthorizedHandler,
  toApiError,
} from '../http'

// fetch 흉내: 부른 순서대로 응답을 돌려준다
function res(status, body, headers = { 'content-type': 'application/json' }) {
  const text = body === undefined ? '' : typeof body === 'string' ? body : JSON.stringify(body)
  return {
    status,
    ok: status >= 200 && status < 300,
    headers: new Headers(headers),
    text: async () => text,
  }
}
function mockFetch(...responses) {
  const fn = vi.fn()
  for (const r of responses) fn.mockResolvedValueOnce(r)
  globalThis.fetch = fn
  return fn
}
function clearCookies() {
  for (const c of document.cookie.split(';')) {
    const name = c.split('=')[0].trim()
    if (name) document.cookie = `${name}=; expires=Thu, 01 Jan 1970 00:00:00 GMT; path=/`
  }
}

describe('http request', () => {
  beforeEach(() => {
    resetHttpState()
    clearCookies()
  })
  afterEach(() => vi.restoreAllMocks())

  it('GET은 JSON 본문을 돌려주고 쿼리를 붙인다(빈 값은 뺀다)', async () => {
    const f = mockFetch(res(200, { items: [{ a: 1 }], total: 1 }))
    const body = await request('GET', '/api/tasks', {
      query: { status: 'ASSIGNED', agv_id: undefined, x: '' },
    })
    expect(body.total).toBe(1)
    expect(f.mock.calls[0][0]).toBe('/api/tasks?status=ASSIGNED')
    expect(f.mock.calls[0][1].method).toBe('GET')
    expect(f.mock.calls[0][1].headers['X-XSRF-TOKEN']).toBeUndefined()
  })

  it('204는 null', async () => {
    mockFetch(res(204, undefined, {}))
    document.cookie = 'XSRF-TOKEN=tok1; path=/'
    expect(await request('POST', '/api/auth/logout')).toBeNull()
  })

  it('변경 요청은 CSRF 토큰을 먼저 받아 X-XSRF-TOKEN 헤더로 보낸다', async () => {
    const f = mockFetch(
      res(200, { header_name: 'X-XSRF-TOKEN', parameter_name: '_csrf', token: 'abc' }),
      res(200, { ok: true }),
    )
    await request('POST', '/api/plans/P1/releases', { json: { a: 1 } })
    expect(f.mock.calls[0][0]).toBe('/api/auth/csrf')
    const [url, init] = f.mock.calls[1]
    expect(url).toBe('/api/plans/P1/releases')
    expect(init.headers['X-XSRF-TOKEN']).toBe('abc')
    expect(init.headers['Content-Type']).toBe('application/json')
    expect(init.body).toBe('{"a":1}')
    expect(init.credentials).toBe('same-origin')
  })

  it('XSRF-TOKEN 쿠키가 있으면 그 값을 쓴다(로그인 뒤 새 토큰)', async () => {
    document.cookie = 'XSRF-TOKEN=from-cookie; path=/'
    const f = mockFetch(res(200, {}))
    await request('PATCH', '/api/users/12345678', { json: { active: false } })
    expect(f).toHaveBeenCalledTimes(1)
    expect(f.mock.calls[0][1].headers['X-XSRF-TOKEN']).toBe('from-cookie')
  })

  it('FormData는 Content-Type을 붙이지 않는다(경계값은 브라우저가)', async () => {
    document.cookie = 'XSRF-TOKEN=t; path=/'
    const f = mockFetch(res(200, {}))
    const form = new FormData()
    form.append('file', new Blob(['a']), 'a.csv')
    await request('POST', '/api/plans', { form })
    expect(f.mock.calls[0][1].body).toBe(form)
    expect(f.mock.calls[0][1].headers['Content-Type']).toBeUndefined()
  })

  it('공통 오류 형식을 ApiError로 바꾼다 (errors 포함)', async () => {
    document.cookie = 'XSRF-TOKEN=t; path=/'
    const body = {
      status: 400,
      code: 'PLAN_INVALID',
      message: '틀린 행이 있습니다',
      errors: [{ row: 3, field: 'spec', reason: '없는 사양 S9' }],
      ts: '2026-11-16T10:15:30+09:00',
    }
    mockFetch(res(400, body))
    const err = await request('POST', '/api/plans', { json: {} }).catch((e) => e)
    expect(err).toBeInstanceOf(ApiError)
    expect(err).toMatchObject({ status: 400, code: 'PLAN_INVALID', message: '틀린 행이 있습니다' })
    expect(err.errors).toEqual([{ row: 3, field: 'spec', reason: '없는 사양 S9' }])
  })

  it('공통 형식이 아닌 오류(프록시 502 등)도 ApiError', () => {
    expect(toApiError(502, '<html>Bad Gateway</html>')).toMatchObject({
      status: 502,
      code: 'INTERNAL_ERROR',
      errors: [],
    })
    expect(toApiError(404, null)).toMatchObject({ code: 'NOT_FOUND' })
    expect(toApiError(418, null).code).toBe('HTTP_418')
  })

  it('서버에 닿지 못하면 NETWORK_ERROR', async () => {
    globalThis.fetch = vi.fn().mockRejectedValue(new TypeError('Failed to fetch'))
    await expect(request('GET', '/api/agvs')).rejects.toMatchObject({
      status: 0,
      code: 'NETWORK_ERROR',
    })
  })

  it('401이면 등록한 함수를 부른다. skipAuthRedirect면 부르지 않는다', async () => {
    const onUnauth = vi.fn()
    setUnauthorizedHandler(onUnauth)
    const body = {
      status: 401,
      code: 'UNAUTHENTICATED',
      message: '로그인이 필요합니다.',
      errors: [],
    }
    mockFetch(res(401, body), res(401, body))
    await expect(request('GET', '/api/agvs')).rejects.toMatchObject({ code: 'UNAUTHENTICATED' })
    expect(onUnauth).toHaveBeenCalledTimes(1)
    await expect(request('GET', '/api/auth/me', { skipAuthRedirect: true })).rejects.toMatchObject({
      status: 401,
    })
    expect(onUnauth).toHaveBeenCalledTimes(1)
  })

  it('CSRF 403이면 토큰을 새로 받아 한 번만 다시 보낸다', async () => {
    document.cookie = 'XSRF-TOKEN=old; path=/'
    const forbidden = { status: 403, code: 'FORBIDDEN', message: '권한이 없습니다.', errors: [] }
    const f = mockFetch(res(403, forbidden), res(200, { token: 'new' }), res(403, forbidden))
    await expect(request('POST', '/api/recommendations/1/acknowledgements')).rejects.toMatchObject({
      status: 403,
    })
    expect(f).toHaveBeenCalledTimes(3) // 원래 요청 → csrf → 다시 한 번 (더 반복하지 않음)
    expect(f.mock.calls[1][0]).toBe('/api/auth/csrf')
  })

  it('itemsOf: {items,total}·배열·그 밖', () => {
    expect(itemsOf({ items: [1, 2], total: 2 })).toEqual([1, 2])
    expect(itemsOf([3])).toEqual([3])
    expect(itemsOf(null)).toEqual([])
    expect(itemsOf({})).toEqual([])
  })
})
