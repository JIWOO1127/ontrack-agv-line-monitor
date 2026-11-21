import { describe, expect, it } from 'vitest'
import { buildLayout } from '@/domain/master/adapter'
import { loadGithubSheets } from '@/domain/master/__tests__/loadMaster'
import { mapTask, mapVehicle } from '@/api/mappers'
import { vehicleTag } from '../vehicleTag'

const layout = buildLayout(loadGithubSheets())
const at = (hms) => `2026-11-18T${hms}+09:00`
const NOW = Date.parse(at('11:00:00'))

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
    step('BF', 1, '09:20:00', null, '09:25:00'),
    step('S2', 1, '09:40:00', '09:40:01', '09:44:01', 'OK'),
    step('Q1', 1, '09:50:00', '09:50:01', '09:52:05', 'OK'),
    step('Q2', 1, '10:00:00', '10:00:01', '10:02:05', 'OK'),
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
const task = (over) =>
  mapTask({
    task_id: 'T-1',
    type: 'BODY_TRANSFER',
    status: 'COMPLETED',
    body_no: 'PV5-261118-0003',
    leg: 1,
    from_station: 'ST-BF-OUT',
    to_station: 'ST-S2-N',
    agv_id: 'AGV-B01',
    assignment: { agv_id: 'AGV-B01', assigned_at: at('09:25:05') },
    updated_at: at('09:39:00'),
    ...over,
  })
const leg1 = task({})
const leg2 = task({
  task_id: 'T-2',
  leg: 2,
  from_station: 'ST-S2-N',
  to_station: 'ST-Q1-IN',
  agv_id: 'AGV-B02',
  assignment: { agv_id: 'AGV-B02', assigned_at: at('09:45:00') },
  updated_at: at('09:49:30'),
})

const kinds = (tag) => tag.rows.map((r) => r.kind)
const ids = (tag) => tag.rows.map((r) => r.stepId ?? `T${r.leg}`)

describe('vehicleTag 머리', () => {
  it('합격 차량: 차체·사양·계획·판정·시각(날짜 포함)·리드타임', () => {
    const tag = vehicleTag(done, layout, [leg1, leg2], NOW)
    expect(tag.bodyNo).toBe('PV5-261118-0003')
    expect(tag.spec).toContain('CARGO')
    expect(tag.planId).toBe('PLAN-261118-01')
    expect(tag.planSeq).toBe(3)
    expect(tag.verdict).toEqual({ text: '합격', tone: 'pass' })
    expect(tag.createdAt).toBe('11-18 09:02:10') // 날짜 포함, 연도 뺌 (디자인)
    expect(tag.finishedAt).toBe('11-18 10:48:55')
    expect(tag.leadTime).toBe('1:46:45')
    expect(tag.rework).toBe('없음')
    expect(tag.printedAt).toBe('11-18 11:00')
  })

  it('불합격이면 어느 공정인지, 재작업이면 횟수', () => {
    const ng = mapVehicle({
      body_no: 'PV5-261118-0005',
      spec: 'CARGO',
      status: 'DONE',
      registered_at: at('09:00:00'),
      completed_at: at('10:00:00'),
      steps: [
        step('S2', 1, '09:14:30', '09:14:31', '09:18:11', 'NG', 'NG01'),
        step('S2', 2, null, '09:18:12', '09:21:52', 'NG'),
      ],
    })
    const tag = vehicleTag(ng, layout, [], NOW)
    expect(tag.verdict).toEqual({ text: '불합격 (S2)', tone: 'fail' })
    expect(tag.rework).toContain('1회')
  })

  it('진행 중 차량: 출고·리드타임은 —, 판정은 진행 중', () => {
    const tag = vehicleTag(running, layout, [], NOW)
    expect(tag.verdict).toEqual({ text: '진행 중', tone: 'pending' })
    expect(tag.finishedAt).toBe('—')
    expect(tag.leadTime).toBe('—')
  })

  it('계획 연결이 없으면 —', () => {
    const tag = vehicleTag({ bodyNo: 'PV5-X', status: 'IN_PROGRESS', steps: [] }, layout, [], NOW)
    expect(tag.planId).toBe('—')
    expect(tag.planSeq).toBe('—')
  })
})

