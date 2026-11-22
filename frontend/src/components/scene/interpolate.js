// AGV 위치 보간 (순수 함수, three 없이 시험 가능).
// 서버는 AGV마다 초당 2번(약 500ms)까지만 위치를 보낸다 (interface.md §4). 화면은 그 사이를 매 프레임 선형 보간한다.
// - 새 값이 오면: 지금 그리고 있는 위치 → 새 값으로, 직전 두 값 사이 간격(100~1000ms, 처음은 500ms) 동안 움직인다
// - 각도는 짧은 쪽으로 돈다 (350° → 10°는 +20°)
// - 1.5초 넘게 새 값이 없으면 마지막 값에 멈춘다 (stale = true)
// - 25m 넘게 뛰면 보간 없이 옮긴다 (다시 연결·처음 위치)
// - 통신 끊김이면 hold()로 지금 위치에 고정한다
//
// track = { from:{x,y,theta}, to:{x,y,theta}, t0, dur, lastAt, key }  (now·t0·lastAt = ms)

export const DEFAULT_INTERVAL_MS = 500
export const MIN_INTERVAL_MS = 100
export const MAX_INTERVAL_MS = 1000
export const STALE_MS = 1500
export const SNAP_M = 25

const TAU = Math.PI * 2

// a → b 로 가는 가장 짧은 회전량 (-π, π]
export function shortestTurn(a, b) {
  let d = (b - a) % TAU
  if (d > Math.PI) d -= TAU
  if (d <= -Math.PI) d += TAU
  return d
}

export function lerpAngle(a, b, t) {
  return a + shortestTurn(a, b) * t
}

const finite = (v, d = 0) => (Number.isFinite(v) ? v : d)
const poseOf = (s) => ({ x: finite(s?.x), y: finite(s?.y), theta: finite(s?.theta) })

// 같은 값이 두 번 오면 새로 움직이지 않게 비교하는 키
export function sampleKey(s) {
  return `${s?.x}|${s?.y}|${s?.theta}|${s?.updatedAt ?? ''}`
}

export function startTrack(sample, now) {
  const p = poseOf(sample)
  return { from: p, to: p, t0: now, dur: 0, lastAt: now, key: sampleKey(sample) }
}

// track의 now 시점 위치
export function poseAt(track, now) {
  const { from, to, t0, dur } = track
  const t = dur > 0 ? Math.min(1, Math.max(0, (now - t0) / dur)) : 1
  return {
    x: from.x + (to.x - from.x) * t,
    y: from.y + (to.y - from.y) * t,
    theta: lerpAngle(from.theta, to.theta, t),
    settled: t >= 1,
    stale: now - track.lastAt > STALE_MS,
  }
}

// 새 값을 받았을 때 다음 track. 같은 값이면 track을 그대로 돌려준다
export function nextTrack(track, sample, now) {
  if (!track) return startTrack(sample, now)
  const key = sampleKey(sample)
  if (key === track.key) return track
  const to = poseOf(sample)
  const cur = poseAt(track, now)
  const gap = now - track.lastAt
  // 오래 쉬었다 온 값(멈춘 뒤)은 기본 간격으로
  const dur =
    gap > STALE_MS
      ? DEFAULT_INTERVAL_MS
      : Math.min(MAX_INTERVAL_MS, Math.max(MIN_INTERVAL_MS, gap || DEFAULT_INTERVAL_MS))
  if (Math.hypot(to.x - cur.x, to.y - cur.y) > SNAP_M) {
    return { from: to, to, t0: now, dur: 0, lastAt: now, key }
  }
  return { from: { x: cur.x, y: cur.y, theta: cur.theta }, to, t0: now, dur, lastAt: now, key }
}

// 지금 위치에 고정 (통신 끊김). key는 그대로 두어 끊긴 동안 온 같은 값으로 움직이지 않게 한다
export function hold(track, now) {
  const p = poseAt(track, now)
  const at = { x: p.x, y: p.y, theta: p.theta }
  return { ...track, from: at, to: at, t0: now, dur: 0 }
}

// ---- 차선 (화면에서만). 같은 통로를 오가는 AGV가 겹쳐 보이지 않게, 달리는 동안 진행 방향 오른쪽으로 비켜 그린다.
// 기준정보 경로·FMS 좌표는 그대로다. 서 있을 때(도킹·충전·대기)는 노드 위로 돌아온다.
// 화면 좌표: 레이아웃 y가 아래쪽(월드 z)이라, 위에서 볼 때 진행 방향 (cosθ, sinθ)의 오른쪽 = (-sinθ, cosθ)
export const LANE_EASE_SEC = 0.6 // 비켜 서기·돌아오기에 걸리는 시간

export function laneShift(theta, dist) {
  return { dx: -Math.sin(theta) * dist, dy: Math.cos(theta) * dist }
}

// 차선 비율 w(0 = 노드 위, 1 = 차선)를 target 쪽으로 dtSec만큼 옮긴다
export function stepLane(w, target, dtSec) {
  const step = Math.max(0, dtSec) / LANE_EASE_SEC
  return target > w ? Math.min(target, w + step) : Math.max(target, w - step)
}

// 단방향 간선 위인지 (T3-109). 단방향 지도는 차선이 따로 있어 비켜 그리지 않는다.
// segs = [{ ax, ay, bx, by, oneWay }] (레이아웃 좌표). 가장 가까운 간선이 tol(m) 안에 있고 단방향이면 true.
// 노드처럼 거리가 같으면 단방향을 앞세운다. 간선에서 멀면 false(지금처럼 비켜 그림)
export const ONE_WAY_TOL_M = 1

export function onOneWayEdge(segs, x, y, tol = ONE_WAY_TOL_M) {
  if (!segs?.length) return false
  let best = Infinity
  let oneWay = false
  for (const g of segs) {
    const dx = g.bx - g.ax
    const dy = g.by - g.ay
    const len2 = dx * dx + dy * dy
    const t = len2 > 0 ? Math.min(1, Math.max(0, ((x - g.ax) * dx + (y - g.ay) * dy) / len2)) : 0
    const d = Math.hypot(x - (g.ax + dx * t), y - (g.ay + dy * t))
    if (d < best - 1e-6 || (Math.abs(d - best) <= 1e-6 && g.oneWay)) {
      best = d
      oneWay = !!g.oneWay
    }
  }
  return best <= tol && oneWay
}
