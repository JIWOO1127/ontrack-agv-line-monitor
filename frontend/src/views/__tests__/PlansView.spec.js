import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'

// API·권한은 가짜로 바꾼다 (화면 흐름만 본다)
const api = vi.hoisted(() => ({ uploadPlan: vi.fn(), releasePlan: vi.fn(), fetchPlans: vi.fn() }))
vi.mock('@/api/plans', () => api)
const perms = vi.hoisted(() => ({ set: new Set(['planUpload']) }))
vi.mock('@/stores/session', () => ({ useSessionStore: () => ({ can: (a) => perms.set.has(a) }) }))

import PlansView from '../PlansView.vue'

enableAutoUnmount(afterEach) // 붙여넣기는 document에서 들으므로 시험마다 화면을 닫는다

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

  describe('계획 시트 (T3-66)', () => {
    const HEAD = 'plan_id\tseq\tspec\tqty\tplanned_start\tpriority\tnote'
    function paste(text, target = document.body) {
      const e = new Event('paste', { bubbles: true, cancelable: true })
      Object.defineProperty(e, 'clipboardData', { value: { getData: () => text } })
      target.dispatchEvent(e)
      return e
    }
    const cell = (w, i, ci) => w.get(`[data-cell="${i}-${ci}"]`)
    const sheetValues = (w) =>
      w
        .findAll('[data-test="sheet-row"]')
        .map((r) => r.findAll('input').map((x) => x.element.value))

    it('머리줄 = 양식 열(필수는 *), 빈 행 5개로 시작', async () => {
      const w = await mountView()
      const heads = w.findAll('[data-test="plan-sheet"] thead th').map((t) => t.text())
      expect(heads.join('|')).toContain('plan_id*')
      expect(heads.join('|')).toContain('planned_start')
      expect(heads.join('|')).not.toContain('planned_start*')
      expect(w.findAll('[data-test="sheet-row"]')).toHaveLength(5)
    })

    it('칸에 적고 [검증하기] → 빈 행은 빼고 CSV 파일로 uploadPlan', async () => {
      api.uploadPlan.mockResolvedValue({
        ok: true,
        planId: 'P-1',
        rowCount: 1,
        duplicate: false,
        errors: [],
      })
      const w = await mountView()
      const vals = ['P-1', '1', 'CARGO', '2', '9:00', '보통', '메모']
      for (let ci = 0; ci < vals.length; ci++) await cell(w, 1, ci).setValue(vals[ci])
      await cell(w, 1, 4).trigger('change')
      expect(cell(w, 1, 4).element.value).toBe('09:00:00')
      await w.get('[data-test="sheet-upload"]').trigger('click')
      await flushPromises()
      const file = api.uploadPlan.mock.calls[0][0]
      expect(file.name).toBe('P-1.csv')
      expect(await file.text()).toBe(
        'plan_id,seq,spec,qty,planned_start,priority,note\r\nP-1,1,CARGO,2,09:00:00,보통,메모\r\n',
      )
      expect(w.text()).toContain('계획 시트 · 1행')
      expect(sheetValues(w)[0][0]).toBe('P-1') // 빈 행을 빼고 위로 당김
    })

    it('화면 아무 곳 Ctrl+V → 머리줄 기준으로 시트를 채운다', async () => {
      const w = await mountView()
      const e = paste(`계획 ID\t순번\t사양\t수량\t우선순위\t담당\r\nP-2\t1\tWAV\t1\t긴급\t김\r\n`)
      await flushPromises()
      expect(e.defaultPrevented).toBe(true)
      expect(sheetValues(w)[0]).toEqual(['P-2', '1', 'WAV', '1', '', '긴급', ''])
      expect(w.get('[data-test="sheet-notes"]').text()).toContain('양식에 없는 열은 뺐습니다: 담당')
    })

    it('칸 안 Ctrl+V: 여러 칸이면 그 칸부터 펼치고, 한 칸이면 그대로 둔다', async () => {
      const w = await mountView()
      const e1 = paste('CARGO\t3\t9:30\t보통\r\nWAV\t1\t\t긴급\r\n', cell(w, 0, 2).element)
      await flushPromises()
      expect(e1.defaultPrevented).toBe(true)
      expect(sheetValues(w)[0].slice(2, 6)).toEqual(['CARGO', '3', '09:30:00', '보통'])
      expect(sheetValues(w)[1].slice(2, 6)).toEqual(['WAV', '1', '', '긴급'])
      const e2 = paste('P-3', cell(w, 0, 0).element)
      expect(e2.defaultPrevented).toBe(false) // 브라우저가 그대로 넣음
    })

    it('검증에서 틀린 칸은 시트에서 빨갛게, 고치면 꺼진다', async () => {
      api.uploadPlan.mockResolvedValue({
        ok: false,
        planId: 'P-1',
        rowCount: 2,
        duplicate: false,
        errors: [{ row: 3, field: 'spec', reason: '없는 사양 TRUCK' }],
      })
      const w = await mountView()
      paste(`${HEAD}\nP-1\t1\tCARGO\t1\t\t보통\t\nP-1\t2\tTRUCK\t1\t\t보통\t\n`)
      await flushPromises()
      await w.get('[data-test="sheet-upload"]').trigger('click')
      await flushPromises()
      const rows = w.findAll('[data-test="sheet-row"]')
      expect(rows[0].classes()).not.toContain('row-bad')
      expect(rows[1].classes()).toContain('row-bad')
      const bad = rows[1].find('.cell-bad')
      expect(bad.find('input').element.value).toBe('TRUCK')
      expect(bad.attributes('title')).toContain('없는 사양')
      await cell(w, 1, 2).setValue('CARGO')
      expect(w.findAll('[data-test="sheet-row"]')[1].find('.cell-bad').exists()).toBe(false)
    })

    it('읽을 수 없는 붙여넣기·빈 시트는 이유만 보이고 올리지 않는다', async () => {
      const w = await mountView()
      paste('아무 글자\n')
      await flushPromises()
      expect(w.get('[data-test="sheet-notes"]').text()).toMatch(/머리줄/)
      await w.get('[data-test="sheet-upload"]').trigger('click')
      await flushPromises()
      expect(api.uploadPlan).not.toHaveBeenCalled()
      expect(w.get('[data-test="sheet-notes"]').text()).toMatch(/적은 행이 없습니다/)
    })

    it('행 추가·행 지우기·모두 지우기', async () => {
      const w = await mountView()
      await w.get('[data-test="sheet-add"]').trigger('click')
      expect(w.findAll('[data-test="sheet-row"]')).toHaveLength(6)
      await cell(w, 0, 0).setValue('A')
      await cell(w, 1, 0).setValue('B')
      await w.findAll('[data-test="sheet-row"]')[0].get('button.x').trigger('click')
      expect(sheetValues(w)[0][0]).toBe('B')
      await w.get('[data-test="sheet-clear"]').trigger('click')
      expect(w.findAll('[data-test="sheet-row"]')).toHaveLength(5)
      expect(
        sheetValues(w)
          .flat()
          .every((v) => v === ''),
      ).toBe(true)
    })

    it('조회 전용 사용자에게는 시트가 없고 붙여넣기도 무시', async () => {
      perms.set = new Set()
      const w = await mountView()
      expect(w.find('[data-test="plan-sheet"]').exists()).toBe(false)
      const e = paste(`${HEAD}\nP\t1\tCARGO\t1\t\t보통\t`)
      expect(e.defaultPrevented).toBe(false)
    })

    it('화면을 떠나면 붙여넣기 듣기를 그만둔다', async () => {
      const w = await mountView()
      w.unmount()
      const e = paste(`${HEAD}\nP\t1\tCARGO\t1\t\t보통\t`)
      expect(e.defaultPrevented).toBe(false)
    })
  })
})
