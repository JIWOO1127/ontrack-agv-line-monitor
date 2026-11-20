import { describe, expect, it } from 'vitest'
import { assignText, filterTasks, sortTasks, taskCsv, taskSummary } from '../taskHistory'

const task = (o) => ({
  taskId: 'T1',
  type: 'BODY_TRANSFER',
  status: 'TO_DROPOFF',
  bodyNo: 'PV5-261117-0003',
  fromStation: 'ST-BF-OUT',
  toStation: 'ST-S2-N',
  agvId: 'AGV-B01',
  leg: 1,
  updatedAt: 100,
  assignment: { agvId: 'AGV-B01', reason: 'NEAREST' },
  ...o,
})
const list = [
  task({ taskId: 'A', updatedAt: 100 }),
  task({ taskId: 'B', status: 'COMPLETED', updatedAt: 300 }),
  task({ taskId: 'C', status: 'BLOCKED', blockCause: '셀 고장', updatedAt: 200 }),
  task({
    taskId: 'D',
    type: 'KIT_SUPPLY',
    bodyNo: null,
    agvId: 'AGV-P01',
    updatedAt: 50,
    assignment: { agvId: 'AGV-P01', prevAgvId: 'AGV-P02', reason: 'REASSIGN_AGV_LOST' },
  }),
]

describe('taskHistory', () => {
  it('최근 갱신 순', () => {
    expect(sortTasks(list).map((t) => t.taskId)).toEqual(['B', 'C', 'A', 'D'])
  })
  it('상태 묶음·종류·찾기', () => {
    expect(filterTasks(list, { group: 'open' }).map((t) => t.taskId)).toEqual(['A', 'C', 'D'])
    expect(filterTasks(list, { group: 'done' }).map((t) => t.taskId)).toEqual(['B'])
    expect(filterTasks(list, { group: 'blocked' }).map((t) => t.taskId)).toEqual(['C'])
    expect(filterTasks(list, { type: 'KIT_SUPPLY' }).map((t) => t.taskId)).toEqual(['D'])
    expect(filterTasks(list, { text: 'p01' }).map((t) => t.taskId)).toEqual(['D'])
  })
  it('요약: 전체·진행 중·완료·막힘·재배정', () => {
    expect(taskSummary(list)).toEqual({ total: 4, open: 3, done: 1, blocked: 1, reassigned: 1 })
  })
  it('배정 이유 (재배정이면 이전 AGV)', () => {
    expect(assignText(list[0])).toBe('가장 가까움')
    expect(assignText(list[3])).toBe('통신 끊김 재배정 (AGV-P02 → AGV-P01)')
    expect(assignText({})).toBe('')
    // T3-77 진행 없음 재배정
    expect(
      assignText({
        assignment: { agvId: 'AGV-B02', prevAgvId: 'AGV-B01', reason: 'REASSIGN_AGV_STALLED' },
      }),
    ).toBe('진행 없음 재배정 (AGV-B01 → AGV-B02)')
  })
  it('CSV: 머리글 11칸, 구간·막힘 이유', () => {
    const lines = taskCsv([list[2]]).replace(/^﻿/, '').trim().split('\r\n')
    expect(lines[0].split(',')).toHaveLength(11)
    expect(lines[1]).toContain('BF → 셀')
    expect(lines[1]).toContain('셀 고장')
  })
})
