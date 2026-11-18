// 실시간 변화 받기 (interface.md §4 WebSocket)
// server: STOMP over WebSocket `/ws`(지금 화면 주소 기준 ws/wss), 토픽 6개 구독, 끊기면 다시 연결.
// fake  : 가짜 발생기를 0.1초마다 진행시켜 같은 모양의 메시지를 낸다.
// 받은 값은 정규화 모양으로 onMessage(kind, item)에 넘긴다. 화면 갱신 빈도 제한은 받는 쪽(plant 스토어)이 한다.
import { Client } from '@stomp/stompjs'
import { apiMode } from './mode'
import { currentCsrf } from './http'
import {
  mapAgv,
  mapAlert,
  mapEquipment,
  mapKitStock,
  mapTask,
  mapVehicle,
  mapZone,
} from './mappers'
import { getFakeGenerator } from './fake/runtime'

// 토픽 → kind, 매퍼
export const TOPICS = {
  '/topic/agvs': ['agv', mapAgv],
  '/topic/equipments': ['equipment', mapEquipment],
  '/topic/zones': ['zone', mapZone],
  '/topic/tasks': ['task', mapTask],
  '/topic/vehicles': ['vehicle', mapVehicle],
  '/topic/alerts': ['alert', mapAlert],
  // 셀 키트 재고 (제안 토픽, 서버 미구현 → 온트랙/BE요청_셀키트재고.md). 서버가 안 보내면 아무것도 안 옴
  '/topic/kit-stocks': ['kitStock', mapKitStock],
}

export const FAKE_TICK_MS = 100
const RECONNECT_MS = 3000

export function wsUrl(loc = globalThis.location) {
  const proto = loc?.protocol === 'https:' ? 'wss:' : 'ws:'
  return `${proto}//${loc?.host ?? 'localhost'}/ws`
}

// STOMP 본문 하나 → 정규화 항목 배열 (본문이 배열로 와도 받는다)
export function parseFrame(destination, bodyText) {
  const entry = TOPICS[destination]
  if (!entry) return []
  const [kind, mapper] = entry
  let data
  try {
    data = JSON.parse(bodyText)
  } catch {
    return []
  }
  const list = Array.isArray(data) ? data : Array.isArray(data?.items) ? data.items : [data]
  return list
    .map(mapper)
    .filter(Boolean)
    .map((item) => ({ kind, item }))
}

function connectServer({ onMessage, onStatus }) {
  const client = new Client({
    brokerURL: wsUrl(),
    reconnectDelay: RECONNECT_MS,
    // 서버가 하트비트를 설정하지 않았다(T3-8). 끊김은 WebSocket 닫힘으로 안다
    heartbeatIncoming: 0,
    heartbeatOutgoing: 0,
    beforeConnect: (c) => {
      onStatus('connecting')
      // 문서상 연결 조건은 세션 쿠키뿐(tracking.md). CONNECT에 CSRF가 필요할 수도 있어 붙여 둔다(통합 시험에서 확인)
      const { headerName, token } = currentCsrf()
      c.connectHeaders = token ? { [headerName]: token } : {}
    },
    onConnect: () => {
      onStatus('open')
      for (const destination of Object.keys(TOPICS)) {
        client.subscribe(destination, (frame) => {
          for (const { kind, item } of parseFrame(destination, frame.body)) onMessage(kind, item)
        })
      }
    },
    onWebSocketClose: () => onStatus('closed'),
    onStompError: () => onStatus('closed'),
  })
  client.activate()
  return () => {
    client.deactivate()
    onStatus('closed')
  }
}

function connectFake({ onMessage, onStatus }) {
  let timer = null
  let stopped = false
  onStatus('connecting')
  getFakeGenerator()
    .then((gen) => {
      if (stopped) return
      onStatus('fake')
      timer = setInterval(() => {
        for (const { kind, item } of gen.tick(Date.now())) onMessage(kind, item)
      }, FAKE_TICK_MS)
    })
    .catch(() => {
      if (!stopped) onStatus('closed')
    })
  return () => {
    stopped = true
    if (timer) clearInterval(timer)
    timer = null
    onStatus('closed')
  }
}

/**
 * 실시간 연결을 연다.
 * @param {{ onMessage: (kind: 'agv'|'equipment'|'zone'|'task'|'vehicle'|'alert', item: object) => void,
 *           onStatus?: (status: 'connecting'|'open'|'closed'|'fake') => void }} handlers
 * @returns {() => void} disconnect
 */
export function connectRealtime({ onMessage, onStatus = () => {} } = {}) {
  const handlers = { onMessage: onMessage ?? (() => {}), onStatus }
  return apiMode() === 'server' ? connectServer(handlers) : connectFake(handlers)
}
