import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { checkNewUser, createUser, fetchUsers, resetFakeUsers, setUserActive } from '../users'

async function rejects(p) {
  try {
    await p
  } catch (e) {
    return e
  }
  throw new Error('실패해야 하는데 성공함')
}

describe('사용자 (fake 모드)', () => {
  beforeEach(() => {
    vi.unstubAllEnvs()
    resetFakeUsers()
  })

  it('목록은 사번 오름차순, total', async () => {
    const r = await fetchUsers()
    expect(r.total).toBe(3)
    expect(r.items.map((u) => u.employeeNo)).toEqual(['20261101', '20261102', '20261103'])
  })

  it('발급 → 목록에 보임, 같은 사번 두 번은 409', async () => {
    const u = await createUser({ employeeNo: '12345678', name: '홍길동', password: 'user1234' })
    expect(u).toMatchObject({ employeeNo: '12345678', active: true, lastLoginAt: null })
    expect((await fetchUsers()).total).toBe(4)
    const e = await rejects(
      createUser({ employeeNo: '12345678', name: '또', password: 'user1234' }),
    )
    expect(e).toMatchObject({ status: 409, code: 'USER_ALREADY_EXISTS' })
  })

  it('잘못된 값은 400, 필드마다 이유', async () => {
    const e = await rejects(createUser({ employeeNo: '123', name: '', password: 'abcdefg' }))
    expect(e).toMatchObject({ status: 400 })
    expect(e.errors.map((x) => x.field)).toEqual(['employee_no', 'name', 'password'])
  })

  it('중지·다시 사용', async () => {
    expect((await setUserActive('20261101', false)).active).toBe(false)
    expect((await setUserActive('20261101', false)).active).toBe(false) // 두 번 해도 같음
    expect((await setUserActive('20261101', true)).active).toBe(true)
    expect(await rejects(setUserActive('99999999', false))).toMatchObject({ status: 404 })
  })

  it('checkNewUser: 비밀번호 72바이트 초과', () => {
    const long = 'a1' + '가'.repeat(30) // 2 + 90 바이트
    expect(checkNewUser({ employeeNo: '12345678', name: 'a', password: long })[0].field).toBe(
      'password',
    )
  })
})

describe('사용자 (server 모드)', () => {
  let calls
  beforeEach(() => {
    vi.stubEnv('VITE_API_MODE', 'server')
    document.cookie = 'XSRF-TOKEN=tok'
    calls = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url, init) => {
        calls.push({ url, init })
        if (init.method === 'GET')
          return Response.json({
            items: [
              {
                employee_no: '00012345',
                name: '김영',
                active: false,
                created_at: '2026-11-15T15:30:00+09:00',
                last_login_at: null,
              },
            ],
            total: 21,
          })
        const b = JSON.parse(init.body)
        return Response.json({
          employee_no: url.split('/').pop() === 'users' ? b.employee_no : url.split('/').pop(),
          name: 'x',
          role: 'OPERATOR',
          active: b.active ?? true,
        })
      }),
    )
  })
  afterEach(() => {
    vi.unstubAllGlobals()
    vi.unstubAllEnvs()
    document.cookie = 'XSRF-TOKEN=; expires=Thu, 01 Jan 1970 00:00:00 GMT'
  })

  it('목록: page·size 쿼리, 사번 앞자리 0 보존', async () => {
    const r = await fetchUsers({ page: 1, size: 20 })
    expect(calls[0].url).toBe('/api/users?page=1&size=20')
    expect(r.total).toBe(21)
    expect(r.items[0]).toMatchObject({ employeeNo: '00012345', active: false, lastLoginAt: null })
  })

  it('발급은 snake_case 본문, 중지는 PATCH {active}', async () => {
    await createUser({ employeeNo: '12345678', name: ' 홍길동 ', password: 'user1234' })
    expect(JSON.parse(calls[0].init.body)).toEqual({
      employee_no: '12345678',
      name: '홍길동',
      password: 'user1234',
    })
    const u = await setUserActive('00012345', false)
    expect(calls[1].url).toBe('/api/users/00012345')
    expect(JSON.parse(calls[1].init.body)).toEqual({ active: false })
    expect(u.employeeNo).toBe('00012345')
  })
})
