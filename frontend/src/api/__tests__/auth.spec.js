import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { login, logout, me } from '../auth'
import { resetHttpState } from '../http'

describe('auth (fake 모드)', () => {
  beforeEach(async () => {
    vi.stubEnv('VITE_API_MODE', 'fake')
    await logout()
  })
  afterEach(() => vi.unstubAllEnvs())

  it('8자리 숫자 사번이면 OPERATOR로 들어간다', async () => {
    const u = await login('20261116', 'pass1234')
    expect(u).toMatchObject({ employeeNo: '20261116', role: 'OPERATOR' })
    expect(u.name).toContain('1116')
    expect(await me()).toEqual(u)
  })

  it("비밀번호 'admin'이면 ADMIN", async () => {
    expect((await login('00000001', 'admin')).role).toBe('ADMIN')
  })

  it('같은 사번으로 두 번 로그인해도 같은 결과', async () => {
    const a = await login('00000002', 'x1')
    const b = await login('00000002', 'x1')
    expect(b).toEqual(a)
  })

  it('사번 형식이 틀리면 400 VALIDATION_ERROR', async () => {
    await expect(login('1234', 'x')).rejects.toMatchObject({
      status: 400,
      code: 'VALIDATION_ERROR',
    })
    await expect(login('abcdefgh', 'x')).rejects.toMatchObject({ status: 400 })
    await expect(login('', 'x')).rejects.toMatchObject({ status: 400 })
    await expect(login('123456789', 'x')).rejects.toMatchObject({ status: 400 })
  })

  it('비밀번호가 비면 401 INVALID_CREDENTIALS', async () => {
    await expect(login('12345678', '')).rejects.toMatchObject({
      status: 401,
      code: 'INVALID_CREDENTIALS',
    })
  })

  it('로그아웃하면 me()는 null', async () => {
    await login('12345678', 'a1')
    await logout()
    expect(await me()).toBeNull()
  })
})

describe('auth (server 모드)', () => {
  beforeEach(() => {
    vi.stubEnv('VITE_API_MODE', 'server')
    resetHttpState()
  })
  afterEach(() => {
    vi.unstubAllEnvs()
    vi.restoreAllMocks()
  })

  const json = (status, body) => ({
    status,
    ok: status < 300,
    headers: new Headers({ 'content-type': 'application/json' }),
    text: async () => JSON.stringify(body),
  })

  it('CSRF를 받고 snake_case로 로그인, 응답은 camelCase로', async () => {
    const f = vi
      .fn()
      .mockResolvedValueOnce(json(200, { header_name: 'X-XSRF-TOKEN', token: 't1' }))
      .mockResolvedValueOnce(json(200, { employee_no: '00000001', name: '관리자', role: 'ADMIN' }))
    globalThis.fetch = f
    const u = await login('00000001', 'admin1234')
    expect(u).toEqual({ employeeNo: '00000001', name: '관리자', role: 'ADMIN' })
    expect(f.mock.calls[0][0]).toBe('/api/auth/csrf')
    expect(JSON.parse(f.mock.calls[1][1].body)).toEqual({
      employee_no: '00000001',
      password: 'admin1234',
    })
  })

  it('me()는 401이면 null', async () => {
    globalThis.fetch = vi
      .fn()
      .mockResolvedValue(
        json(401, { status: 401, code: 'UNAUTHENTICATED', message: '', errors: [] }),
      )
    expect(await me()).toBeNull()
  })

  it('로그인 실패는 서버 오류 코드 그대로', async () => {
    globalThis.fetch = vi
      .fn()
      .mockResolvedValueOnce(json(200, { token: 't1' }))
      .mockResolvedValueOnce(
        json(409, {
          status: 409,
          code: 'ADMIN_ALREADY_LOGGED_IN',
          message: '이미 다른 브라우저에서 로그인 중입니다.',
          errors: [],
        }),
      )
    await expect(login('00000001', 'x')).rejects.toMatchObject({
      status: 409,
      code: 'ADMIN_ALREADY_LOGGED_IN',
    })
  })
})