describe('vehicleTag 공정 이력', () => {
  it('IN → M1~M5 → BF → 운반 → 셀 → 운반 → Q1, Q1 뒤는 넣지 않는다', () => {
    const tag = vehicleTag(done, layout, [leg1, leg2], NOW)
    expect(ids(tag)).toEqual(['IN', 'M1', 'M2', 'M3', 'M4', 'M5', 'BF', 'T1', 'S2', 'T2', 'Q1'])
    expect(kinds(tag).filter((k) => k === 'transport')).toHaveLength(2)
  })

  it('공정 줄: 들어감·나감·머문 시간·작업·기준(초)·판정', () => {
    const tag = vehicleTag(done, layout, [leg1, leg2], NOW)
    const m1 = tag.rows.find((r) => r.stepId === 'M1')
    expect(m1).toMatchObject({ inAt: '09:02:12', outAt: '09:04:16', stay: '0:02:04' })
    // 작업/기준(초): 기준은 기준정보 구역의 사이클 시간
    expect(m1.work).toBe(`124/${layout.zoneById.M1.cycleSec}`)
    const s2 = tag.rows.find((r) => r.stepId === 'S2')
    expect(s2.result).toBe('OK')
    expect(tag.rows.find((r) => r.stepId === 'IN').result).toBe('') // 판정 없는 공정
    const bf = tag.rows.find((r) => r.stepId === 'BF')
    expect(bf).toMatchObject({ inAt: '09:20:00', outAt: '09:25:00', stay: '0:05:00' })
  })

  it('운반 줄: AGV·구간·시작(배정)·끝(완료) 시각', () => {
    const tag = vehicleTag(done, layout, [leg1, leg2], NOW)
    const [t1, t2] = tag.rows.filter((r) => r.kind === 'transport')
    expect(t1).toMatchObject({ leg: 1, agvId: 'AGV-B01', inAt: '09:25:05', outAt: '09:39:00' })
    expect(t1.stay).toBe('0:13:55')
    expect(t1.name).toBe('BF→S2')
    expect(t2.name).toBe('S2→Q1')
    expect(t2).toMatchObject({ leg: 2, agvId: 'AGV-B02', inAt: '09:45:00', outAt: '09:49:30' })
  })

  it('운반 작업이 없으면 줄은 남기고 값은 —', () => {
    const tag = vehicleTag(done, layout, [], NOW)
    const t1 = tag.rows.find((r) => r.kind === 'transport' && r.leg === 1)
    expect(t1).toMatchObject({ agvId: '—', inAt: '—', outAt: '—', stay: '—' })
  })

  it('다른 차체의 작업·키트 공급은 무시', () => {
    const other = task({ task_id: 'T-9', body_no: 'PV5-261118-0099', agv_id: 'AGV-B09' })
    const kit = task({ task_id: 'T-8', type: 'KIT_SUPPLY', agv_id: 'AGV-P01' })
    const tag = vehicleTag(done, layout, [other, kit, leg1], NOW)
    expect(tag.rows.find((r) => r.leg === 1).agvId).toBe('AGV-B01')
  })

  it('같은 구간 작업이 여럿이면 완료된 최근 것, 취소·실패는 뒤로', () => {
    const cancelled = task({
      task_id: 'T-0',
      status: 'CANCELLED',
      agv_id: 'AGV-B07',
      assignment: { agv_id: 'AGV-B07', assigned_at: at('09:26:00') },
      updated_at: at('09:30:00'),
    })
    const tag = vehicleTag(done, layout, [cancelled, leg1], NOW)
    expect(tag.rows.find((r) => r.leg === 1).agvId).toBe('AGV-B01')
    // 취소뿐이면 그것이라도 보여 주되 끝 시각은 —
    const only = vehicleTag(done, layout, [cancelled], NOW)
    expect(only.rows.find((r) => r.leg === 1)).toMatchObject({ agvId: 'AGV-B07', outAt: '—' })
  })

  it('진행 중인 운반: 끝·머문 시간은 —', () => {
    const going = task({ status: 'TO_DROPOFF', updated_at: at('09:30:00') })
    const tag = vehicleTag(done, layout, [going], NOW)
    expect(tag.rows.find((r) => r.leg === 1)).toMatchObject({
      inAt: '09:25:05',
      outAt: '—',
      stay: '—',
    })
  })

  it('leg 값이 없는 task(가짜 모드)는 출발 스테이션으로 구간을 정한다', () => {
    const noLeg = task({ leg: null })
    const tag = vehicleTag(done, layout, [noLeg], NOW)
    expect(tag.rows.find((r) => r.kind === 'transport' && r.leg === 1).agvId).toBe('AGV-B01')
  })

  it('진행 중 차량: 아직 안 간 공정은 미진행으로 남는다', () => {
    const tag = vehicleTag(running, layout, [], NOW)
    const m2 = tag.rows.find((r) => r.stepId === 'M2')
    expect(m2).toMatchObject({ inAt: '—', outAt: '—', note: '미진행' })
    expect(tag.rows.find((r) => r.stepId === 'M1').note).toBe('진행 중')
  })

  it('차량이 없거나 비었어도 죽지 않는다', () => {
    expect(vehicleTag(null, layout, [], NOW).rows).toEqual([])
    expect(vehicleTag({ bodyNo: 'A', steps: [] }, null, null, NOW).bodyNo).toBe('A')
  })
})
