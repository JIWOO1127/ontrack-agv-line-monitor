// 이력 화면 조회 (화면 설계서 §4). 차량·설비 목록은 plant.js 것을 그대로 쓴다.
// 기간 조회는 서버 API가 생기면(11/18) 여기에 붙인다.
import { apiMode } from './mode'
import { itemsOf, request } from './http'
import { mapAlert } from './mappers'
import { getFakeGenerator } from './fake/runtime'

/**
 * 경보·권고 이력: 열린 것 전부 + 최근 해제 50건 (docs/api/alerts.md). 정지 권고와 기본 경보를 모두 담는다.
 * fake: 발생기의 지금 경보 + 관제 목록에서 지운 해제 경보.
 */
export async function fetchAlertHistory() {
  if (apiMode() === 'server') {
    const body = await request('GET', '/api/recommendations')
    return itemsOf(body).map(mapAlert).filter(Boolean)
  }
  return (await getFakeGenerator()).alertHistory()
}
