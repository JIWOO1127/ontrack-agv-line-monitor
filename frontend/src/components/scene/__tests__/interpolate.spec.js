import { describe, it, expect } from 'vitest'
import {
  shortestTurn,
  lerpAngle,
  startTrack,
  nextTrack,
  poseAt,
  hold,
  STALE_MS,
  DEFAULT_INTERVAL_MS,
  laneShift,
  stepLane,
  LANE_EASE_SEC,
  onOneWayEdge,
} from '../interpolate'
import {
  AGV_SIZE,
  createAgvView,
  updateAgvView,
  disposeAgvView,
  LANE_GAP,
  LANE_OFFSET,
} from '../agvMesh'

const s = (x, y, theta = 0, updatedAt = 0) => ({ x, y, theta, updatedAt })

describe('각도', () => {
  it('짧은 쪽으로 돈다', () => {
    const deg = Math.PI / 180
    expect(shortestTurn(350 * deg, 10 * deg)).toBeCloseTo(20 * deg)
    expect(shortestTurn(10 * deg, 350 * deg)).toBeCloseTo(-20 * deg)
    expect(shortestTurn(0, Math.PI)).toBeCloseTo(Math.PI)
    expect(shortestTurn(1, 1)).toBe(0)
    expect(lerpAngle(350 * deg, 10 * deg, 0.5)).toBeCloseTo(360 * deg)
  })
})

describe('위치 보간', () => {
  it('처음 값은 그 자리', () => {
    const t = startTrack(s(10, 20, 1), 1000)
    expect(poseAt(t, 1000)).toMatchObject({ x: 10, y: 20, theta: 1, settled: true, stale: false })
  })

  it('두 값 사이를 간격 동안 선형으로 움직임', () => {
    let t = startTrack(s(0, 0, 0, 1), 0)
    t = nextTrack(t, s(10, 0, 0, 2), 500) // 간격 500ms
    expect(poseAt(t, 500).x).toBeCloseTo(0)
    expect(poseAt(t, 750).x).toBeCloseTo(5)
    expect(poseAt(t, 1000)).toMatchObject({ x: 10, settled: true })
    expect(poseAt(t, 1200).x).toBe(10) // 넘어가지 않음
  })

  it('움직이는 중에 새 값이 오면 지금 위치에서 이어서 감', () => {
    let t = startTrack(s(0, 0, 0, 1), 0)
    t = nextTrack(t, s(10, 0, 0, 2), 500)
    t = nextTrack(t, s(20, 0, 0, 3), 750) // 그 순간 x = 5
    expect(poseAt(t, 750).x).toBeCloseTo(5)
    expect(t.dur).toBe(250)
    expect(poseAt(t, 1000).x).toBeCloseTo(20)
  })

  it('같은 값이 두 번 오면 그대로 (track 같은 객체)', () => {
    let t = startTrack(s(0, 0), 0)
    const t1 = nextTrack(t, s(10, 0, 0, 5), 500)
    const t2 = nextTrack(t1, s(10, 0, 0, 5), 700)
    expect(t2).toBe(t1)
  })

  it('간격은 100~1000ms로 자름, 오래 쉬었으면 기본 간격', () => {
    let t = startTrack(s(0, 0, 0, 1), 0)
    t = nextTrack(t, s(1, 0, 0, 2), 20)
    expect(t.dur).toBe(100)
    t = nextTrack(t, s(2, 0, 0, 3), 1220)
    expect(t.dur).toBe(1000)
    t = nextTrack(t, s(3, 0, 0, 4), 1220 + STALE_MS + 1)
    expect(t.dur).toBe(DEFAULT_INTERVAL_MS)
  })

  it('1.5초 넘게 새 값이 없으면 마지막 값에 멈춤 (stale)', () => {
    let t = startTrack(s(0, 0, 0, 1), 0)
    t = nextTrack(t, s(10, 0, 0, 2), 500)
    expect(poseAt(t, 500 + STALE_MS).stale).toBe(false)
    const p = poseAt(t, 500 + STALE_MS + 1)
    expect(p).toMatchObject({ x: 10, stale: true, settled: true })
  })

  it('25m 넘게 뛰면 보간 없이 옮김', () => {
    let t = startTrack(s(0, 0), 0)
    t = nextTrack(t, s(100, 0, 0, 2), 500)
    expect(poseAt(t, 500).x).toBe(100)
  })

  it('통신 끊김: hold하면 지금 위치에 고정', () => {
    let t = startTrack(s(0, 0, 0, 1), 0)
    t = nextTrack(t, s(10, 0, 0, 2), 500)
    t = hold(t, 750)
    expect(poseAt(t, 750).x).toBeCloseTo(5)
    expect(poseAt(t, 2000).x).toBeCloseTo(5)
  })

  it('값이 비었거나 숫자가 아니면 0으로', () => {
    const t = startTrack({ x: NaN, y: undefined }, 0)
    expect(poseAt(t, 0)).toMatchObject({ x: 0, y: 0, theta: 0 })
    const t2 = nextTrack(null, s(3, 4), 0)
    expect(poseAt(t2, 0)).toMatchObject({ x: 3, y: 4 })
  })
})

