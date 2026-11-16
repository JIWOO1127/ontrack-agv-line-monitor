// 상태 표의 데이터: REST로 처음 채우고, WebSocket으로 받은 것을 ID로 찾아 덮어쓴다 (interface.md §4).
import { CHANNELS } from '@/api/realtime'

/** 채널 → 표 이름 */
const LIST_OF = {
  '/topic/equipments': 'equipments',
  '/topic/zones': 'zones',
  '/topic/vehicles': 'vehicles',
  '/topic/agvs': 'agvs',
}

export function createBoard() {
  return { equipments: [], zones: [], vehicles: [], agvs: [] }
}

/** updateBuffer가 모아 준 변경을 한 번에 반영한다. 없는 ID(새 차량)는 뒤에 더한다 */
export function applyBatch(board, batch) {
  for (const { channel, item } of batch) {
    const name = LIST_OF[channel]
    if (!name) continue
    const idField = CHANNELS[channel]
    const list = board[name]
    const index = list.findIndex((row) => row[idField] === item[idField])
    if (index >= 0) list[index] = item
    else list.push(item)
  }
}

/** 시나리오 확인용 요약: 완료(DONE)·재공·재작업·순서 이상 대수 */
export function summarize(board) {
  const vehicles = board.vehicles
  return {
    done: vehicles.filter((v) => v.status === 'DONE').length,
    wip: vehicles.filter((v) => v.status !== 'DONE').length,
    reworked: vehicles.filter((v) => v.reworked).length,
    outOfOrder: vehicles.filter((v) => v.out_of_order).length,
  }
}
