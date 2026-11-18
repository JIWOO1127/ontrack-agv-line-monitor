// 라인 위 차체(제품) 3D: 진행 중 차량(status ≠ DONE)마다 차체 1대.
// - 위치: 차량의 현재 구역(currentZone) → sceneLayout.placeVehicles. 구역이 바뀌면 부드럽게 따라간다.
// - AGV 위 차체(AGV loads에 같은 바디번호)는 AGV 운송물(agvMesh)이 그리므로 여기서는 숨기고 위치만 AGV를 따라간다.
// - 색: 무채색. 선택 차체는 진한 외곽선 + 바디번호 라벨, 호버도 라벨.
// - 모양: 셀 작업 전은 공통 차체(운전석 + 프레임), 검사 라인(Q1~Q3) 위는 사양 모양 (specBodies·bodyShapeSpec, T3-60).
// createBodies(root) → { update(S, vehicles, agvs, views, selectedNo, dt), hits, positionOf(bodyNo), setHover(bodyNo|null), dispose() }

import * as THREE from 'three'
import { COLORS } from './colors'
import { makeLabel, setText } from './sceneUtil'
import { AGV_SIZE, BODY_ON_AGV_Y, vanGeometry } from './agvMesh'
import { bodyShapeSpec, placeVehicles } from './sceneLayout'
import { disposeSpecBody, specBodyGroup } from './specBodies'

const FOLLOW_RATE = 8 // 위치 따라가기 속도
const SNAP_M = 14 // 이보다 멀리 뛰면 바로 옮김
const VAN_H = 1.6

