// 설비·구역·차량·AGV 조회 API (docs/api/tracking.md). 응답은 {"items":[...],"total":n}.
import { UnauthenticatedError } from './auth'

async function getItems(url) {
  const res = await fetch(url)
  if (res.status === 401) throw new UnauthenticatedError()
  if (!res.ok) throw new Error(`HTTP ${res.status} ${url}`)
  const body = await res.json()
  return body.items
}

export const fetchEquipments = () => getItems('/api/equipments')
export const fetchZones = () => getItems('/api/zones')
export const fetchVehicles = () => getItems('/api/vehicles')
export const fetchAgvs = () => getItems('/api/agvs')
