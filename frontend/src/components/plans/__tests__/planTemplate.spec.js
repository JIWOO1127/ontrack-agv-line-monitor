import { describe, expect, it } from 'vitest'
import { PLAN_COLUMNS, examplePlanId, isCsvFile, planTemplateCsv, toCheck } from '../planTemplate'

describe('planTemplateCsv', () => {
  const now = Date.UTC(2026, 10, 16, 3, 0, 0)
  it('BOM + 열 이름 + 예시 2행, CRLF', () => {
    const csv = planTemplateCsv(now)
    expect(csv.charCodeAt(0)).toBe(0xfeff)
    const lines = csv.slice(1).trimEnd().split('\r\n')
    expect(lines).toHaveLength(3)
    expect(lines[0]).toBe(PLAN_COLUMNS.join(','))
    expect(lines[1].split(',')).toHaveLength(PLAN_COLUMNS.length)
    expect(lines[1]).toContain('PLAN-261116-01,1,CARGO,6,09:00:00')
    expect(lines[2]).toContain(',2,PASSENGER,2,')
  })
  it('계획 ID는 한국 날짜 (UTC 자정 직전이어도)', () => {
    expect(examplePlanId(Date.UTC(2026, 10, 16, 16, 0, 0))).toBe('PLAN-261117-01')
  })
})

describe('toCheck', () => {
  it('정상 결과', () => {
    expect(toCheck({ ok: true, planId: 'P1', rowCount: 3, errors: [], duplicate: false })).toEqual({
      ok: true,
      planId: 'P1',
      rowCount: 3,
      errors: [],
      duplicate: false,
      message: '',
    })
  })
  it('같은 파일 두 번 → duplicate 유지', () => {
    expect(
      toCheck({ ok: true, planId: 'P1', rowCount: 3, errors: [], duplicate: true }).duplicate,
    ).toBe(true)
  })
  it('400 PLAN_INVALID 오류도 표로', () => {
    const c = toCheck({
      status: 400,
      code: 'PLAN_INVALID',
      message: '틀린 행 2개',
      errors: [{ row: 3, field: 'spec', reason: '없는 사양 S9' }],
    })
    expect(c.ok).toBe(false)
    expect(c.errors).toHaveLength(1)
    expect(c.message).toBe('틀린 행 2개')
  })
  it('알 수 없는 값은 null', () => {
    expect(toCheck(null)).toBeNull()
    expect(toCheck(new Error('network'))).toBeNull()
    expect(toCheck({ status: 500, code: 'X', errors: [] })).toBeNull()
  })
})

describe('isCsvFile', () => {
  it('이름이나 형식으로', () => {
    expect(isCsvFile({ name: 'plan.CSV', type: '' })).toBe(true)
    expect(isCsvFile({ name: 'x', type: 'text/csv' })).toBe(true)
    expect(isCsvFile({ name: 'plan.xlsx', type: '' })).toBe(false)
    expect(isCsvFile(null)).toBe(false)
  })
})
