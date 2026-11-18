import { describe, expect, it } from 'vitest'
import { buildLayout } from '@/domain/master/adapter'
import { loadGithubSheets } from '@/domain/master/__tests__/loadMaster'
import { mapVehicle } from '@/api/mappers'
import {
  cardFileName,
  duration,
  vehicleCardCsv,
  vehicleRecord,
  vehicleStepsCsv,
  ymdhms,
} from '../vehicleExport'

const layout = buildLayout(loadGithubSheets())
const at = (hms) => `2026-11-18T${hms}+09:00`
const lines = (csv) => csv.replace(/^﻿/, '').trim().split('\r\n')

// tracking.md 차량 모양 (서버 응답) → 매퍼를 거친 값으로 시험한다
const step = (id, round, a, s, e, result = null, ng = null) => ({
  step_id: id,
  round,
  arrived_at: a && at(a),
  started_at: s && at(s),
  ended_at: e && at(e),
  result,
  ng_code: ng,
})
const done = mapVehicle({
  body_no: 'PV5-261118-0003',
  spec: 'CARGO',
  plan_id: 'PLAN-261118-01',
  plan_seq: 3,
  status: 'DONE',
  registered_at: at('09:02:10'),
  completed_at: at('10:48:55'),
  steps: [
    step('IN', 1, '09:02:10', null, '09:02:10'),
    step('M1', 1, '09:02:12', '09:02:12', '09:04:16'),
    step('S2', 1, '09:14:30', '09:14:31', '09:18:11', 'NG', 'NG01'),
    step('S2', 2, null, '09:18:12', '09:21:52', 'OK'),
    step('Q1', 1, '09:30:00', '09:30:01', '09:32:05', 'OK'),
    step('OUT', 1, '10:48:50', null, '10:48:55'),
  ],
})
const running = mapVehicle({
  body_no: 'PV5-261118-0004',
  spec: 'PASSENGER',
  plan_id: 'PLAN-261118-01',
  plan_seq: 4,
  status: 'IN_PROGRESS',
  registered_at: at('09:04:14'),
  steps: [step('IN', 1, '09:04:14', null, '09:04:14'), step('M1', 1, '09:04:16', '09:04:16', null)],
})

describe('시각·시간 모양', () => {
  it('YYYY-MM-DD HH:mm:ss (한국 시간), H:MM:SS', () => {
    expect(ymdhms(Date.parse(at('09:02:10')))).toBe('2026-11-18 09:02:10')
    expect(ymdhms(null)).toBe('')
    expect(duration(6405)).toBe('1:46:45')
    expect(duration(null)).toBe('')
  })
  it('파일 이름에 차체 번호, 못 쓰는 글자는 _', () => {
    const now = new Date(2026, 10, 18, 10, 32)
    expect(cardFileName('PV5-261118-0003', now)).toBe('차량이력카드_PV5-261118-0003_1118-1032.csv')
    expect(cardFileName('A/B', now)).toBe('차량이력카드_A_B_1118-1032.csv')
  })
})

