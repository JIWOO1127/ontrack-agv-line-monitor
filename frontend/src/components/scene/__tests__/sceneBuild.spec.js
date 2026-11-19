// three 객체 만들기만 확인 (WebGL 렌더러 없이 jsdom에서). 그리는 결과는 보지 않는다
import { describe, it, expect } from 'vitest'
import * as THREE from 'three'
import { buildLayout } from '@/domain/master/adapter'
import { loadGithubSheets } from '@/domain/master/__tests__/loadMaster'
import { createSceneLayout, zoneStates, alertMarks, agvRoute } from '../sceneLayout'
import { buildFactory } from '../buildFactory'
import { createZoneStatus } from '../zoneStatus'
import { createBodies } from '../bodies'
import { createOverlays } from '../overlays'
import { createAgvView, updateAgvView, disposeAgvView } from '../agvMesh'
import { equipColor } from '../colors'
import { disposeObject } from '../sceneUtil'

const L = buildLayout(loadGithubSheets())
const agv = {
  agvId: 'AGV-B01',
  kind: 'BODY',
  x: 112.5,
  y: 12.2,
  theta: 1,
  loads: [{ loadId: 'PV5-1', loadType: 'BODY' }],
  errors: [{ code: 'E1', text: '장애물' }],
  comm: 'OK',
  updatedAt: 1,
}

function buildAll(layout) {
  const S = createSceneLayout(layout)
  const scene = new THREE.Scene()
  const factory = buildFactory(S)
  scene.add(factory)
  const zs = createZoneStatus(scene, S, factory.userData.zoneMats, () => {})
  const bodies = createBodies(scene)
  const ov = createOverlays(scene, S)
  const v = createAgvView(agv, () => {})
  return { S, scene, factory, zs, bodies, ov, v, views: new Map([[agv.agvId, v]]) }
}

function disposeAll({ scene, zs, bodies, ov, v }) {
  disposeAgvView(v)
  zs.dispose()
  bodies.dispose()
  ov.dispose()
  disposeObject(scene)
}

describe('3D 장면 만들기 (jsdom)', () => {
  it('기준정보 배치로 공장·상태·차체·겹침 표시를 만들고 갱신', () => {
    const k = buildAll(L)
    const { S, factory, zs, bodies, ov, v, views } = k
    expect(factory.userData.zoneHits).toHaveLength(S.PRODUCTION_ZONES.length)

    const ctx = (over) => ({
      now: 0,
      toWorld: S.toWorld,
      cargo: { family: 'BODY', color: '#A08ED0' },
      tag: { text: '', cls: '' },
      hovered: false,
      selected: false,
      ...over,
    })
    updateAgvView(v, agv, ctx())
    expect(v.beacon.visible).toBe(true) // 오류 경광등
    updateAgvView(v, { ...agv, x: 113, comm: 'LOST', updatedAt: 2 }, ctx({ now: 300, cargo: null }))
    expect(v.lost).toBe(true)
    expect(v.x).toBeCloseTo(112.5) // 끊기면 그 자리에 멈춤

    const eq = {
      a: { equipId: 'S2-EQ2', zoneId: 'S2', state: 'DOWN' },
      b: { equipId: 'Q-CV1', zoneId: 'Q1~Q3', state: 'STOP' },
    }
    zs.update(
      zoneStates(S, eq, {
        BF: { zoneId: 'BF', state: 'BLOCKED', bufferUsed: 2, bufferCapacity: 2 },
      }),
      { kind: 'equipment', id: 'S1-EQ2' },
    )
    const mats = factory.userData.zoneMats
    expect(mats.S2.color.getHex()).toBe(new THREE.Color(equipColor('DOWN')).getHex())
    expect(mats.S1.color.getHex()).toBe(new THREE.Color(equipColor('RUN')).getHex())
    // 검사 컨베이어 계획 정지는 색을 칠하지 않는다 (T3-59)
    expect(mats.Q2.color.getHex()).toBe(new THREE.Color(equipColor('RUN')).getHex())

    const vehicles = {
      A: { bodyNo: 'A', status: 'IN_PROGRESS', currentZone: 'M2' },
      'PV5-1': { bodyNo: 'PV5-1', status: 'IN_PROGRESS', currentZone: 'BF' },
    }
    bodies.update(S, vehicles, { [agv.agvId]: agv }, views, 'A', 0.016)
    expect(bodies.hits).toHaveLength(1) // AGV 위 차체는 클릭 대상 아님
    expect(bodies.positionOf('A')).not.toBeNull()

    ov.update(
      {
        agv,
        view: v,
        route: agvRoute(S, agv, { toStation: 'ST-S1-N', etaS: 10 }, v),
        marks: alertMarks(S, {
          1: { level: 'CRITICAL', state: 'OPEN', target: 'BF', title: '정지 권고' },
        }),
      },
      1,
    )
    ov.update({ agv: null, view: null, route: null, marks: [] }, 2)
    disposeAll(k)
  })

  it('기준정보가 없으면 빈 바닥만', () => {
    const k = buildAll(null)
    expect(k.factory.userData.zoneHits).toEqual([])
    expect(Object.keys(k.factory.userData.zoneMats)).toEqual([])
    k.zs.update(new Map(), null)
    k.bodies.update(k.S, {}, {}, k.views, null, 0.016)
    disposeAll(k)
  })
})
