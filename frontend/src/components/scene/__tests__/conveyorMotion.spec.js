import { describe, it, expect } from 'vitest'
import * as THREE from 'three'
import { buildLayout } from '@/domain/master/adapter'
import { loadGithubSheets } from '@/domain/master/__tests__/loadMaster'
import { createSceneLayout } from '../sceneLayout'
import { buildFactory } from '../buildFactory'
import {
  CONVEYOR_SPEED,
  RAMP_SEC,
  SLAT_GAP,
  advanceConveyors,
  conveyorDrivers,
  conveyorPick,
  conveyorTargets,
  deviceFactor,
  rampSpeeds,
  tintOf,
  driverText,
  ARROW_GAP,
  ARROW_OPACITY,
} from '../conveyorMotion'
import { COLORS } from '../colors'

const S = createSceneLayout(buildLayout(loadGithubSheets()))
const runZones = S.runs.flatMap((r) => r.items.map((e) => e.id))
const Q = S.INSPECTION_FLOW.filter((id) => runZones.includes(id))
const MAIN = S.MAIN_FLOW.filter((id) => runZones.includes(id))

describe('컨베이어 움직임 (T3-59)', () => {
  it('검사 라인 컨베이어 구역은 Q-CV1이 움직인다, 메인 라인은 설비 없음', () => {
    const d = conveyorDrivers(S)
    expect(Q.length).toBeGreaterThan(0)
    for (const id of Q) expect(d.get(id)).toEqual(['Q-CV1'])
    for (const id of MAIN) expect(d.has(id)).toBe(false)
  })

  it('설비 속도: RUN만 흐르고, 주파수가 오면 60Hz 기준 비율', () => {
    expect(deviceFactor({ state: 'RUN' })).toBe(1)
    expect(deviceFactor({ state: 'RUN', values: { output_hz: 30 } })).toBe(0.5)
    expect(deviceFactor({ state: 'RUN', values: { output_hz: 200 } })).toBe(1.5)
    expect(deviceFactor({ state: 'RUN', values: { output_hz: null } })).toBe(1) // 값 모름
    expect(deviceFactor({ state: 'RUN', comm: 'LOST' })).toBe(0)
    for (const state of ['STOP', 'DOWN', 'UNKNOWN', undefined])
      expect(deviceFactor({ state })).toBe(0)
    expect(deviceFactor(null)).toBe(0)
  })

  it('목표 속도: 검사 라인은 Q-CV1, 메인 라인은 라인 상태', () => {
    const zones = Object.fromEntries(
      MAIN.map((id, i) => [id, { state: ['BLOCKED', 'RUN', 'IDLE'][i] ?? 'RUN' }]),
    )
    const run = conveyorTargets(S, { 'Q-CV1': { state: 'RUN' } }, zones)
    for (const id of Q) expect(run.get(id)).toBe(1)
    expect(run.get(MAIN[0])).toBe(0) // 막힘
    expect(run.get(MAIN[1])).toBe(1)
    expect(run.get(MAIN[2])).toBe(0) // 대기(IDLE)도 멈춘 것으로 보인다
    // 검사 라인은 구역 라인 상태가 RUN이어도 Q-CV1이 서면 선다
    const qZones = Object.fromEntries(Q.map((id) => [id, { state: 'RUN' }]))
    const stop = conveyorTargets(S, { 'Q-CV1': { state: 'STOP' } }, qZones)
    for (const id of Q) expect(stop.get(id)).toBe(0)
    // 아무것도 안 받았으면 모두 멈춤
    for (const v of conveyorTargets(S, {}, {}).values()) expect(v).toBe(0)
  })

  it('가감속: RAMP_SEC 동안 0 → 1, 다시 0', () => {
    const sp = new Map()
    const t = new Map([['Q1', 1]])
    rampSpeeds(sp, t, RAMP_SEC / 2)
    expect(sp.get('Q1')).toBeCloseTo(0.5)
    rampSpeeds(sp, t, RAMP_SEC)
    expect(sp.get('Q1')).toBe(1)
    rampSpeeds(sp, new Map([['Q1', 0]]), RAMP_SEC / 4)
    expect(sp.get('Q1')).toBeCloseTo(0.75)
  })

  it('슬랫: 구역마다 따로, 흐를 때만 움직이고 구역 밖으로 나가지 않는다', () => {
    const conv = buildFactory(S).userData.conveyors
    expect(conv.map((c) => c.zoneId).sort()).toEqual([...runZones].sort())
    const q = conv.find((c) => c.zoneId === Q[0])
    const m = conv.find((c) => c.zoneId === MAIN[0])
    const speeds = new Map([
      [q.zoneId, 1],
      [m.zoneId, 0],
    ])
    const mx = m.obj.position.x
    for (let i = 0; i < 50; i++) advanceConveyors(conv, speeds, 0.1)
    expect(m.obj.position.x).toBe(mx) // 멈춘 구역은 그대로
    const shift = (q.obj.position.x - q.baseX) * q.dir
    expect(shift).toBeGreaterThanOrEqual(0)
    expect(shift).toBeLessThan(SLAT_GAP + 1e-9)
    expect(q.phase).toBeCloseTo((50 * 0.1 * CONVEYOR_SPEED) % SLAT_GAP)
  })

  it('윗면 색: 흐르면 옅은 회색, 멈추면 흰색, 가감속 중에는 그 사이', () => {
    const conv = buildFactory(S).userData.conveyors
    const q = conv.find((c) => c.zoneId === Q[0])
    const hex = () => '#' + q.top.mat.color.getHexString().toUpperCase()
    advanceConveyors(conv, new Map([[q.zoneId, 1]]), 0.1)
    expect(hex()).toBe(COLORS.conveyorRun)
    advanceConveyors(conv, new Map([[q.zoneId, 0]]), 0.1)
    expect(hex()).toBe(COLORS.equipment)
    advanceConveyors(conv, new Map([[q.zoneId, 0.5]]), 0.1)
    expect([COLORS.equipment, COLORS.conveyorRun]).not.toContain(hex())
    // 구역마다 재질이 따로라 다른 구역 색은 그대로
    const other = conv.find((c) => c.zoneId === MAIN[0])
    expect(other.top.mat).not.toBe(q.top.mat)
    expect(tintOf(1.5)).toBe(1)
  })

  it('흐름 화살표: 흐르면 흰색·진하게 움직이고, 멈추면 연하게 서고, 구역 밖으로 안 나감', () => {
    const conv = buildFactory(S).userData.conveyors
    const q = conv.find((c) => c.zoneId === Q[0])
    expect(q.arrows).toBeTruthy()
    advanceConveyors(conv, new Map([[q.zoneId, 1]]), 0.1)
    expect('#' + q.arrows.mat.color.getHexString().toUpperCase()).toBe(COLORS.flowArrowRun)
    expect(q.arrows.mat.opacity).toBe(ARROW_OPACITY[1])
    for (let i = 0; i < 80; i++) advanceConveyors(conv, new Map([[q.zoneId, 1]]), 0.1)
    const shift = (q.arrows.obj.position.x - q.arrows.baseX) * q.dir
    expect(shift).toBeGreaterThanOrEqual(0)
    expect(shift).toBeLessThan(ARROW_GAP + 1e-9)
    const x = q.arrows.obj.position.x
    advanceConveyors(conv, new Map([[q.zoneId, 0]]), 0.1)
    expect(q.arrows.obj.position.x).toBe(x)
    expect(q.arrows.mat.opacity).toBe(ARROW_OPACITY[0])
  })

  it('상태 표지: Q-CV1 하나, 글자와 톤', () => {
    const signs = buildFactory(S).userData.conveyorSigns
    expect(signs.map((s) => s.id)).toEqual(['Q-CV1'])
    expect(driverText('Q-CV1', { state: 'RUN', comm: 'OK' })).toEqual({
      text: 'Q-CV1 가동',
      tone: 'run',
    })
    expect(driverText('Q-CV1', { state: 'RUN', comm: 'OK', values: { output_hz: 40 } }).text).toBe(
      'Q-CV1 가동 · 40Hz',
    )
    expect(
      driverText('Q-CV1', { state: 'RUN', comm: 'OK', values: { output_hz: 40.25 } }).text,
    ).toBe('Q-CV1 가동 · 40.3Hz')
    expect(driverText('Q-CV1', { state: 'STOP', comm: 'OK' })).toEqual({
      text: 'Q-CV1 정지',
      tone: 'stop',
    })
    expect(driverText('Q-CV1', { state: 'DOWN', comm: 'OK' }).tone).toBe('critical')
    expect(driverText('Q-CV1', { state: 'UNKNOWN', comm: 'LOST' }).text).toBe('Q-CV1 통신 끊김')
    expect(driverText('Q-CV1', { state: 'UNKNOWN', comm: 'NONE' }).tone).toBe('unknown')
    expect(driverText('Q-CV1', undefined).tone).toBe('unknown')
  })

  it('컨베이어 클릭: 검사 라인은 Q-CV1 설비 카드, 메인 라인은 구역 카드', () => {
    const f = buildFactory(S)
    const hits = f.userData.conveyorHits
    expect(hits.map((h) => h.userData.conveyorZoneId).sort()).toEqual([...runZones].sort())
    // 판정 상자는 컨베이어 윗면 위로 올라와 있다 (구역 판정보다 먼저 잡히게)
    f.updateMatrixWorld(true)
    const q = hits.find((h) => h.userData.conveyorZoneId === Q[0])
    const ray = new THREE.Raycaster()
    const top = new THREE.Vector3()
    q.getWorldPosition(top)
    ray.set(top.clone().add(new THREE.Vector3(0, 20, 0)), new THREE.Vector3(0, -1, 0))
    expect(ray.intersectObjects(hits, false)[0]?.object).toBe(q)
    const d = conveyorDrivers(S)
    expect(conveyorPick(d, Q[0])).toEqual({ kind: 'equipment', id: 'Q-CV1' })
    expect(conveyorPick(d, MAIN[0])).toEqual({ kind: 'zone', id: MAIN[0] })
  })
})
