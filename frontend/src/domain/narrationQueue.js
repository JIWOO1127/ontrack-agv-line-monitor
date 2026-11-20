// 경보 자동 낭독 FIFO 큐 (T3-70). 한 안내가 끝난 뒤 다음 안내를 재생한다.
// - 같은 경보 ID·같은 단계(level)가 대기 중이거나 재생 중이면 다시 넣지 않는다. 격상(WARNING → CRITICAL)은 새 안내다.
// - remove(id): 아직 재생하지 않은 그 경보의 안내를 뺀다 (해제된 경보).
// - cancel(): 진행 중 요청·재생과 대기 큐를 모두 취소한다 (낭독 끄기, 언어 변경).
// - 한 안내가 실패해도 다음 안내를 재생한다.
//
// fetchAudio(alert, signal) → 음성 데이터, play(audio, signal) → 재생이 끝나면 끝나는 Promise,
// isCurrent(alert) → 지금도 안내할 경보인지, onError(error), onPlayed(alert)
export function createNarrationQueue({ fetchAudio, play, isCurrent, onError, onPlayed }) {
  let waiting = []
  let current = null
  let generation = 0

  const keyOf = (alert) => `${alert.id}\u0001${alert.level}`

  function enqueue(alert) {
    const key = keyOf(alert)
    if (current?.key === key || waiting.some((entry) => entry.key === key)) return false
    waiting.push({ key, alert })
    void pump()
    return true
  }

  function remove(id) {
    waiting = waiting.filter((entry) => entry.alert.id !== id)
  }

  function cancel() {
    generation++
    waiting = []
    current?.controller.abort()
    current = null
  }

  async function pump() {
    if (current || !waiting.length) return
    const entry = waiting.shift()
    const controller = new AbortController()
    const run = generation
    current = { key: entry.key, controller }
    try {
      if (isCurrent(entry.alert)) {
        const audio = await fetchAudio(entry.alert, controller.signal)
        if (!controller.signal.aborted && isCurrent(entry.alert)) {
          await play(audio, controller.signal)
          if (!controller.signal.aborted) onPlayed?.(entry.alert)
        }
      }
    } catch (error) {
      if (!controller.signal.aborted) onError?.(error)
    } finally {
      // 취소된 차례는 새 큐를 건드리지 않는다
      if (run === generation && current?.controller === controller) {
        current = null
        void pump()
      }
    }
  }

  return {
    enqueue,
    remove,
    cancel,
    get size() {
      return waiting.length + (current ? 1 : 0)
    },
  }
}
