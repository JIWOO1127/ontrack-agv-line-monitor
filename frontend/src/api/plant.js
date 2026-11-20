// 관제 조회 (interface.md §4). 처음 화면을 채울 때 쓰고, 그 뒤 변화는 realtime.js 로 받는다.
// 목록 응답은 {items, total}. 모든 함수는 정규화 모양(mappers.js) 배열을 돌려준다.
// fake: 가짜 발생기(fake/generator.js)의 지금 상태.
import { apiMode } from './mode'
import { ApiError, itemsOf, request, requestBlob } from './http'
import {
  mapAgv,
  mapAlert,
  mapEquipment,
  mapKitStock,
  mapTask,
  mapVehicle,
  mapZone,
} from './mappers'
import { fakeCurrentUser } from './auth'
import { getFakeGenerator } from './fake/runtime'

const isServer = () => apiMode() === 'server'

async function fakeList(key) {
  // 진행(tick)은 realtime.js 가 한다. 여기서 진행시키면 실시간 메시지를 가로채게 된다.
  return (await getFakeGenerator()).snapshot()[key]
}

async function serverList(url, mapper, query) {
  const body = await request('GET', url, { query })
  return itemsOf(body).map(mapper).filter(Boolean)
}

export async function fetchAgvs() {
  return isServer() ? serverList('/api/agvs', mapAgv) : fakeList('agvs')
}

export async function fetchEquipments() {
  return isServer() ? serverList('/api/equipments', mapEquipment) : fakeList('equipments')
}

export async function fetchZones() {
  return isServer() ? serverList('/api/zones', mapZone) : fakeList('zones')
}

// 셀 키트 재고 GET /api/kit-stocks (서버 T3-64). 서버에 아직 없으면 404 → 화면은 '서버 데이터 없음'
export async function fetchKitStocks() {
  return isServer() ? serverList('/api/kit-stocks', mapKitStock) : fakeList('kitStocks')
}

export async function fetchVehicles() {
  return isServer() ? serverList('/api/vehicles', mapVehicle) : fakeList('vehicles')
}

/** 차량 하나(공정 이력 포함). 없으면 ApiError 404. */
export async function fetchVehicle(bodyNo) {
  if (isServer())
    return mapVehicle(await request('GET', `/api/vehicles/${encodeURIComponent(bodyNo)}`))
  const v = (await fakeList('vehicles')).find((x) => x.bodyNo === bodyNo)
  if (!v)
    throw new ApiError({
      status: 404,
      code: 'NOT_FOUND',
      message: `차량 ${bodyNo}을(를) 찾을 수 없습니다.`,
    })
  return v
}

/** @param {{status?: string, agvId?: string}} [filter] */
export async function fetchTasks(filter = {}) {
  if (isServer())
    return serverList('/api/tasks', mapTask, { status: filter.status, agv_id: filter.agvId })
  return (await fakeList('tasks')).filter(
    (t) =>
      (!filter.status || t.status === filter.status) && (!filter.agvId || t.agvId === filter.agvId),
  )
}

// 정지 권고 목록 (LINE_STOP_RISK, INSPECTION_IDLE). 해제된 것은 뺀다.
export async function fetchRecommendations() {
  if (isServer()) return serverList('/api/recommendations', mapAlert)
  return (await fakeList('alerts')).filter(
    (a) => (a.kind === 'LINE_STOP_RISK' || a.kind === 'INSPECTION_IDLE') && a.state !== 'CLEARED',
  )
}

export async function requestAlertAudio(id, language, { signal } = {}) {
  if (!isServer()) return null
  const query = new URLSearchParams({ language })
  const { blob } = await requestBlob(
    `/api/recommendations/${encodeURIComponent(id)}/briefings/audio?${query}`,
    { signal },
  )
  return blob.size ? blob : null
}

/**
 * 권고 확인. POST /api/recommendations/{id}/acknowledgements
 * 돌려주는 값: 확인된 Alert. 서버가 본문 없이(204) 답하면 null (추정: 서버 응답 모양 미정).
 */
export async function ackRecommendation(id) {
  if (isServer()) {
    const body = await request(
      'POST',
      `/api/recommendations/${encodeURIComponent(id)}/acknowledgements`,
    )
    return body && typeof body === 'object' ? mapAlert(body) : null
  }
  const gen = await getFakeGenerator()
  const a = gen.ack(id, fakeCurrentUser()?.name ?? null)
  if (!a)
    throw new ApiError({
      status: 404,
      code: 'NOT_FOUND',
      message: `권고 ${id}을(를) 찾을 수 없습니다.`,
    })
  return a
}
