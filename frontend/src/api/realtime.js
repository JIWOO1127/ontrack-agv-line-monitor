// WebSocket(STOMP) 연결 (interface.md §4, docs/api/tracking.md).
// 로그인 세션 쿠키가 같은 출처의 /ws 연결에 자동으로 붙는다. 개발 중에는 Vite가 /ws를 백엔드로 넘긴다.
import { Client } from '@stomp/stompjs'

/** 채널 → 그 메시지의 ID 필드. 받은 값을 목록에서 찾아 덮어쓸 때 쓴다 */
export const CHANNELS = {
  '/topic/equipments': 'equip_id',
  '/topic/zones': 'zone_id',
  '/topic/vehicles': 'body_no',
  '/topic/agvs': 'agv_id',
  '/topic/alerts': 'id', // docs/api/alerts.md
}

/**
 * 연결하고 CHANNELS의 채널을 모두 구독한다. 끊기면 5초 뒤 다시 연결한다.
 * @param {object} handlers
 * @param {(channel: string, item: object) => void} handlers.onMessage 메시지 하나(JSON)
 * @param {() => void} handlers.onConnect 연결될 때마다(다시 연결 포함). 끊긴 동안 놓친 값은 REST로 다시 받는다
 * @param {(status: string) => void} handlers.onStatus 'connected' | 'disconnected' | 'error'
 * @param {(url: string) => object} [createClient] 테스트에서 가짜 클라이언트를 넣는다
 * @returns {() => void} 연결 끊기
 */
export function connectRealtime({ onMessage, onConnect, onStatus }, createClient = defaultClient) {
  const scheme = window.location.protocol === 'https:' ? 'wss' : 'ws'
  const client = createClient(`${scheme}://${window.location.host}/ws`)
  client.onConnect = () => {
    onStatus('connected')
    for (const channel of Object.keys(CHANNELS)) {
      client.subscribe(channel, (frame) => onMessage(channel, JSON.parse(frame.body)))
    }
    onConnect()
  }
  client.onWebSocketClose = () => onStatus('disconnected')
  client.onStompError = () => onStatus('error')
  client.activate()
  return () => client.deactivate()
}

function defaultClient(brokerURL) {
  // 서버가 하트비트를 설정하지 않았으므로 끈다. 끊김은 WebSocket 닫힘으로 안다
  return new Client({ brokerURL, reconnectDelay: 5000, heartbeatIncoming: 0, heartbeatOutgoing: 0 })
}
