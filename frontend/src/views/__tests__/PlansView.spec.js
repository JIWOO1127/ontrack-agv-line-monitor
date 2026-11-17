import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'

// API·권한은 가짜로 바꾼다 (화면 흐름만 본다)
const api = vi.hoisted(() => ({ uploadPlan: vi.fn(), releasePlan: vi.fn(), fetchPlans: vi.fn() }))
vi.mock('@/api/plans', () => api)
const perms = vi.hoisted(() => ({ set: new Set(['planUpload']) }))
vi.mock('@/stores/session', () => ({ useSessionStore: () => ({ can: (a) => perms.set.has(a) }) }))

import PlansView from '../PlansView.vue'

const csv = (name = 'plan.csv') => new File(['plan_id,seq\n'], name, { type: 'text/csv' })
const released = {
  planId: 'PLAN-261116-01',
  version: 1,
  status: 'RELEASED',
  total: 13,
  released: 4,
  done: 2,
  createdAt: 1,
  releasedAt: 2,
}

async function mountView() {
  const w = mount(PlansView, { attachTo: document.body })
  await flushPromises()
  return w
}
async function upload(w, file = csv()) {
  w.findComponent({ name: 'PlanFileDrop' }).vm.$emit('file', file)
  await flushPromises()
}

beforeEach(() => {
  vi.clearAllMocks()
  perms.set = new Set(['planUpload'])
  api.fetchPlans.mockResolvedValue([released])
  document.body.innerHTML = ''
})

