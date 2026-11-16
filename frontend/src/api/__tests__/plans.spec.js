import { describe, it, expect, beforeEach, vi } from 'vitest'
import { fetchPlans, releasePlan, resetFakePlans, uploadPlan } from '../plans'
import { PLAN_COLUMNS } from '../fake/planCsv'

const HEADER = PLAN_COLUMNS.join(',')
const csv = (...lines) => new File([lines.join('\r\n')], 'plan.csv', { type: 'text/csv' })

describe('투입 계획 (fake 모드)', () => {
  beforeEach(() => {
    vi.unstubAllEnvs()
    resetFakePlans()
  })

  it('맞는 파일이면 검증 통과 → 발행 → 목록', async () => {
    const r = await uploadPlan(
      csv(HEADER, 'PLAN-T-01,1,CARGO,3,09:00:00,보통,', 'PLAN-T-01,2,PASSENGER,1,,긴급,메모'),
    )
    expect(r).toEqual({ ok: true, planId: 'PLAN-T-01', rowCount: 2, errors: [], duplicate: false })
    let list = await fetchPlans()
    expect(list[0]).toMatchObject({
      planId: 'PLAN-T-01',
      status: 'VALIDATED',
      total: 4,
      rowCount: 2,
      version: 1,
      released: null, // 진행률은 이번 통합에서 뺌(PM)
      done: null,
    })
    const rel = await releasePlan('PLAN-T-01')
    expect(rel.status).toBe('RELEASED')
    expect(rel.releasedAt).toBeTypeOf('number')
    list = await fetchPlans()
    expect(list.find((p) => p.planId === 'PLAN-T-01').status).toBe('RELEASED')
  })

  it('기준정보 투입 계획 시트가 발행된 계획으로 들어 있다', async () => {
    const list = await fetchPlans()
    expect(list.find((p) => p.planId === 'PLAN-261116-01')).toMatchObject({
      status: 'RELEASED',
      total: 14,
    })
  })

  it('UTF-8 BOM이 붙은 엑셀 CSV도 읽는다', async () => {
    const r = await uploadPlan(csv('﻿' + HEADER, 'PLAN-B-01,1,WAV,1,,보통,'))
    expect(r.ok).toBe(true)
  })

  it('열 이름이 다르면 파일 거부 (1행)', async () => {
    const r = await uploadPlan(csv('plan_id,seq,spec,qty,start', 'P,1,CARGO,1,09:00'))
    expect(r.ok).toBe(false)
    expect(r.errors[0]).toMatchObject({ row: 1 })
    const reasons = r.errors.map((e) => e.reason).join(' / ')
    expect(reasons).toContain('없는 열')
    expect(reasons).toContain('양식에 없는 열')
  })

  it('없는 사양, qty 0, seq 중복을 행 번호와 함께 모두 알려 준다', async () => {
    const r = await uploadPlan(
      csv(HEADER, 'P1,1,S9,1,,보통,', 'P1,2,CARGO,0,,보통,', 'P1,2,WAV,1,,보통,'),
    )
    expect(r.ok).toBe(false)
    expect(r.errors).toEqual(
      expect.arrayContaining([
        expect.objectContaining({ row: 2, field: 'spec' }),
        expect.objectContaining({ row: 3, field: 'qty' }),
        expect.objectContaining({ row: 4, field: 'seq' }),
      ]),
    )
    expect(r.errors).toHaveLength(3)
  })

  it('빈 파일·열 이름만 있는 파일은 거부', async () => {
    const empty = await uploadPlan(new File([''], 'e.csv'))
    expect(empty).toMatchObject({ ok: false, rowCount: 0 })
    expect(empty.errors[0].reason).toContain('빈 파일')
    const headerOnly = await uploadPlan(csv(HEADER))
    expect(headerOnly.ok).toBe(false)
    expect(headerOnly.errors[0]).toMatchObject({ row: null, field: 'file' })
    expect(headerOnly.errors[0].reason).toContain('계획 행이 없습니다')
  })

  it('같은 파일을 두 번 올리면 계획은 하나, duplicate=true', async () => {
    const text = [HEADER, 'PLAN-D-01,1,CARGO,2,,보통,'].join('\n')
    const a = await uploadPlan(new File([text], 'a.csv'))
    const b = await uploadPlan(new File([text], 'b.csv'))
    expect(a.duplicate).toBe(false)
    expect(b).toMatchObject({ ok: true, planId: 'PLAN-D-01', duplicate: true })
    expect((await fetchPlans()).filter((p) => p.planId === 'PLAN-D-01')).toHaveLength(1)
  })

  it('이미 발행한 계획은 다시 발행할 수 없다(409), 없는 계획은 404', async () => {
    await uploadPlan(csv(HEADER, 'PLAN-R-01,1,CARGO,1,,보통,'))
    await releasePlan('PLAN-R-01')
    await expect(releasePlan('PLAN-R-01')).rejects.toMatchObject({ status: 409, code: 'CONFLICT' })
    await expect(releasePlan('없는계획')).rejects.toMatchObject({ status: 404 })
  })

  it('같은 plan_id에 다른 파일은 발행 전이어도 409 CONFLICT, 덮어쓰지 않는다 (plans.md 2.4)', async () => {
    await uploadPlan(csv(HEADER, 'PLAN-V-01,1,CARGO,1,,보통,'))
    await expect(uploadPlan(csv(HEADER, 'PLAN-V-01,1,CARGO,2,,보통,'))).rejects.toMatchObject({
      status: 409,
      code: 'CONFLICT',
    })
    const p = (await fetchPlans()).find((x) => x.planId === 'PLAN-V-01')
    expect(p).toMatchObject({ version: 1, total: 1 })
  })

  it('시각은 HH:mm:ss만, 우선순위는 보통·긴급만(빈 값도 오류), plan_id는 영문·숫자·-·_ (plans.md 2)', async () => {
    const r = await uploadPlan(
      csv(
        HEADER,
        'P-2,1,CARGO,1,09:00,보통,',
        'P-2,2,CARGO,1,9:00:00,보통,',
        'P-2,3,CARGO,1,2026-11-16T09:00:00,보통,',
        'P-2,4,CARGO,1,09:00:00,,',
        'P-2,5,CARGO,1,09:00:00,높음,',
      ),
    )
    expect(r.ok).toBe(false)
    const got = r.errors.map((e) => `${e.row}:${e.field}`)
    expect(got).toEqual(
      expect.arrayContaining([
        '2:planned_start',
        '3:planned_start',
        '4:planned_start',
        '5:priority',
        '6:priority',
      ]),
    )
    const bad = await uploadPlan(csv(HEADER, '계획/1,1,CARGO,1,,보통,'))
    expect(bad.errors[0]).toMatchObject({ row: 2, field: 'plan_id' })
  })
})

describe('투입 계획 (server 모드)', () => {
  it('PLAN_INVALID 400은 던지지 않고 검증 결과로 돌려준다', async () => {
    vi.stubEnv('VITE_API_MODE', 'server')
    document.cookie = 'XSRF-TOKEN=t; path=/'
    const body = {
      status: 400,
      code: 'PLAN_INVALID',
      message: '틀린 행',
      errors: [{ row: 3, field: 'spec', reason: '없는 사양 S9' }],
    }
    globalThis.fetch = vi.fn().mockResolvedValue({
      status: 400,
      ok: false,
      headers: new Headers({ 'content-type': 'application/json' }),
      text: async () => JSON.stringify(body),
    })
    const r = await uploadPlan(csv(HEADER))
    expect(r).toEqual({
      ok: false,
      planId: null,
      rowCount: 0,
      errors: [{ row: 3, field: 'spec', reason: '없는 사양 S9' }],
      duplicate: false,
    })
    vi.unstubAllEnvs()
    vi.restoreAllMocks()
  })
})
