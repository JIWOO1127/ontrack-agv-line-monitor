// three 객체 만들기만 확인 (WebGL 렌더러 없이 jsdom에서). 그리는 결과는 보지 않는다
import { describe, it, expect } from 'vitest'
import * as THREE from 'three'
import { buildLayout } from '@/domain/master/adapter'
import { loadGithubSheets, loadLoopSheets } from '@/domain/master/__tests__/loadMaster'
import { createSceneLayout, zoneStates, alertMarks, agvRoute } from '../sceneLayout'
import { buildFactory, oneWayArrows } from '../buildFactory'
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

  // T3-81: BF 위험 카드를 올릴 빈 이름표. 켜면 버퍼 구역의 기본 글자(이름·상태·n/m칸)를 만들지 않는다
  it('hostBuffer: 버퍼 이름표를 비워 두고 카드를 올릴 요소로 내준다 (끄면 기본 이름표)', () => {
    const S = createSceneLayout(L)
    const scene = new THREE.Scene()
    const factory = buildFactory(S)
    scene.add(factory)
    const picked = []
    const zs = createZoneStatus(scene, S, factory.userData.zoneMats, (id) => picked.push(id), {
      hostBuffer: true,
    })
    const host = zs.hosts.BF
    expect(host).toBeInstanceOf(HTMLElement)
    expect(host.classList.contains('fs-bf-host')).toBe(true)
    expect(host.children).toHaveLength(0) // 기본 이름표 글자 없음
    // 카드는 BF 기준점에서 오른쪽으로 비껴 서서 위쪽 M5 이름표와 겹치지 않게 한다(0.5 = 가운데 정렬)
    let label = null
    scene.traverse((o) => {
      if (o.element === host) label = o
    })
    expect(label.center.x).toBeLessThan(0.5)
    host.click()
    expect(picked).toEqual(['BF']) // 누르면 BF 구역을 고른다 (기존 이름표와 같다)
    zs.update(
      zoneStates(
        S,
        {},
        { BF: { zoneId: 'BF', state: 'BLOCKED', bufferUsed: 2, bufferCapacity: 2 } },
      ),
      { kind: 'zone', id: 'BF' },
    )
    expect(host.classList.contains('is-selected')).toBe(true)
    expect(host.classList.contains('fs-bf-host')).toBe(true) // 갱신이 클래스를 덮어쓰지 않는다
    zs.update(zoneStates(S, {}, {}), null)
    expect(host.classList.contains('is-selected')).toBe(false)
    zs.dispose()
    disposeObject(scene)

    const plain = buildAll(L)
    expect(plain.zs.hosts).toEqual({}) // 기본은 내줄 요소가 없다
    disposeAll(plain)
  })

  // 경보 위치 이름표를 누르면 그 경보를 서랍에서 보여 달라고 알린다 (이름표 안의 가장 심각한 경보)
  it('경보 이름표를 누르면 onAlarm(그 자리의 가장 심각한 경보 id)', () => {
    const S = createSceneLayout(L)
    const scene = new THREE.Scene()
    const picked = []
    const ov = createOverlays(scene, S, (id) => picked.push(id))
    const marks = alertMarks(S, {
      1: { id: '1', level: 'WARNING', state: 'OPEN', target: 'BF', title: '정지 주의' },
      2: { id: '2', level: 'CRITICAL', state: 'OPEN', target: 'BF', title: '정지 위험' },
    })
    ov.update({ agv: null, view: null, route: null, marks }, 1)
    let label = null
    scene.traverse((o) => {
      if (o.isCSS2DObject && o.element.classList.contains('fs-alarm')) label = o.element
    })
    expect(label.textContent).toBe('정지 주의\n정지 위험')
    label.click()
    expect(picked).toEqual(['2'])
    // 경보가 바뀌면 같은 이름표가 새 경보를 가리킨다
    ov.update(
      {
        agv: null,
        view: null,
        route: null,
        marks: alertMarks(S, {
          3: { id: '3', level: 'WARNING', state: 'OPEN', target: 'BF', title: '다른 경보' },
        }),
      },
      2,
    )
    label.click()
    expect(picked).toEqual(['2', '3'])
    ov.dispose()
    disposeObject(scene)
  })

  it('목적지 글자: 싣는 곳·내릴 곳, 경로 정보 없으면 AGV 옆에 이유 (T3-80)', () => {
    const k = buildAll(L)
    const { S, ov, v } = k
    const label = (cls) => {
      let el = null
      k.scene.traverse((o) => {
        if (o.isCSS2DObject && o.element.className.split(' ').at(-1) === cls) el = o
      })
      return el
    }
    const task = {
      status: 'TO_PICKUP',
      fromStation: 'ST-BF-OUT',
      toStation: 'ST-S1-N',
      etaS: 10,
      updatedAt: Date.now(),
    }
    const show = (route) => ov.update({ agv, view: v, route, marks: [] }, 1)

    show(agvRoute(S, agv, task, v))
    expect(label('fs-dest').element.textContent).toMatch(/^싣는 곳: /)
    expect(label('fs-dest').element.textContent).not.toContain('도착')
    expect(label('fs-route-missing').visible).toBe(false)

    show(agvRoute(S, agv, { ...task, status: 'TO_DROPOFF' }, v))
    // 도착은 AGV 카드와 같은 시각(task를 받은 시각 + eta_s)
    expect(label('fs-dest').element.textContent).toMatch(
      /^내릴 곳: S1 북쪽 도킹 · 도착 \d\d:\d\d:\d\d$/,
    )
    show(agvRoute(S, agv, { ...task, status: 'TO_DROPOFF', etaS: null }, v))
    expect(label('fs-dest').element.textContent).toBe('내릴 곳: S1 북쪽 도킹')

    show(agvRoute(S, { ...agv, driving: true, taskId: 'T-9', remainingNodes: 3 }, null, v))
    const miss = label('fs-route-missing')
    expect(miss.visible).toBe(true)
    expect(miss.element.textContent).toBe('경로 정보 없음: 작업 정보 대기 중')
    expect(label('fs-dest').parent.visible).toBe(false)

    show(null)
    expect(label('fs-route-missing').visible).toBe(false)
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

describe('단방향 통로 화살표 (T3-109)', () => {
  const LL = buildLayout(loadLoopSheets())
  const SL = createSceneLayout(LL)

  it('단방향 간선마다 가운데에 진행 방향(from → to) 화살표 하나', () => {
    const arrows = oneWayArrows(SL)
    const oneWay = LL.EDGES.filter((e) => e[2])
    expect(arrows).toHaveLength(oneWay.length)
    const [a, b] = oneWay[0]
    const A = LL.nodeById[a]
    const B = LL.nodeById[b]
    expect(arrows[0].p).toEqual({ x: (A.x + B.x) / 2, y: (A.y + B.y) / 2 })
    // 방향 = from → to
    expect(arrows[0].u.x * (B.x - A.x) + arrows[0].u.y * (B.y - A.y)).toBeGreaterThan(0)
    expect(arrows.every((r) => r.size > 0 && r.size <= 1.2)).toBe(true)
  })

  it('옛 지도(전부 양방향)는 화살표 없음', () => {
    expect(oneWayArrows(createSceneLayout(L))).toEqual([])
  })

  it('새 지도로 공장을 만든다', () => {
    const k = buildAll(LL)
    expect(k.factory.userData.zoneHits.length).toBeGreaterThan(0)
    disposeAll(k)
  })
})
