import { describe, it, expect, vi, beforeEach } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { ACTIONS, roleCan, useSessionStore } from '../session'
import * as auth from '@/api/auth'

describe('권한 can(action) — 화면 설계서 §8', () => {
  it('OPERATOR: 확인·재배정·계획 업로드만', () => {
    expect(ACTIONS.filter((a) => roleCan('OPERATOR', a))).toEqual(['ack', 'reassign', 'planUpload'])
  })
  it('ADMIN: 전부', () => {
    for (const a of ACTIONS) expect(roleCan('ADMIN', a)).toBe(true)
  })
  it('로그인 안 함·모르는 역할·모르는 동작은 거부', () => {
    expect(roleCan(null, 'ack')).toBe(false)
    expect(roleCan('VIEWER', 'ack')).toBe(false)
    expect(roleCan('ADMIN', '없는동작')).toBe(false)
  })
})

describe('useSessionStore', () => {
  beforeEach(async () => {
    setActivePinia(createPinia())
    vi.unstubAllEnvs()
    vi.restoreAllMocks()
    await auth.logout()
  })

  it('처음에는 로그인 안 됨, can은 모두 false', () => {
    const s = useSessionStore()
    expect(s.user).toBeNull()
    expect(s.isAdmin).toBe(false)
    expect(s.can('ack')).toBe(false)
  })

  it('OPERATOR로 로그인하면 확인은 되고 관리는 안 된다', async () => {
    const s = useSessionStore()
    await s.login('20261116', 'pw1')
    expect(s.role).toBe('OPERATOR')
    expect(s.can('ack')).toBe(true)
    expect(s.can('planUpload')).toBe(true)
    expect(s.can('admin')).toBe(false)
    expect(s.can('inject')).toBe(false)
  })

  it('ADMIN으로 로그인하면 isAdmin, 로그아웃하면 비워진다', async () => {
    const s = useSessionStore()
    await s.login('00000001', 'admin')
    expect(s.isAdmin).toBe(true)
    expect(s.can('auditLog')).toBe(true)
    await s.logout()
    expect(s.user).toBeNull()
    expect(s.can('ack')).toBe(false)
  })

  it('loadMe는 한 번만 부르고(동시에 두 번 불러도) 결과를 기억한다', async () => {
    const spy = vi
      .spyOn(auth, 'me')
      .mockResolvedValue({ employeeNo: '12345678', name: 'A', role: 'OPERATOR' })
    const s = useSessionStore()
    await Promise.all([s.loadMe(), s.loadMe()])
    await s.loadMe()
    expect(spy).toHaveBeenCalledTimes(1)
    expect(s.user.employeeNo).toBe('12345678')
    await s.loadMe({ force: true })
    expect(spy).toHaveBeenCalledTimes(2)
  })

  it('me()가 실패해도 로그인 안 됨으로 둔다', async () => {
    vi.spyOn(auth, 'me').mockRejectedValue(new Error('network'))
    const s = useSessionStore()
    expect(await s.loadMe()).toBeNull()
    expect(s.loaded).toBe(true)
  })

  it('401을 받으면 사용자 정보를 비운다', async () => {
    const s = useSessionStore()
    await s.login('20261116', 'pw1')
    s.handleUnauthorized()
    expect(s.user).toBeNull()
  })

  it('서버 로그아웃이 실패해도 화면 쪽 사용자 정보는 비운다', async () => {
    const s = useSessionStore()
    await s.login('20261116', 'pw1')
    vi.spyOn(auth, 'logout').mockRejectedValue(new Error('x'))
    await expect(s.logout()).rejects.toThrow('x')
    expect(s.user).toBeNull()
  })
})
