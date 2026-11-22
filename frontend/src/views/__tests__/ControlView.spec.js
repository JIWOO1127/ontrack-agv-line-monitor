import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { setActivePinia, createPinia } from 'pinia'
import ControlView from '../ControlView.vue'
import { usePlantStore } from '@/stores/plant'
import { useSessionStore } from '@/stores/session'

// 3D(WebGL)·서랍 층은 여기서 보지 않는다
const stubs = {
  FactoryScene: { template: '<div class="stub-scene" />' },
  ControlOverlay: { template: '<div class="stub-overlay" />' },
}

let pinia
beforeEach(() => {
  pinia = createPinia()
  setActivePinia(pinia)
})
afterEach(() => {
  vi.unstubAllEnvs()
})

function setup({ role = 'OPERATOR', masterError = null, masterEmpty = false } = {}) {
  const plant = usePlantStore()
  plant.start = vi.fn(async () => {
    plant.masterError = masterError
    plant.masterEmpty = masterEmpty
  })
  plant.stop = vi.fn()
  const session = useSessionStore()
  session.user = { employeeNo: '20261116', name: '관제', role }
  const w = mount(ControlView, { global: { plugins: [pinia], stubs } })
  return { w, plant }
}

const ERR = {
  message: '기준정보에 틀린 곳이 2개 있습니다',
  errors: [
    { sheet: 'edges', row: 2, field: 'to_node', message: '없는 노드: N_NOPE' },
    { sheet: 'zones', row: null, field: null, message: '셀 구역이 없습니다' },
  ],
}

describe('ControlView', () => {
  it('들어오면 start, 나가면 stop', async () => {
    const { w, plant } = setup()
    await flushPromises()
    expect(plant.start).toHaveBeenCalledTimes(1)
    expect(w.find('.stub-scene').exists()).toBe(true)
    expect(w.find('.stub-overlay').exists()).toBe(true)
    w.unmount()
    expect(plant.stop).toHaveBeenCalledTimes(1)
  })

  it('기준정보가 맞으면 안내 없음', async () => {
    const { w } = setup()
    await flushPromises()
    expect(w.find('[role="alert"]').exists()).toBe(false)
  })

  it('기준정보가 틀리면 관제 요원에게는 짧은 안내', async () => {
    const { w } = setup({ masterError: ERR })
    await flushPromises()
    const t = w.find('[role="alert"]').text()
    expect(t).toContain('기준정보를 확인해 주세요')
    expect(t).toContain('관리자에게 알려 주세요')
    expect(t).not.toContain('N_NOPE')
  })

  it('관리자에게는 틀린 곳 목록', async () => {
    const { w } = setup({ role: 'ADMIN', masterError: ERR })
    await flushPromises()
    const t = w.find('[role="alert"]').text()
    expect(t).toContain('틀린 곳이 2개')
    expect(t).toContain('간선 · 2행 · to_node')
    expect(t).toContain('없는 노드: N_NOPE')
  })

  it('기준정보가 비었으면 관리자에게 올리라는 안내, 오류 아님', async () => {
    const { w } = setup({ role: 'ADMIN', masterEmpty: true })
    await flushPromises()
    expect(w.find('[role="alert"]').exists()).toBe(false)
    const t = w.find('[role="status"]').text()
    expect(t).toContain('기준정보를 올려 주세요(관리 → 기준정보)')
    expect(t).not.toContain('확인해 주세요')
  })

  it('기준정보가 비었으면 관제 요원에게는 기다리라는 안내', async () => {
    const { w } = setup({ masterEmpty: true })
    await flushPromises()
    expect(w.find('[role="alert"]').exists()).toBe(false)
    expect(w.find('[role="status"]').text()).toContain('관리자에게 알려 주세요')
  })

  it('기준정보가 생기면(masterEmpty 해제) 빈 화면 안내가 사라진다', async () => {
    const { w, plant } = setup({ role: 'ADMIN', masterEmpty: true })
    await flushPromises()
    plant.masterEmpty = false
    await flushPromises()
    expect(w.find('[role="status"]').exists()).toBe(false)
  })

  // T3-VVV 시연 영상: 미등록(빈 기준정보)이면 안내 문구 없이 빈 화면. 변수가 없으면 위처럼 안내한다
  it('VITE_MASTER_EMPTY_NOTICE=false면 기준정보가 비어도 안내 문구가 없다', async () => {
    vi.stubEnv('VITE_MASTER_EMPTY_NOTICE', 'false')
    for (const role of ['ADMIN', 'OPERATOR']) {
      const { w } = setup({ role, masterEmpty: true })
      await flushPromises()
      expect(w.find('[role="status"]').exists()).toBe(false)
      expect(w.find('[role="alert"]').exists()).toBe(false)
      expect(w.text()).not.toContain('기준정보')
      expect(w.find('.stub-scene').exists()).toBe(true) // 3D 자리(빈 바닥)는 그대로
      w.unmount()
    }
  })

  it('VITE_MASTER_EMPTY_NOTICE=false여도 기준정보가 틀리면 지금처럼 안내한다', async () => {
    vi.stubEnv('VITE_MASTER_EMPTY_NOTICE', 'false')
    const { w } = setup({ masterError: ERR })
    await flushPromises()
    expect(w.find('[role="alert"]').exists()).toBe(true)
  })

  it('start가 실패하면 알림', async () => {
    const plant = usePlantStore()
    plant.start = vi.fn(async () => {
      throw new Error('연결 실패')
    })
    plant.stop = vi.fn()
    const w = mount(ControlView, { global: { plugins: [pinia], stubs } })
    await flushPromises()
    expect(w.text()).toContain('연결 실패')
  })
})
