import { describe, it, expect, vi, afterEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import HealthStatus from '../components/HealthStatus.vue'

function mockFetch(status, body) {
  globalThis.fetch = vi.fn().mockResolvedValue({ status, json: async () => body })
}

describe('HealthStatus', () => {
  afterEach(() => vi.restoreAllMocks())

  it('API와 DB가 UP이면 둘 다 UP으로 보인다', async () => {
    mockFetch(200, { status: 'UP', db: 'UP', dbTime: '2026-11-11T09:00:00+09:00' })
    const wrapper = mount(HealthStatus)
    await flushPromises()
    expect(wrapper.findAll('dd.up')).toHaveLength(2)
  })

  it('DB가 DOWN(503)이면 DB를 DOWN으로 보인다', async () => {
    mockFetch(503, { status: 'UP', db: 'DOWN', dbTime: null })
    const wrapper = mount(HealthStatus)
    await flushPromises()
    expect(wrapper.find('dd.down').text()).toBe('DOWN')
  })

  it('API가 응답하지 않으면 연결 실패를 보인다', async () => {
    globalThis.fetch = vi.fn().mockRejectedValue(new Error('network'))
    const wrapper = mount(HealthStatus)
    await flushPromises()
    expect(wrapper.text()).toContain('연결 실패')
  })
})
