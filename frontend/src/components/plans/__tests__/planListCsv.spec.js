import { describe, expect, it } from 'vitest'
import { planListCsv } from '../planListCsv'

const lines = (csv) => csv.replace(/^﻿/, '').trim().split('\r\n')

describe('planListCsv', () => {
  it('계획마다 한 줄, 상태는 한국어, 진행률이 없으면 칸을 뺀다', () => {
    const csv = planListCsv([
      {
        planId: 'PLAN-1',
        version: 2,
        status: 'RELEASED',
        total: 12,
        rowCount: 3,
        createdAt: Date.parse('2026-11-17T09:00:00+09:00'),
        releasedAt: Date.parse('2026-11-17T09:10:00+09:00'),
      },
    ])
    const l = lines(csv)
    expect(csv.startsWith('﻿')).toBe(true)
    expect(l[0]).toBe('계획 ID,버전,상태,대수,줄 수,올림,발행')
    expect(l[1].startsWith('PLAN-1,2,발행,12,3,')).toBe(true)
  })

  it('투입·완료가 하나라도 있으면 그 칸을 넣는다', () => {
    const csv = planListCsv([
      { planId: 'A', version: 1, status: 'VALIDATED', total: 5, released: 2, done: 1 },
      { planId: 'B', version: 1, status: 'DONE', total: 4, released: null, done: null },
    ])
    const l = lines(csv)
    expect(l[0]).toContain('투입,완료')
    expect(l[1]).toContain(',2,1,')
    expect(l[2]).toMatch(/,,,/) // 모르는 값은 빈 칸
  })

  it('값이 비었거나 목록이 비어도 머리글은 나온다', () => {
    expect(lines(planListCsv([]))).toHaveLength(1)
    expect(lines(planListCsv(null))).toHaveLength(1)
    expect(lines(planListCsv([{ planId: 'X' }]))[1]).toMatch(/^X,/)
  })

  it('쉼표가 든 계획 ID는 따옴표로 감싼다', () => {
    expect(lines(planListCsv([{ planId: 'a,b', version: 1, status: 'DONE' }]))[1]).toMatch(
      /^"a,b",/,
    )
  })
})
