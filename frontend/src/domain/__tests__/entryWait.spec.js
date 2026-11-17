import { describe, expect, it } from 'vitest'
import { ARRIVE_SLACK_MS, entryWait } from '../entryWait'

const T0 = Date.parse('2026-11-17T10:00:00+09:00')
const stations = {
  'ST-Q1-IN': { id: 'ST-Q1-IN', zoneId: 'Q1' },
  'ST-S2-N': { id: 'ST-S2-N', zoneId: 'S2' },
}
const veh = (steps = []) => ({ bodyNo: 'PV5-1', status: 'IN_PROGRESS', steps })
const step = (stepId, ...arrivals) => ({
  stepId,
  attempts: arrivals.map((at) => ({ arrivedAt: at, startedAt: null, endedAt: null })),
})
const task = (o = {}) => ({
  taskId: 'L2',
  type: 'BODY_TRANSFER',
  status: 'COMPLETED',
  bodyNo: 'PV5-1',
  toStation: 'ST-Q1-IN',
  updatedAt: T0,
  ...o,
})

describe('entryWait', () => {
  it('운반 완료인데 목적지 구역 ARRIVE가 없으면 입구 대기', () => {
    expect(entryWait(veh([step('S2', T0 - 600_000)]), { L2: task() }, stations)).toEqual({
      zoneId: 'Q1',
      taskId: 'L2',
      since: T0,
    })
  })

  it('ARRIVE가 오면 끝 (시계 차이만큼 조금 이른 ARRIVE도 도착으로 봄)', () => {
    expect(entryWait(veh([step('Q1', T0 + 5_000)]), { L2: task() }, stations)).toBeNull()
    expect(
      entryWait(veh([step('Q1', T0 - ARRIVE_SLACK_MS + 1)]), { L2: task() }, stations),
    ).toBeNull()
  })

  it('재작업으로 다시 갈 때의 옛 ARRIVE는 이번 도착이 아님', () => {
    const v = veh([step('Q1', T0 - 900_000)])
    expect(entryWait(v, { L2: task() }, stations)?.zoneId).toBe('Q1')
  })

  it('가장 최근 task가 아직 진행 중이거나 완료가 아니면 대기 아님', () => {
    const tasks = {
      L1: task({ taskId: 'L1', toStation: 'ST-S2-N', updatedAt: T0 - 600_000 }),
      L2: task({ status: 'TO_DROPOFF' }),
    }
    expect(entryWait(veh(), tasks, stations)).toBeNull()
    expect(entryWait(veh(), { L2: task({ status: 'BLOCKED' }) }, stations)).toBeNull()
  })

  it('다른 차·키트 공급 task, 모르는 스테이션, 끝난 차는 무시', () => {
    expect(entryWait(veh(), { L2: task({ bodyNo: 'PV5-2' }) }, stations)).toBeNull()
    expect(entryWait(veh(), { K: task({ type: 'KIT_SUPPLY' }) }, stations)).toBeNull()
    expect(entryWait(veh(), { L2: task({ toStation: 'ST-X' }) }, stations)).toBeNull()
    expect(entryWait({ ...veh(), status: 'DONE' }, { L2: task() }, stations)).toBeNull()
    expect(entryWait(veh(), { L2: task() }, undefined)).toBeNull()
    expect(entryWait(null, { L2: task() }, stations)).toBeNull()
  })
})
