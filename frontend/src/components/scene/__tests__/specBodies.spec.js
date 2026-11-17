import { describe, it, expect } from 'vitest'
import * as THREE from 'three'
import { buildLayout } from '@/domain/master/adapter'
import { loadGithubSheets } from '@/domain/master/__tests__/loadMaster'
import { createSceneLayout, cargoOf, bodyShapeSpec } from '../sceneLayout'
import { SPEC_SHAPES, specBodyGroup, disposeSpecBody } from '../specBodies'
import { createBodies } from '../bodies'

const L = buildLayout(loadGithubSheets())
const S = createSceneLayout(L)
const Q1 = L.INSPECTION_FLOW[0]
const toQ = Object.values(L.STATIONS).find((s) => s.zoneId === Q1)?.id
const toCell = Object.values(L.STATIONS).find((s) => s.zoneId === 'S2')?.id
const car = (over = {}) => ({
  bodyNo: 'PV5-1',
  spec: 'WAV',
  currentZone: 'S3',
  status: 'IN_PROGRESS',
  ...over,
})

describe('사양별 차체 (T3-60)', () => {
  it('셀 전은 공통 차체(샤시캡 모양), 검사로 갈 때부터 사양: Q1 투입구로 운반 중 · 검사 라인 위', () => {
    expect(toQ).toBeTruthy()
    expect(bodyShapeSpec(L, car(), { toStation: toQ })).toBe('WAV')
    expect(bodyShapeSpec(L, car(), { toStation: toCell })).toBe('CHASSIS') // BF → 셀
    expect(bodyShapeSpec(L, car({ currentZone: 'Q2' }))).toBe('WAV')
    expect(bodyShapeSpec(L, car({ currentZone: 'M3' }))).toBe('CHASSIS')
    expect(bodyShapeSpec(L, car({ spec: null, currentZone: 'Q2' }))).toBe('CHASSIS')
    expect(bodyShapeSpec(L, null)).toBe('CHASSIS')
  })

  it('샤시캡은 셀을 안 거치고 처음부터 짐칸이 없어서 어디서나 샤시캡', () => {
    const ch = (over) => car({ spec: 'CHASSIS', ...over })
    expect(bodyShapeSpec(L, ch({ currentZone: 'M1' }))).toBe('CHASSIS')
    expect(bodyShapeSpec(L, ch({ currentZone: 'BF' }))).toBe('CHASSIS')
    expect(bodyShapeSpec(L, ch(), { toStation: toCell })).toBe('CHASSIS')
    const loads = [{ loadId: 'PV5-1', loadType: 'BODY' }]
    expect(cargoOf(L, loads, { vehicles: { 'PV5-1': ch() }, task: null }).spec).toBe('CHASSIS')
  })

  it('AGV 운송물: 셀로 갈 때는 공통 차체, 검사로 갈 때 사양', () => {
    const loads = [{ loadId: 'PV5-1', loadType: 'BODY' }]
    const vehicles = { 'PV5-1': car({ spec: 'CARGO' }) }
    expect(cargoOf(L, loads, { vehicles, task: { toStation: toQ } })).toMatchObject({
      family: 'BODY',
      spec: 'CARGO',
    })
    expect(cargoOf(L, loads, { vehicles, task: { toStation: toCell } }).spec).toBe('CHASSIS')
    expect(cargoOf(L, loads).spec).toBe('CHASSIS') // 차량을 모르면 공통 차체
  })

  it('사양마다 모양이 다르다', () => {
    const mats = {
      body: new THREE.MeshStandardMaterial(),
      edge: new THREE.LineBasicMaterial(),
      glass: new THREE.MeshStandardMaterial(),
      frame: new THREE.MeshStandardMaterial(),
    }
    const count = (g, mat) => {
      let n = 0
      g.traverse((o) => o.isMesh && o.material === mat && n++)
      return n
    }
    const g = Object.fromEntries(SPEC_SHAPES.map((s) => [s, specBodyGroup(s, 4, 1.8, mats)]))
    // 창문 판 수: 패신저·WAV 8장(양쪽 4칸), 카고는 운전석 창 2장 + 뒷문 선, 샤시캡 운전석 창 2장
    expect(count(g.PASSENGER, mats.glass)).toBe(8)
    expect(count(g.CARGO, mats.glass)).toBe(3)
    expect(count(g.CHASSIS, mats.glass)).toBe(2)
    expect(g.WAV.getObjectByName('wav-ramp')).toBeTruthy()
    expect(g.PASSENGER.getObjectByName('wav-ramp')).toBeUndefined()
    // 샤시캡은 뒤가 프레임뿐이라 몸체 높이가 운전석만
    const box = (x) => new THREE.Box3().setFromObject(x)
    expect(box(g.CHASSIS).max.y).toBeLessThan(box(g.CARGO).max.y + 1e-6)
    expect(specBodyGroup('???', 4, 1.8, mats).userData.spec).toBeNull()
    for (const x of Object.values(g)) disposeSpecBody(x)
  })

  it('라인 위 차체: 메인 라인은 공통 차체(샤시캡 모양), 검사 라인에 들어가면 사양 모양', () => {
    const root = new THREE.Group()
    const b = createBodies(root)
    const step = (zone, spec = 'WAV') =>
      b.update(S, { 'PV5-1': car({ currentZone: zone, spec }) }, {}, new Map(), null, 0.1)
    const specOf = () => {
      let spec = null
      root.traverse((o) => o.userData?.spec && (spec = o.userData.spec))
      return spec
    }
    step('M2')
    expect(specOf()).toBe('CHASSIS')
    step(Q1)
    expect(specOf()).toBe('WAV')
    step('M2', 'CHASSIS')
    expect(specOf()).toBe('CHASSIS') // 샤시캡은 메인 라인에서도
    b.dispose()
  })
})