describe('vehicleRecord (이력카드 내용)', () => {
  it('머리: 사양·서열·투입/출고·리드타임·재작업·최종 판정', () => {
    const { head } = vehicleRecord(done, layout)
    const h = Object.fromEntries(head)
    expect(h['차체 번호']).toBe('PV5-261118-0003')
    expect(h['사양']).toBe('카고 (CARGO)')
    expect(h['계획 순번(서열)']).toBe(3)
    expect(h['투입']).toBe('2026-11-18 09:02:10')
    expect(h['출고']).toBe('2026-11-18 10:48:55')
    expect(h['리드타임']).toBe('1:46:45')
    expect(h['재작업']).toBe('1회 (S2)')
    expect(h['최종 판정']).toBe('합격')
  })

  it('공정 표: 라우팅 순서 전부, 회차마다 한 줄, 공정명·라인·설비·기준 시간은 기준정보', () => {
    const { rows } = vehicleRecord(done, layout)
    const ids = rows.map((r) => `${r.stepId}${r.round ?? '-'}`)
    // 카고 라우팅: IN M1~M5 BF S2 Q1 Q2 Q3 OUT (S2만 2회차)
    expect(ids[0]).toBe('IN1')
    expect(ids).toContain('S21')
    expect(ids).toContain('S22')
    expect(ids.indexOf('S22')).toBe(ids.indexOf('S21') + 1)
    const m1 = rows.find((r) => r.stepId === 'M1')
    expect(m1).toMatchObject({ name: '도어 탈거', line: '트림', workSec: 124, stdSec: 124 })
    expect(rows.find((r) => r.stepId === 'S2').task).not.toBe('')
    expect(m1.equip).toContain('M1-EQ1')
    const ng = rows.find((r) => r.stepId === 'S2' && r.round === 1)
    expect(ng).toMatchObject({ result: 'NG', ngCode: 'NG01', ngText: '체결 불량', workSec: 220 })
    expect(rows.find((r) => r.stepId === 'S2' && r.round === 2).note).toBe('재작업')
    // 기록이 없는 공정도 줄은 남긴다 (완료 차량이면 '기록 없음')
    expect(rows.find((r) => r.stepId === 'M3')).toMatchObject({ round: null, note: '기록 없음' })
  })

  it('진행 중: 남은 공정은 미진행, 끝나지 않은 공정은 진행 중, 판정은 진행 중', () => {
    const { head, rows } = vehicleRecord(running, layout)
    expect(Object.fromEntries(head)['최종 판정']).toBe('진행 중')
    expect(Object.fromEntries(head)['리드타임']).toBe('')
    expect(rows.find((r) => r.stepId === 'M1').note).toBe('진행 중')
    expect(rows.find((r) => r.stepId === 'M2').note).toBe('미진행')
  })

  it('마지막 판정이 NG면 불합격', () => {
    const bad = { ...done, steps: done.steps.filter((s) => s.stepId !== 'S2' || true) }
    bad.steps = bad.steps.map((s) =>
      s.stepId === 'Q1'
        ? { ...s, attempts: [{ ...s.attempts[0], result: 'NG', ngCode: 'NG05' }] }
        : s,
    )
    expect(Object.fromEntries(vehicleRecord(bad, layout).head)['최종 판정']).toBe('불합격 (Q1)')
  })

  it('기준정보가 없어도 받은 공정만으로 만든다', () => {
    const { rows } = vehicleRecord(done, null)
    expect(rows.map((r) => r.stepId)).toEqual(['IN', 'M1', 'S2', 'S2', 'Q1', 'OUT'])
    expect(rows[1]).toMatchObject({ name: '', task: '', line: '', equip: '', stdSec: null })
  })
})

describe('CSV', () => {
  it('이력카드: 제목 → 머리 → 빈 줄 → 공정 표, 판정은 한국어', () => {
    const l = lines(vehicleCardCsv(done, layout, Date.parse(at('11:00:00'))))
    expect(l[0]).toBe('차량 이력카드')
    expect(l[1]).toBe('차체 번호,PV5-261118-0003')
    expect(l).toContain('내려받은 시각,2026-11-18 11:00:00')
    const head = l.indexOf(
      '순번,라인,공정,공정명,작업 내용,설비,회차,도착,시작,종료,작업(초),기준(초),판정,NG 코드,NG 사유,비고',
    )
    expect(head).toBeGreaterThan(1)
    expect(l[head - 1]).toBe('')
    const s2 = l.filter((x) => /,S2,/.test(x))
    expect(s2[0]).toMatch(
      /,1,2026-11-18 09:14:30,2026-11-18 09:14:31,2026-11-18 09:18:11,220,\d*,불합격,NG01,체결 불량,$/,
    )
    expect(s2[1]).toMatch(/,2,,2026-11-18 09:18:12,.*,합격,,,재작업$/)
  })

  it('공정별 상세: 거른 차량 전부 × 기록된 회차만, 앞에 차체·사양·계획', () => {
    const l = lines(vehicleStepsCsv([done, running], layout))
    expect(l[0]).toBe(
      '차체 번호,사양,계획 ID,계획 순번,상태,순번,라인,공정,공정명,작업 내용,설비,회차,도착,시작,종료,작업(초),기준(초),판정,NG 코드,NG 사유,비고',
    )
    expect(l.filter((x) => x.startsWith('PV5-261118-0003,'))).toHaveLength(6)
    expect(l.filter((x) => x.startsWith('PV5-261118-0004,'))).toHaveLength(2)
    expect(l.some((x) => x.includes('미진행') || x.includes('기록 없음'))).toBe(false)
    expect(l[1]).toMatch(/^PV5-261118-0003,카고,PLAN-261118-01,3,완료,1,/)
  })
})