describe('차선 (화면에서만 비켜 그리기)', () => {
  it('진행 방향 오른쪽으로 비킨다 → 마주 오는 두 대는 반대쪽', () => {
    const east = laneShift(0, 1) // 동쪽(+x)으로 가면 화면 아래(+y)
    expect(east.dx).toBeCloseTo(0)
    expect(east.dy).toBeCloseTo(1)
    const west = laneShift(Math.PI, 1)
    expect(west.dy).toBeCloseTo(-1)
  })
  it('비율은 LANE_EASE_SEC 동안 0 → 1, 넘지 않음', () => {
    expect(stepLane(0, 1, LANE_EASE_SEC / 2)).toBeCloseTo(0.5)
    expect(stepLane(0.9, 1, LANE_EASE_SEC)).toBe(1)
    expect(stepLane(0.2, 0, LANE_EASE_SEC)).toBe(0)
  })
  it('AGV 뷰: 달리면 차선으로, 서면 노드 위로 돌아온다', () => {
    const toWorld = (x, y) => ({ x, y: 0, z: y })
    const ctx = (now) => ({ now, toWorld, cargo: null, tag: { text: '', cls: '' } })
    const a = { agvId: 'AGV-B01', kind: 'BODY', comm: 'OK', x: 10, y: 5, theta: 0, updatedAt: 1 }
    const v = createAgvView(a, () => {})
    updateAgvView(v, { ...a, driving: true }, ctx(0))
    updateAgvView(v, { ...a, driving: true }, ctx(LANE_EASE_SEC * 1000))
    expect(v.y).toBeCloseTo(5 + LANE_OFFSET.BODY)
    expect(v.x).toBeCloseTo(10)
    updateAgvView(v, { ...a, driving: false }, ctx(LANE_EASE_SEC * 2000))
    expect(v.y).toBeCloseTo(5)
    disposeAgvView(v)
  })
  it('마주 오는 두 대 사이는 LANE_GAP만큼 빈다', () => {
    for (const k of ['PART', 'BODY'])
      expect(LANE_OFFSET[k] * 2 - AGV_SIZE[k].W).toBeCloseTo(LANE_GAP)
  })
})

describe('단방향 간선 위 차선 (T3-109)', () => {
  // y=5는 단방향(차선이 따로 있음), y=10은 양방향
  const segs = [
    { ax: 0, ay: 5, bx: 20, by: 5, oneWay: true },
    { ax: 0, ay: 10, bx: 20, by: 10, oneWay: false },
  ]
  it('가장 가까운 간선이 단방향이면 true', () => {
    expect(onOneWayEdge(segs, 10, 5)).toBe(true)
    expect(onOneWayEdge(segs, 10, 5.4)).toBe(true)
    expect(onOneWayEdge(segs, 10, 10)).toBe(false)
    expect(onOneWayEdge(segs, 10, 30)).toBe(false) // 간선에서 멀면 모름 → 지금처럼
    expect(onOneWayEdge([], 10, 5)).toBe(false)
    expect(onOneWayEdge(undefined, 10, 5)).toBe(false)
  })
  it('AGV 뷰: 단방향 간선 위에서는 달려도 오프셋 0, 양방향이면 지금처럼', () => {
    const toWorld = (x, y) => ({ x, y: 0, z: y })
    const ctx = (now) => ({ now, toWorld, cargo: null, tag: { text: '', cls: '' }, edgeSegs: segs })
    const a = { agvId: 'AGV-B01', kind: 'BODY', comm: 'OK', x: 10, y: 5, theta: 0, updatedAt: 1 }
    const v = createAgvView(a, () => {})
    updateAgvView(v, { ...a, driving: true }, ctx(0))
    updateAgvView(v, { ...a, driving: true }, ctx(LANE_EASE_SEC * 1000))
    expect(v.y).toBeCloseTo(5)
    expect(v.x).toBeCloseTo(10)
    const b = { ...a, agvId: 'AGV-B02', y: 10 }
    const w = createAgvView(b, () => {})
    updateAgvView(w, { ...b, driving: true }, ctx(0))
    updateAgvView(w, { ...b, driving: true }, ctx(LANE_EASE_SEC * 1000))
    expect(w.y).toBeCloseTo(10 + LANE_OFFSET.BODY)
    disposeAgvView(v)
    disposeAgvView(w)
  })
})
