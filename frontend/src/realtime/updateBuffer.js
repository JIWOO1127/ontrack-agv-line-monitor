// 실시간 값의 화면 갱신 제한 (AGENTS.md §8, decision D-053).
// 받을 때마다 다시 그리지 않고, intervalMs마다 모인 것을 한 번에 넘긴다.
// - 같은 ID는 마지막 값만 남긴다(설비 상태는 1초마다 다시 온다).
// - 지금 화면 값과 내용이 같으면 넘기지 않는다(같은 변경이 두 번 와도 갱신은 한 번).

/**
 * @param {object} options
 * @param {(batch: {channel: string, item: object}[]) => void} options.apply 한 번에 화면에 반영
 * @param {Record<string, string>} options.idField 채널 → ID 필드 이름
 * @param {number} [options.intervalMs] 갱신 간격. 기본 0.5초
 */
export function createUpdateBuffer({ apply, idField, intervalMs = 500 }) {
  const pending = new Map() // 키 → { channel, item, json }  (기다리는 값)
  const shown = new Map() // 키 → json  (화면에 있는 값)
  let timer = null

  const keyOf = (channel, item) => `${channel}|${item[idField[channel]]}`

  function push(channel, item) {
    const key = keyOf(channel, item)
    const json = JSON.stringify(item)
    if (shown.get(key) === json) {
      pending.delete(key) // 마지막 값이 화면 값과 같다: 앞서 기다리던 값도 필요 없다
      return
    }
    pending.set(key, { channel, item, json })
    if (timer === null) {
      timer = setTimeout(flush, intervalMs)
    }
  }

  function flush() {
    timer = null
    if (pending.size === 0) return
    const batch = [...pending.entries()]
    pending.clear()
    for (const [key, { json }] of batch) shown.set(key, json)
    apply(batch.map(([, { channel, item }]) => ({ channel, item })))
  }

  /** REST로 채운 목록을 "화면에 있는 값"으로 기억한다. 같은 값이 WebSocket으로 와도 다시 그리지 않는다 */
  function seed(channel, items) {
    for (const item of items) shown.set(keyOf(channel, item), JSON.stringify(item))
  }

  function stop() {
    if (timer !== null) clearTimeout(timer)
    timer = null
    pending.clear()
  }

  return { push, seed, stop }
}
