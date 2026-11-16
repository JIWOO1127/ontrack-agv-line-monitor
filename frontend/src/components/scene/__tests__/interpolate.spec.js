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
} from '../interpolate'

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
