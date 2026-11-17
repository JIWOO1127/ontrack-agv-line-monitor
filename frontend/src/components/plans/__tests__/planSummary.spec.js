import { describe, expect, it } from 'vitest'
import { planSummary } from '../planSummary'

const p = (o) => ({ planId: 'P', status: 'RELEASED', total: 10, released: null, done: null, ...o })

describe('planSummary', () => {
  it('발행·진행 중·검증 대기·계획 대수, 진행률을 모르면 null', () => {
    const s = planSummary([p({ total: 14 }), p({ status: 'VALIDATED', total: 4 }), p({ total: 6 })])
    expect(s).toEqual({
      released: 2,
      inProgress: 2,
      validated: 1,
      total: 20,
      input: null,
      done: null,
    })
  })
  it('진행률이 오면 합계, 다 끝난 계획은 진행 중에서 뺌', () => {
    const s = planSummary([p({ released: 10, done: 10 }), p({ released: 3, done: 1 })])
    expect(s.input).toBe(13)
    expect(s.done).toBe(11)
    expect(s.inProgress).toBe(1)
  })
  it('빈 목록', () => {
    expect(planSummary(null)).toEqual({
      released: 0,
      inProgress: 0,
      validated: 0,
      total: 0,
      input: null,
      done: null,
    })
  })
})
