import { describe, it, expect } from 'vitest'
import { createBoard, applyBatch, summarize } from '../realtime/statusBoard'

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
})
