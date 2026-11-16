import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'

// WebSocket은 가짜로: 테스트가 받은 메시지를 직접 넣는다
const realtime = vi.hoisted(() => ({ handlers: null }))
vi.mock('@/api/realtime', async (importOriginal) => ({
  ...(await importOriginal()),
  connectRealtime: (handlers) => {
    realtime.handlers = handlers
    return () => {}
  },
}))

import StatusBoard from '../components/StatusBoard.vue'

const ME = { employee_no: '12345678', name: '관제요원', role: 'OPERATOR' }
const LISTS = {
  '/api/equipments': [
    {
      equip_id: 'S1-PLC1',
      state: 'RUN',
      current_body_no: null,
      alarm_code: null,
      last_received_at: null,
    },
    {
      equip_id: 'CHA-EQ1',
      state: null,
      current_body_no: null,
      alarm_code: null,
      last_received_at: null,
    },
  ],
  '/api/zones': [{ zone_id: 'BF', state: 'RUN', occupied: 1, capacity: 2, stop_reason: null }],
  '/api/vehicles': [],
  '/api/agvs': [
    { agv_id: 'AGV-B01', x: null, y: null, comm_lost: null, driving: null, battery_charge: null },
  ],
}

function mockApi({ loggedIn }) {
  globalThis.fetch = vi.fn(async (url) => {
    if (url === '/api/auth/me') {
      return loggedIn
        ? { ok: true, status: 200, json: async () => ME }
        : { ok: false, status: 401, json: async () => ({}) }
    }
    return {
      ok: true,
      status: 200,
      json: async () => ({ items: LISTS[url], total: LISTS[url].length }),
    }
  })
}

describe('StatusBoard', () => {
  beforeEach(() => vi.useFakeTimers())
  afterEach(() => {
    vi.useRealTimers()
    vi.restoreAllMocks()
  })

  it('로그인 안 했으면 로그인 칸을 보인다', async () => {
    mockApi({ loggedIn: false })
    const wrapper = mount(StatusBoard)
    await flushPromises()

    expect(wrapper.find('form.login').exists()).toBe(true)
  })

  it('REST로 표를 채우고, 못 받은 설비는 받은 적 없음으로 보인다', async () => {
    mockApi({ loggedIn: true })
    const wrapper = mount(StatusBoard)
    await flushPromises()

    const rows = wrapper.findAll('[data-test="equipments"] tbody tr')
    expect(rows).toHaveLength(2)
    expect(rows[1].text()).toContain('받은 적 없음')
    expect(wrapper.find('[data-test="zones"]').text()).toContain('1 / 2')
  })

  it('WebSocket으로 받은 값은 0.5초 뒤 한 번에 덮어쓴다', async () => {
    mockApi({ loggedIn: true })
    const wrapper = mount(StatusBoard)
    await flushPromises()

    realtime.handlers.onMessage('/topic/equipments', {
      ...LISTS['/api/equipments'][0],
      state: 'FAULT',
      alarm_code: 'E-1',
    })
    realtime.handlers.onMessage('/topic/vehicles', {
      body_no: 'PV5-261116-0001',
      status: 'IN_PROGRESS',
      reworked: false,
    })
    await flushPromises()
    expect(wrapper.find('[data-test="equipments"]').text()).not.toContain('FAULT') // 아직

    vi.advanceTimersByTime(500)
    await flushPromises()
    expect(wrapper.find('[data-test="equipments"] tbody tr').text()).toContain('FAULT')
    expect(wrapper.findAll('[data-test="vehicles"] tbody tr')).toHaveLength(1)
  })
})
