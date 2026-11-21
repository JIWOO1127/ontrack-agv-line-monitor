// 주기 조회 (T3-101): 붙을 때 한 번, 그 뒤 intervalMs 마다. 앞 요청이 끝나지 않았으면 그 회차는 건너뛴다.
// 실시간 값의 화면 갱신 빈도 제한(AGENTS.md §8): 호출하는 쪽이 10초 이상을 준다. 떼면 멈춘다
import { onBeforeUnmount, onMounted } from 'vue'

export function usePolling(load, intervalMs) {
  let busy = false
  let timer = null
  let alive = true
  async function run() {
    if (busy || !alive) return
    busy = true
    try {
      await load()
    } finally {
      busy = false
    }
  }
  onMounted(() => {
    run()
    timer = setInterval(run, intervalMs)
  })
  onBeforeUnmount(() => {
    alive = false
    clearInterval(timer)
  })
  return { alive: () => alive }
}
