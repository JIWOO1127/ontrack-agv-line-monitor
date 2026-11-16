import { describe, it, expect } from 'vitest'
import {
  createBoard,
  applyBatch,
  summarize,
  summarizeAlerts,
  marginText,
} from '../realtime/statusBoard'

describe('statusBoard: 받은 값을 목록에 덮어쓴다', () => {
  it('같은 ID는 덮어쓰고, 새 차량은 목록에 더한다', () => {
    const board = createBoard()
    board.equipments = [{ equip_id: 'S1-PLC1', state: null }]
    board.vehicles = [{ body_no: 'PV5-261116-0001', status: 'IN_PROGRESS' }]

    applyBatch(board, [
      { channel: '/topic/equipments', item: { equip_id: 'S1-PLC1', state: 'RUN' } },
      { channel: '/topic/vehicles', item: { body_no: 'PV5-261116-0002', status: 'IN_PROGRESS' } },
    ])

    expect(board.equipments).toEqual([{ equip_id: 'S1-PLC1', state: 'RUN' }])
    expect(board.vehicles.map((v) => v.body_no)).toEqual(['PV5-261116-0001', 'PV5-261116-0002'])
  })

  it('완료·재공·재작업·순서 이상 대수를 센다', () => {
    const board = createBoard()
    board.vehicles = [
      { status: 'DONE', reworked: false, out_of_order: false },
      { status: 'DONE', reworked: true, out_of_order: false },
      { status: 'IN_PROGRESS', reworked: false, out_of_order: true },
    ]

    expect(summarize(board)).toEqual({ done: 2, wip: 1, reworked: 1, outOfOrder: 1 })
  })

  it('/topic/alerts로 받은 경보는 id로 덮어쓰고, 새 경보는 더한다', () => {
    const board = createBoard()
    board.alerts = [{ id: 1, type: 'EQUIP_FAULT', status: 'OPEN' }]

    applyBatch(board, [
      { channel: '/topic/alerts', item: { id: 1, type: 'EQUIP_FAULT', status: 'CLEARED' } },
      { channel: '/topic/alerts', item: { id: 2, type: 'LINE_STOP_RISK', status: 'OPEN' } },
    ])

    expect(board.alerts.map((a) => [a.id, a.status])).toEqual([
      [1, 'CLEARED'],
      [2, 'OPEN'],
    ])
  })

  it('경보 요약: 해제된 것은 빼고 세고, 열린 정지 권고를 고른다', () => {
    const board = createBoard()
    const risk = {
      id: 1,
      type: 'LINE_STOP_RISK',
      level: 'CRITICAL',
      status: 'OPEN',
      margin_s: -36,
      causes: [{ code: 'BODY_AGV_SHORTAGE', message: '쉬는 차체 AGV 없음' }],
    }
    board.alerts = [
      risk,
      { id: 2, type: 'EQUIP_FAULT', level: 'CRITICAL', status: 'ACKED', causes: [] },
      { id: 3, type: 'COMM_LOST', level: 'WARNING', status: 'CLEARED', causes: [] },
    ]

    expect(summarizeAlerts(board)).toEqual({ open: 2, critical: 2, lineStop: risk })
  })
})

describe('statusBoard: 정지 권고 여유 문구 (margin_state, docs/api/alerts.md)', () => {
  it('숫자면 초로 보인다', () => {
    expect(marginText({ margin_s: -36, margin_state: 'NUMBER' })).toBe('-36초')
  })

  it('margin_s가 null이어도 비울 수 없음(위험)과 만차 위험 없음(안전)을 다르게 보인다', () => {
    expect(marginText({ margin_s: null, margin_state: 'CANNOT_CLEAR' })).toBe('BF를 비울 수 없음')
    expect(marginText({ margin_s: null, margin_state: 'NO_RISK' })).toBe('만차 위험 없음')
  })

  it('margin_state를 모르면 지어내지 않고 "모름"으로 보인다', () => {
    expect(marginText({ margin_s: null })).toBe('모름')
  })
})
