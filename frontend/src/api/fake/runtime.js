// 가짜 모드에서 앱 전체가 함께 쓰는 발생기 하나 (plant.js 조회와 realtime.js 메시지가 같은 상태를 본다)
import { fetchMasterSheets } from '../masterData'
import { createGenerator } from './generator'

let generator = null
let pending = null

export function getFakeGenerator() {
  if (generator) return Promise.resolve(generator)
  if (!pending) {
    pending = fetchMasterSheets()
      .then((sheets) => {
        generator = createGenerator(sheets)
        return generator
      })
      .finally(() => {
        pending = null
      })
  }
  return pending
}

// 이미 만들어졌으면 돌려주고, 아니면 null (만들지 않는다)
export function peekFakeGenerator() {
  return generator
}

// 테스트용
export function resetFakeGenerator(gen = null) {
  generator = gen
  pending = null
}