export function createBodies(root) {
  const group = new THREE.Group()
  group.name = 'bodies'
  root.add(group)

  const A = AGV_SIZE.BODY
  const vanGeo = vanGeometry(A.L * 0.92, A.W * 0.88)
  const edgeGeo = new THREE.EdgesGeometry(vanGeo, 20)
  const vanMat = new THREE.MeshStandardMaterial({ color: COLORS.bodyOnLine, roughness: 0.85 })
  const edgeMat = new THREE.LineBasicMaterial({ color: COLORS.bodyEdge })
  const glassMat = new THREE.MeshStandardMaterial({ color: COLORS.bodyEdge, roughness: 0.4 })
  const frameMat = new THREE.MeshStandardMaterial({ color: COLORS.rack, roughness: 0.8 })
  const specMats = { body: vanMat, edge: edgeMat, glass: glassMat, frame: frameMat }
  // 선택 외곽선: 조금 크게 만든 뒷면만 그리는 껍데기
  const hullMat = new THREE.MeshBasicMaterial({ color: COLORS.select, side: THREE.BackSide })
  const hullLine = new THREE.LineBasicMaterial({ visible: false })
  const hullMats = { body: hullMat, edge: hullLine, glass: hullMat, frame: hullMat }
  const hitGeo = new THREE.BoxGeometry(A.L, VAN_H + 0.4, A.W)
  const hitMat = new THREE.MeshBasicMaterial({ visible: false })

  const items = new Map() // bodyNo → { g, van, hull, hit, x, y, h, theta, ready, onAgv }
  let hits = []

  const selLabel = makeLabel('fs-body-tag is-selected', 0.5, 1)
  const hovLabel = makeLabel('fs-body-tag', 0.5, 1)
  selLabel.obj.visible = hovLabel.obj.visible = false
  group.add(selLabel.obj, hovLabel.obj)
  let hoverNo = null

  function create(bodyNo) {
    const g = new THREE.Group()
    const van = new THREE.Mesh(vanGeo, vanMat)
    van.castShadow = true
    van.receiveShadow = true
    van.add(new THREE.LineSegments(edgeGeo, edgeMat))
    const hull = new THREE.Mesh(vanGeo, hullMat)
    hull.scale.set(1.06, 1.08, 1.12)
    hull.position.y = -0.06
    hull.visible = false
    const hit = new THREE.Mesh(hitGeo, hitMat)
    hit.position.y = (VAN_H + 0.4) / 2
    hit.userData.bodyNo = bodyNo
    g.add(van, hull, hit)
    group.add(g)
    return {
      g,
      van,
      hull,
      hit,
      x: 0,
      y: 0,
      h: 0,
      theta: 0,
      ready: false,
      onAgv: false,
      spec: null,
      specG: null,
      specHull: null,
    }
  }

  // 모양 바꾸기 (null = 밴, 지금은 쓰이지 않는 예비). 선택 외곽선(hull)도 같은 모양으로 다시 만든다
  function setSpec(it, spec) {
    if (spec === it.spec) return
    if (it.specG) {
      it.g.remove(it.specG)
      disposeSpecBody(it.specG)
      it.specG = null
    }
    if (it.specHull) {
      it.g.remove(it.specHull)
      disposeSpecBody(it.specHull)
      it.specHull = null
    }
    if (spec) {
      it.specG = specBodyGroup(spec, A.L * 0.92, A.W * 0.88, specMats)
      it.specHull = specBodyGroup(spec, A.L * 0.92, A.W * 0.88, hullMats)
      it.specHull.scale.set(1.06, 1.08, 1.12)
      it.specHull.position.y = -0.06
      it.g.add(it.specG, it.specHull)
    }
    it.spec = spec
  }

  function removeItem(it) {
    setSpec(it, null)
    group.remove(it.g)
  }

  function update(S, vehicles, agvs, views, selectedNo, dt) {
    const k = 1 - Math.exp(-dt * FOLLOW_RATE)
    const seen = new Set()
    let changed = false

    for (const p of placeVehicles(S, vehicles, agvs)) {
      let t
      let theta = 0
      const onAgv = !!p.agvId
      if (onAgv) {
        const v = views.get(p.agvId)
        if (!v) continue
        t = { x: v.x, y: v.y, h: BODY_ON_AGV_Y }
        theta = v.theta
      } else {
        t = p
      }
      seen.add(p.bodyNo)
      let it = items.get(p.bodyNo)
      if (!it) {
        it = create(p.bodyNo)
        items.set(p.bodyNo, it)
        changed = true
      }
      if (onAgv !== it.onAgv) {
        it.onAgv = onAgv
        changed = true
      }
      setSpec(it, onAgv ? null : bodyShapeSpec(S.layout, vehicles?.[p.bodyNo]))
      it.van.visible = !onAgv && !it.spec
      if (!it.ready || onAgv || Math.hypot(t.x - it.x, t.y - it.y) > SNAP_M) {
        it.x = t.x
        it.y = t.y
        it.h = t.h
        it.theta = theta
        it.ready = true
      } else {
        it.x += (t.x - it.x) * k
        it.y += (t.y - it.y) * k
        it.h += (t.h - it.h) * k
        it.theta += (theta - it.theta) * k
      }
      const w = S.toWorld(it.x, it.y)
      it.g.position.set(w.x, it.h, w.z)
      it.g.rotation.y = -it.theta
      const sel = !onAgv && p.bodyNo === selectedNo
      it.hull.visible = sel && !it.spec
      if (it.specHull) it.specHull.visible = sel
    }

    for (const [no, it] of items) {
      if (seen.has(no)) continue
      removeItem(it)
      items.delete(no)
      changed = true
    }
    if (changed) hits = [...items.values()].filter((it) => !it.onAgv).map((it) => it.hit)

    placeLabel(selLabel, selectedNo)
    placeLabel(hovLabel, hoverNo && hoverNo !== selectedNo ? hoverNo : null)
  }

  function placeLabel(label, no) {
    const it = no && items.get(no)
    label.obj.visible = !!it
    if (!it) return
    setText(label.el, no)
    label.obj.position.set(it.g.position.x, it.h + VAN_H + 0.5, it.g.position.z)
  }

  function positionOf(no) {
    const it = items.get(no)
    return it ? new THREE.Vector3(it.g.position.x, 0, it.g.position.z) : null
  }

  function clear() {
    for (const it of items.values()) removeItem(it)
    items.clear()
    hits = []
  }

  function dispose() {
    clear()
    root.remove(group)
    selLabel.el.remove()
    hovLabel.el.remove()
    vanGeo.dispose()
    edgeGeo.dispose()
    hitGeo.dispose()
    vanMat.dispose()
    edgeMat.dispose()
    glassMat.dispose()
    frameMat.dispose()
    hullMat.dispose()
    hullLine.dispose()
    hitMat.dispose()
  }

  return {
    update,
    get hits() {
      return hits
    },
    positionOf,
    setHover(no) {
      hoverNo = no
    },
    dispose,
  }
}
