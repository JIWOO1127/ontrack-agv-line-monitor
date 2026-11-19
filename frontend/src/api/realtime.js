// 실시간 변화 받기 (interface.md §4 WebSocket)
// server: STOMP over WebSocket `/ws`(지금 화면 주소 기준 ws/wss), 토픽 6개 구독, 끊기면 다시 연결.
// fake  : 가짜 발생기를 0.1초마다 진행시켜 같은 모양의 메시지를 낸다.
// 받은 값은 정규화 모양으로 onMessage(kind, item)에 넘긴다. 화면 갱신 빈도 제한은 받는 쪽(plant 스토어)이 한다.
// 기준정보 변경 알림(/topic/master-data, T3-24)은 실시간 값이 아니라서 onMasterData({version, appliedAt})로 따로 넘긴다.
// 같은 STOMP 연결에서 구독한다(연결을 하나 더 열지 않음). fake 모드에는 이 알림이 없다.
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
  // 셀 키트 재고 (서버 T3-64). 서버가 아직 안 보내면 아무것도 안 옴
  '/topic/kit-stocks': ['kitStock', mapKitStock],
}

// 기준정보 새 버전 적용 알림 {"version","applied_at"} (interface.md §4, master-data-admin.md)
export const MASTER_DATA_TOPIC = '/topic/master-data'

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

// 기준정보 알림 본문 → {version, appliedAt}. 버전이 0 이상 정수가 아니면 버린다(null)
export function parseMasterDataFrame(bodyText) {
  let data
  try {
    data = JSON.parse(bodyText)
  } catch {
    return null
  }
  const version = data?.version
  if (!Number.isInteger(version) || version < 0) return null
  return { version, appliedAt: data.applied_at ?? null }
}

function connectServer({ onMessage, onStatus, onMasterData }) {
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
      client.subscribe(MASTER_DATA_TOPIC, (frame) => {
        const m = parseMasterDataFrame(frame.body)
        if (m) onMasterData(m)
      })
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
 *           onStatus?: (status: 'connecting'|'open'|'closed'|'fake') => void,
 *           onMasterData?: (m: {version: number, appliedAt: string|null}) => void }} handlers
 * @returns {() => void} disconnect
 */
export function connectRealtime({ onMessage, onStatus = () => {}, onMasterData = () => {} } = {}) {
  const handlers = { onMessage: onMessage ?? (() => {}), onStatus, onMasterData }
  return apiMode() === 'server' ? connectServer(handlers) : connectFake(handlers)
}
