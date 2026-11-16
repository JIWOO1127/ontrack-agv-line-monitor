// 상태 표의 데이터: REST로 처음 채우고, WebSocket으로 받은 것을 ID로 찾아 덮어쓴다 (interface.md §4).
import { CHANNELS } from '@/api/realtime'

/** 채널 → 표 이름 */
const LIST_OF = {
  '/topic/equipments': 'equipments',
  '/topic/zones': 'zones',
  '/topic/vehicles': 'vehicles',
  '/topic/agvs': 'agvs',
  '/topic/alerts': 'alerts',
}

export function createBoard() {
  return { equipments: [], zones: [], vehicles: [], agvs: [], alerts: [] }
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

/** 경보 한 줄 요약(docs/api/alerts.md): 열린(해제 안 된) 경보 수, 그중 CRITICAL 수, 열린 메인 라인 정지 권고 */
export function summarizeAlerts(board) {
  const open = board.alerts.filter((a) => a.status !== 'CLEARED')
  return {
    open: open.length,
    critical: open.filter((a) => a.level === 'CRITICAL').length,
    lineStop: open.find((a) => a.type === 'LINE_STOP_RISK') ?? null,
  }
}

/**
 * 정지 권고 여유 문구. margin_s가 null인 두 경우를 margin_state로 나눈다(docs/api/alerts.md):
 * CANNOT_CLEAR = BF를 비울 수 없음(위험), NO_RISK = 메인 라인에 차가 없어 BF가 찰 일 없음(안전)
 */
export function marginText(risk) {
  switch (risk.margin_state) {
    case 'NUMBER':
      return `${risk.margin_s}초`
    case 'CANNOT_CLEAR':
      return 'BF를 비울 수 없음'
    case 'NO_RISK':
      return '만차 위험 없음'
    default:
      return '모름'
  }
}
