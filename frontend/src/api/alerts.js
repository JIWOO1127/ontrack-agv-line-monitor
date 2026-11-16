// 경보·정지 권고 API (docs/api/alerts.md). API 호출은 src/api/ 에만 둔다 (AGENTS.md §8).
import { UnauthenticatedError } from './auth'

/** 열린 것 전부 + 최근 해제. 서버에서 경보가 꺼져 있으면(404) 빈 목록 */
export async function fetchAlerts() {
  const res = await fetch('/api/recommendations')
  if (res.status === 401) throw new UnauthenticatedError()
  if (res.status === 404) return []
  if (!res.ok) throw new Error(`HTTP ${res.status} /api/recommendations`)
  const body = await res.json()
  return body.items
}
