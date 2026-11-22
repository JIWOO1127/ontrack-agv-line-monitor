import { describe, it, expect, vi, beforeEach } from 'vitest'
import { createMemoryHistory } from 'vue-router'
import { createPinia, setActivePinia } from 'pinia'
import { createAppRouter } from '../index'
import { safeRedirect } from '../redirect'
import { useSessionStore } from '@/stores/session'
import * as auth from '@/api/auth'

// 관제·계획 화면 본체(3D 등)는 이 테스트와 상관없으므로 빈 컴포넌트로 바꾼다
vi.mock('@/views/ControlView.vue', () => ({ default: { template: '<div>control</div>' } }))
vi.mock('@/views/PlansView.vue', () => ({ default: { template: '<div>plans</div>' } }))
vi.mock('@/views/HistoryView.vue', () => ({ default: { template: '<div>history</div>' } }))
vi.mock('@/views/AdminView.vue', () => ({ default: { template: '<div>admin</div>' } }))

describe('라우터 가드', () => {
  beforeEach(async () => {
    setActivePinia(createPinia())
    await auth.logout()
  })

  const make = () => createAppRouter(createMemoryHistory())

  it('로그인 안 했으면 /login 으로, 가려던 곳은 redirect 로 남긴다', async () => {
    const r = make()
    await r.push('/plans')
    expect(r.currentRoute.value.name).toBe('login')
    expect(r.currentRoute.value.query.redirect).toBe('/plans')
  })

  it('/ 로 가다 막히면 redirect 없이 /login', async () => {
    const r = make()
    await r.push('/')
    expect(r.currentRoute.value.fullPath).toBe('/login')
  })

  it('로그인했으면 관제·투입 계획을 볼 수 있고 제목이 바뀐다', async () => {
    await useSessionStore().login('20261116', 'pw1')
    const r = make()
    await r.push('/')
    expect(r.currentRoute.value.name).toBe('control')
    await r.push('/plans')
    expect(r.currentRoute.value.name).toBe('plans')
    expect(document.title).toBe('투입 계획 · OnTrack')
    await r.push('/history?tab=vehicles')
    expect(r.currentRoute.value.name).toBe('history')
    expect(document.title).toBe('이력 · OnTrack')
  })

  it('여유시간 분석(/margins)은 로그인한 사람이 볼 수 있고 제목이 바뀐다 (T3-107)', async () => {
    const r = make()
    await r.push('/margins')
    expect(r.currentRoute.value.name).toBe('login')
    await useSessionStore().login('20261116', 'pw1')
    await r.push('/margins')
    expect(r.currentRoute.value.name).toBe('margins')
    expect(document.title).toBe('여유시간 분석 · OnTrack')
  })

  it('로그인한 사람이 /login 에 오면 redirect(앱 안 경로만)로 보낸다', async () => {
    await useSessionStore().login('20261116', 'pw1')
    const r = make()
    await r.push('/login?redirect=/plans')
    expect(r.currentRoute.value.name).toBe('plans')
    await r.push('/login?redirect=//evil.example')
    expect(r.currentRoute.value.name).toBe('control')
  })

  it('관리(/admin)는 ADMIN만, 관제 요원은 관제로', async () => {
    await useSessionStore().login('20261116', 'pw1')
    const r = make()
    await r.push('/admin')
    expect(r.currentRoute.value.name).toBe('control')
    await useSessionStore().login('00000001', 'admin')
    await r.push('/admin')
    expect(r.currentRoute.value.name).toBe('admin')
    expect(document.title).toBe('관리 · OnTrack')
  })

  it('없는 주소는 관제로', async () => {
    await useSessionStore().login('20261116', 'pw1')
    const r = make()
    await r.push('/없는/주소')
    expect(r.currentRoute.value.name).toBe('control')
  })

  it('safeRedirect: 앱 안 경로만', () => {
    expect(safeRedirect('/plans')).toBe('/plans')
    expect(safeRedirect(['/plans'])).toBe('/plans')
    expect(safeRedirect('https://x.example')).toBe('/')
    expect(safeRedirect('//x.example')).toBe('/')
    expect(safeRedirect('/login')).toBe('/')
    expect(safeRedirect(undefined)).toBe('/')
  })
})
