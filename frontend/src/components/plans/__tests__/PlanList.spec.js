import { mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const { downloadText } = vi.hoisted(() => ({ downloadText: vi.fn() }))
vi.mock('../planTemplate', async (orig) => ({ ...(await orig()), downloadText }))

import PlanList from '../PlanList.vue'

const plan = {
  planId: 'PLAN-1',
  version: 1,
  status: 'RELEASED',
  total: 3,
  rowCount: 1,
  createdAt: 1,
  releasedAt: 2,
}

describe('PlanList CSV 내려받기', () => {
  beforeEach(() => downloadText.mockClear())

  it('버튼을 누르면 계획 목록 CSV를 내려받는다', async () => {
    const w = mount(PlanList, { props: { plans: [plan] } })
    await w.get('[data-test="list-csv"]').trigger('click')
    expect(downloadText).toHaveBeenCalledTimes(1)
    const [name, text] = downloadText.mock.calls[0]
    expect(name).toMatch(/^투입계획_\d{4}-\d{4}\.csv$/)
    expect(text).toContain('PLAN-1')
  })

  it('계획이 없으면 버튼이 꺼져 있다', async () => {
    const w = mount(PlanList, { props: { plans: [] } })
    expect(w.get('[data-test="list-csv"]').attributes('disabled')).toBeDefined()
  })
})
