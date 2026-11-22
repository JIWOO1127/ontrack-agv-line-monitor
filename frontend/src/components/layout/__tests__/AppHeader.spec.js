import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createMemoryHistory } from 'vue-router'
import { createPinia, setActivePinia } from 'pinia'
import AppHeader from '../AppHeader.vue'
import { createAppRouter } from '@/router'
import { useSessionStore } from '@/stores/session'
import { usePlantStore } from '@/stores/plant'
import * as auth from '@/api/auth'

vi.mock('@/views/ControlView.vue', () => ({ default: { template: '<div>control</div>' } }))
vi.mock('@/views/PlansView.vue', () => ({ default: { template: '<div>plans</div>' } }))
vi.mock('@/views/AdminView.vue', () => ({ default: { template: '<div>admin</div>' } }))
vi.mock('@/views/HistoryView.vue', () => ({ default: { template: '<div>history</div>' } }))

async function setup(path = '/') {
  const pinia = createPinia()
  setActivePinia(pinia)
  await auth.logout()
  await useSessionStore().login('20261116', 'pw1')
  const router = createAppRouter(createMemoryHistory())
  await router.push(path)
  const wrapper = mount(AppHeader, { global: { plugins: [pinia, router] } })
  return { wrapper, router }
}

describe('AppHeader', () => {
  beforeEach(() => vi.restoreAllMocks())

  it('로고·메뉴·가짜 데이터 표시·사용자 이름과 역할', async () => {
    const { wrapper } = await setup()
    const text = wrapper.text()
    expect(text).toContain('OnTrack')
    expect(text).toContain('관제')
    expect(text).toContain('투입 계획')
    expect(wrapper.find('[data-test="nav-history"]').attributes('href')).toBe('/history')
    expect(text).toContain('가짜 데이터')
    expect(text).toContain('관제 요원 1116')
  })

  it('메뉴: 여유시간 분석은 이력과 보고서 사이 (T3-107)', async () => {
    const { wrapper } = await setup()
    const tabs = wrapper.findAll('nav a').map((a) => a.attributes('href'))
    expect(tabs.slice(tabs.indexOf('/history'), tabs.indexOf('/report') + 1)).toEqual([
      '/history',
      '/margins',
      '/report',
    ])
    expect(wrapper.get('[data-test="nav-margins"]').text()).toBe('여유시간 분석')
  })

  it('가짜 데이터 메뉴: 시작 시각을 고르면 저장하고 새로 고친다 (T3-67)', async () => {
    sessionStorage.clear()
    const reload = vi.fn()
    vi.stubGlobal('location', { ...window.location, reload })
    const { wrapper } = await setup()
    expect(wrapper.find('[data-test="fake-menu"]').exists()).toBe(false)
    await wrapper.get('[data-test="fake-badge"]').trigger('click')
    const items = wrapper.findAll('[data-test="fake-menu"] [role="menuitemradio"]')
    expect(items.map((b) => b.text())).toEqual([
      '5분 전부터 (기본)',
      '1시간 전부터',
      '2시간 전부터',
      '오늘 근무 시작부터',
    ])
    expect(items[0].attributes('aria-checked')).toBe('true')
    // 지금 것을 다시 고르면 아무것도 안 함
    await wrapper.get('[data-test="fake-start-5m"]').trigger('click')
    expect(reload).not.toHaveBeenCalled()
    await wrapper.get('[data-test="fake-badge"]').trigger('click')
    await wrapper.get('[data-test="fake-start-2h"]').trigger('click')
    expect(sessionStorage.getItem('ontrack.fake.start')).toBe('2h')
    expect(reload).toHaveBeenCalledTimes(1)
    vi.unstubAllGlobals()
    sessionStorage.clear()
  })

  it('관리 메뉴는 ADMIN만 보인다', async () => {
    const { wrapper } = await setup()
    expect(wrapper.find('[data-test="nav-admin"]').exists()).toBe(false)
    await useSessionStore().login('00000001', 'admin')
    await flushPromises()
    expect(wrapper.find('[data-test="nav-admin"]').text()).toBe('관리')
  })

  it('관제 언어를 선택하면 메뉴가 번역되고 선택을 저장한다', async () => {
    const setItem = vi.fn()
    vi.stubGlobal('localStorage', { setItem })
    const { wrapper } = await setup()
    expect(wrapper.get('[data-test="control-settings"]').text()).toContain('설정')
    const locale = wrapper.get('[data-test="control-language"]')
    expect(locale.findAll('option').map((item) => item.element.value)).toEqual([
      'ko',
      'en',
      'ja',
      'zh-CN',
      'vi',
    ])
    try {
      await locale.setValue('en')
      expect(wrapper.get('[data-test="nav-history"]').text()).toBe('History')
      expect(setItem).toHaveBeenCalledWith('ontrack.control.language', 'en')
    } finally {
      await locale.setValue('ko')
      wrapper.unmount()
      vi.unstubAllGlobals()
    }
  })

  it('공장 이름·역할 배지·시각(HH:MM:SS)', async () => {
    const { wrapper } = await setup()
    expect(wrapper.get('[data-test="site"]').text()).toContain('PV5')
    expect(wrapper.get('.user .role').text()).toBe(useSessionStore().role)
    expect(wrapper.get('[data-test="clock"]').text()).toMatch(/^\d{2}:\d{2}:\d{2}$/)
  })

  it('연결이 열리면 AGV·설비 수신 상태를 따로, 닫히면 연결 상태 하나', async () => {
    const { wrapper } = await setup()
    const plant = usePlantStore()
    plant.realtimeStatus = 'fake'
    await flushPromises()
    expect(wrapper.find('[data-test="conn"]').exists()).toBe(false)
    expect(wrapper.get('[data-test="feed-agv"]').text()).toContain('AGV')
    expect(wrapper.get('[data-test="feed-eq"]').text()).toContain('설비')
    plant.realtimeStatus = 'closed'
    await flushPromises()
    expect(wrapper.find('[data-test="conn"]').classes()).toContain('is-critical')
  })

  it('라인 상태는 관제 화면에서 실시간 값이 들어올 때만', async () => {
    const { wrapper, router } = await setup('/')
    const plant = usePlantStore()
    plant.zones = {
      M1: { zoneId: 'M1', state: 'STOP' },
      BF: { zoneId: 'BF', state: 'RUN', bufferUsed: 2, bufferCapacity: 2 },
    }
    plant.realtimeStatus = 'closed'
    await flushPromises()
    expect(wrapper.find('[data-test="line"]').exists()).toBe(false)
    plant.realtimeStatus = 'open'
    await flushPromises()
    const line = wrapper.get('[data-test="line"]')
    expect(line.text()).toContain('정지')
    expect(line.text()).toContain('2/2')
    expect(line.classes()).toContain('is-warning')
    expect(wrapper.get('[data-test="uph"]').text()).toMatch(/0\s*UPH/)
    await router.push('/plans')
    await flushPromises()
    expect(wrapper.find('[data-test="line"]').exists()).toBe(false)
  })

  it('기준정보 버전 배지는 ADMIN일 때만, 실제 버전 목록의 최신 값으로', async () => {
    const { wrapper } = await setup()
    expect(wrapper.find('[data-test="master-version"]').exists()).toBe(false)
    await useSessionStore().login('00000001', 'admin')
    // 버전 목록은 비동기로 받는다
    await vi.waitFor(() => expect(wrapper.find('[data-test="master-version"]').exists()).toBe(true))
    const badge = wrapper.get('[data-test="master-version"]')
    expect(badge.text()).toMatch(/기준정보\s*v\d+/)
    expect(badge.attributes('href')).toBe('/admin')
  })

  it('이력 탭에 미확인 경보 수를 보인다 (확인했거나 없으면 숨김)', async () => {
    const { wrapper } = await setup()
    const plant = usePlantStore()
    expect(wrapper.find('[data-test="nav-history-unack"]').exists()).toBe(false)
    plant.alerts = {
      a1: { id: 'a1', state: 'OPEN', severity: 'CRITICAL' },
      a2: { id: 'a2', state: 'OPEN', severity: 'WARNING' },
      a3: { id: 'a3', state: 'ACKED', ackedBy: '00000001', ackedAt: 1 },
      a4: { id: 'a4', state: 'CLEARED' },
    }
    await flushPromises()
    // a4는 해제됐지만 확인 기록이 없어도 openAlerts에서 빠진다
    expect(wrapper.get('[data-test="nav-history-unack"]').text()).toBe('2')
    plant.alerts = { a3: plant.alerts.a3 }
    await flushPromises()
    expect(wrapper.find('[data-test="nav-history-unack"]').exists()).toBe(false)
  })

  it('바디번호 검색: 찾으면 관제 화면에서 그 차량 선택, 여러 대·없음은 안내', async () => {
    const { wrapper, router } = await setup('/plans')
    const plant = usePlantStore()
    plant.vehicles = {
      'PV5-261116-0003': { bodyNo: 'PV5-261116-0003' },
      'PV5-261116-0013': { bodyNo: 'PV5-261116-0013' },
    }
    const input = wrapper.get('[data-test="search"]')
    await input.setValue('3')
    await wrapper.get('form.search').trigger('submit')
    expect(wrapper.get('[data-test="search-msg"]').text()).toContain('2대')
    await input.setValue('9999')
    await wrapper.get('form.search').trigger('submit')
    expect(wrapper.get('[data-test="search-msg"]').text()).toContain('찾을 수 없습니다')
    await input.setValue('0013')
    await wrapper.get('form.search').trigger('submit')
    await flushPromises()
    expect(router.currentRoute.value.name).toBe('control')
    expect(plant.selected).toEqual({ kind: 'vehicle', id: 'PV5-261116-0013' })
    expect(wrapper.find('[data-test="search-msg"]').exists()).toBe(false)
  })

  it('바코드 스캔(번호 전체 + Enter): 이력 화면 ?body= 로 바로 이동 (T3-102)', async () => {
    const { wrapper, router } = await setup('/plans')
    const plant = usePlantStore()
    plant.vehicles = { 'PV5-261116-0003': { bodyNo: 'PV5-261116-0003' } }
    const input = wrapper.get('[data-test="search"]')
    await input.setValue('PV5-261116-0003')
    await wrapper.get('form.search').trigger('submit')
    await flushPromises()
    expect(router.currentRoute.value.name).toBe('history')
    expect(router.currentRoute.value.query).toEqual({ tab: 'vehicles', body: 'PV5-261116-0003' })
    expect(plant.selected).toBeNull() // 관제 카드는 열지 않는다
    expect(input.element.value).toBe('') // 다음 스캔을 위해 비운다
  })

  it('바코드 스캔: 관제 목록에 없는 번호도 이력으로 보낸다(이력 화면이 없음을 안내), 대소문자는 맞춘다', async () => {
    const { wrapper, router } = await setup('/plans')
    const plant = usePlantStore()
    expect(Object.keys(plant.vehicles || {})).toHaveLength(0)
    await wrapper.get('[data-test="search"]').setValue('pv5-261001-0999')
    await wrapper.get('form.search').trigger('submit')
    await flushPromises()
    expect(router.currentRoute.value.name).toBe('history')
    expect(router.currentRoute.value.query.body).toBe('PV5-261001-0999')
  })

  it('뒷자리만 넣은 검색은 그대로 관제 카드 (스캔과 구분)', async () => {
    const { wrapper, router } = await setup('/plans')
    const plant = usePlantStore()
    plant.vehicles = { 'PV5-261116-0003': { bodyNo: 'PV5-261116-0003' } }
    await wrapper.get('[data-test="search"]').setValue('0003')
    await wrapper.get('form.search').trigger('submit')
    await flushPromises()
    expect(router.currentRoute.value.name).toBe('control')
  })

  it('차량 목록이 비었으면 관제 화면이 목록을 받은 뒤 찾는다', async () => {
    const { wrapper, router } = await setup('/plans')
    const plant = usePlantStore()
    await wrapper.get('[data-test="search"]').setValue('0003')
    await wrapper.get('form.search').trigger('submit')
    await flushPromises()
    expect(router.currentRoute.value.name).toBe('control')
    expect(plant.selected).toBeNull()
    plant.vehicles = { 'PV5-261116-0003': { bodyNo: 'PV5-261116-0003' } }
    await flushPromises()
    expect(plant.selected).toEqual({ kind: 'vehicle', id: 'PV5-261116-0003' })
  })

  it('로그아웃하면 사용자 정보를 비우고 로그인 화면으로', async () => {
    const { wrapper, router } = await setup('/plans')
    await wrapper.find('button.logout').trigger('click')
    await flushPromises()
    expect(useSessionStore().user).toBeNull()
    expect(router.currentRoute.value.name).toBe('login')
  })
})