describe('PlansView', () => {
  it('처음 열면 계획 목록과 진행률', async () => {
    const w = await mountView()
    expect(api.fetchPlans).toHaveBeenCalledTimes(1)
    const rows = w.findAll('[data-test="plan-row"]')
    expect(rows).toHaveLength(1)
    expect(rows[0].text()).toContain('PLAN-261116-01')
    expect(rows[0].text()).toContain('4/13')
    expect(rows[0].text()).toContain('2/13')
  })

  it('제목 옆 요약 줄 (기준 시각·진행 중·발행·대수·투입·완료·검증 대기)', async () => {
    const w = await mountView()
    const t = w.get('[data-test="summary"]').text()
    expect(t).toContain('진행 중 계획1')
    expect(t).toContain('계획 대수13대')
    expect(t).toContain('계획 투입4')
    expect(t).toContain('계획 완료2')
    expect(t).toContain('검증 대기0')
    expect(w.text()).toMatch(/기준 시각 \d{2}:\d{2}:\d{2}/)
  })

  it('틀린 행이 있으면 행·열·이유를 모두 표로, 발행 버튼은 꺼짐', async () => {
    api.uploadPlan.mockResolvedValue({
      ok: false,
      planId: 'PLAN-261116-02',
      rowCount: 5,
      duplicate: false,
      errors: [
        { row: 4, field: 'qty', reason: '1 이상 정수' },
        { row: 3, field: 'spec', reason: '없는 사양 S9' },
        { row: 3, field: 'seq', reason: '순번 겹침' },
      ],
    })
    const w = await mountView()
    await upload(w)
    expect(api.uploadPlan).toHaveBeenCalledTimes(1)
    const rows = w.findAll('[data-test="error-row"]')
    expect(rows).toHaveLength(3)
    expect(rows[0].text()).toContain('3')
    expect(rows[0].text()).toContain('spec')
    expect(rows[0].text()).toContain('없는 사양 S9')
    expect(rows[2].text()).toContain('qty')
    expect(w.get('[data-test="check-state"]').text()).toBe('틀린 행 있음')
    expect(w.get('[data-test="release"]').attributes('disabled')).toBeDefined()
  })

  it('같은 파일을 두 번 올리면 "이미 올린 파일" 안내', async () => {
    api.uploadPlan
      .mockResolvedValueOnce({
        ok: true,
        planId: 'PLAN-261116-02',
        rowCount: 2,
        errors: [],
        duplicate: false,
      })
      .mockResolvedValueOnce({
        ok: true,
        planId: 'PLAN-261116-02',
        rowCount: 2,
        errors: [],
        duplicate: true,
      })
    const w = await mountView()
    await upload(w)
    expect(w.find('[data-test="duplicate"]').exists()).toBe(false)
    await upload(w)
    expect(w.get('[data-test="duplicate"]').text()).toContain('이미 올린 파일')
  })

  it('이미 발행된 계획이면 발행 못 함', async () => {
    api.uploadPlan.mockResolvedValue({
      ok: true,
      planId: 'PLAN-261116-01',
      rowCount: 2,
      errors: [],
      duplicate: true,
    })
    const w = await mountView()
    await upload(w)
    expect(w.get('[data-test="release"]').attributes('disabled')).toBeDefined()
    expect(w.text()).toContain('이미 발행된 계획')
  })

  it('[발행] → 화면 안 확인 → releasePlan → 목록 다시 읽기', async () => {
    api.uploadPlan.mockResolvedValue({
      ok: true,
      planId: 'PLAN-261116-02',
      rowCount: 2,
      errors: [],
      duplicate: false,
    })
    api.releasePlan.mockResolvedValue({ planId: 'PLAN-261116-02', status: 'RELEASED' })
    const w = await mountView()
    await upload(w)
    const confirmSpy = vi.spyOn(window, 'confirm')
    await w.get('[data-test="release"]').trigger('click')
    expect(api.releasePlan).not.toHaveBeenCalled() // 확인 전에는 안 보냄
    expect(w.get('[data-test="confirm-dialog"]').text()).toContain('PLAN-261116-02')
    expect(confirmSpy).not.toHaveBeenCalled() // 브라우저 confirm을 쓰지 않음
    const before = api.fetchPlans.mock.calls.length
    await w.get('[data-test="confirm-ok"]').trigger('click')
    await flushPromises()
    expect(api.releasePlan).toHaveBeenCalledExactlyOnceWith('PLAN-261116-02')
    expect(api.fetchPlans.mock.calls.length).toBeGreaterThan(before)
    expect(w.get('[data-test="message"]').text()).toContain('발행했습니다')
    expect(w.find('[data-test="confirm-dialog"]').exists()).toBe(false)
    expect(w.find('[data-test="release"]').exists()).toBe(false) // 검증 결과 닫힘
    confirmSpy.mockRestore()
  })

  it('확인 대화상자에서 취소하면 보내지 않는다', async () => {
    api.uploadPlan.mockResolvedValue({
      ok: true,
      planId: 'PLAN-261116-02',
      rowCount: 2,
      errors: [],
      duplicate: false,
    })
    const w = await mountView()
    await upload(w)
    await w.get('[data-test="release"]').trigger('click')
    await w.get('[data-test="confirm-cancel"]').trigger('click')
    expect(api.releasePlan).not.toHaveBeenCalled()
    expect(w.find('[data-test="confirm-dialog"]').exists()).toBe(false)
  })

  it('발행이 409면 이미 발행됐다고 알린다', async () => {
    api.uploadPlan.mockResolvedValue({
      ok: true,
      planId: 'PLAN-261116-02',
      rowCount: 2,
      errors: [],
      duplicate: false,
    })
    api.releasePlan.mockRejectedValue(
      Object.assign(new Error('이미 발행된 계획입니다.'), { status: 409, code: 'CONFLICT' }),
    )
    const w = await mountView()
    await upload(w)
    await w.get('[data-test="release"]').trigger('click')
    await w.get('[data-test="confirm-ok"]').trigger('click')
    await flushPromises()
    expect(w.get('[data-test="message"]').text()).toContain('이미 발행된 계획')
  })

  it('CSV가 아니면 올리지 않는다', async () => {
    const w = await mountView()
    await upload(w, new File(['x'], 'plan.xlsx'))
    expect(api.uploadPlan).not.toHaveBeenCalled()
    expect(w.get('[data-test="message"]').text()).toContain('CSV 파일만')
  })

  it('서버가 400 PLAN_INVALID를 던져도 표로 보인다', async () => {
    api.uploadPlan.mockRejectedValue(
      Object.assign(new Error('틀린 행 1개'), {
        status: 400,
        code: 'PLAN_INVALID',
        errors: [{ row: 2, field: 'spec', reason: '없는 사양' }],
      }),
    )
    const w = await mountView()
    await upload(w)
    expect(w.findAll('[data-test="error-row"]')).toHaveLength(1)
  })

  it('목록의 검증된 계획도 발행할 수 있다', async () => {
    api.fetchPlans.mockResolvedValue([
      released,
      { ...released, planId: 'PLAN-261116-03', status: 'VALIDATED', createdAt: 5 },
    ])
    const w = await mountView()
    const btns = w.findAll('[data-test="list-release"]')
    expect(btns).toHaveLength(1)
    await btns[0].trigger('click')
    expect(w.get('[data-test="confirm-dialog"]').text()).toContain('PLAN-261116-03')
  })

  it("can('planUpload')가 없으면 올리기·발행 버튼을 숨긴다", async () => {
    perms.set = new Set()
    api.fetchPlans.mockResolvedValue([
      released,
      { ...released, planId: 'PLAN-261116-03', status: 'VALIDATED' },
    ])
    const w = await mountView()
    expect(w.find('[data-test="upload"]').exists()).toBe(false)
    expect(w.find('[data-test="list-release"]').exists()).toBe(false)
    expect(w.find('[data-test="read-only"]').exists()).toBe(true)
    expect(w.find('[data-test="template"]').exists()).toBe(true) // 양식은 누구나
  })

  it('목록을 못 읽으면 오류 안내', async () => {
    api.fetchPlans.mockRejectedValue(new Error('network'))
    const w = await mountView()
    expect(w.text()).toContain('계획 목록을 불러오지 못했습니다')
  })
})
