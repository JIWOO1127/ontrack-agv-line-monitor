<script setup>
import { uiText } from '@/components/control/displayText'
import { useControlLocale } from '@/domain/controlLocale'
// 3D 관제 화면: 렌더러·카메라·조명·그리기 루프를 만들고 관제 스토어(usePlantStore)와 연결한다.
// 배치는 store.layout(기준정보)에서, AGV·설비·차량·경보는 store의 실시간 값에서 그린다.
// 정적 공장 = buildFactory.js, AGV = agvMesh.js(+ interpolate.js 보간), 라인 위 차체 = bodies.js,
// 구역 상태 태그·설비 색·선택 테두리 = zoneStatus.js, 선택 AGV 경로·경보 위치 = overlays.js.
// 스토어에 쓰는 것은 선택뿐: AGV → select('agv'), 차체 → select('vehicle'), 설비 → select('equipment'), 구역 태그 → select('zone'), 충전 구역 → select('charger'), 빈 바닥 → clearSelection.

import { onMounted, onBeforeUnmount, ref, watch } from 'vue'
import * as THREE from 'three'
import { OrbitControls } from 'three/addons/controls/OrbitControls.js'
import { CSS2DRenderer } from 'three/addons/renderers/CSS2DRenderer.js'
import { usePlantStore } from '@/stores/plant'
import { COLORS } from './colors'
import {
  createSceneLayout,
  zoneStates,
  unitAtLocalX,
  cargoOf,
  agvTag,
  taskOfAgv,
  agvRoute,
  alertMarks,
} from './sceneLayout'
import { buildFactory } from './buildFactory'
import { createAgvView, updateAgvView, disposeAgvView } from './agvMesh'
import { stalledByAgv } from '../control/summary'
import { agvIssueMap, issueFocusKey, issueRing } from '../control/agvIssues'
import { createOverlays } from './overlays'
import { createBodies } from './bodies'
import { createZoneStatus } from './zoneStatus'
import { mountBfCard, openBfAlert } from './bfCard'
import { createKitStacks } from './kitStacks'
import { cellKitRows } from '@/domain/kitStock'
import { disposeObject, setClass, setText } from './sceneUtil'
import {
  advanceConveyors,
  conveyorDrivers,
  conveyorPick,
  conveyorTargets,
  driverText,
  rampSpeeds,
} from './conveyorMotion'

const store = usePlantStore()
const host = ref(null)
const webglError = ref('')

// 카메라 시점 (타깃에서 카메라 쪽 방향)
const OVERVIEW_DIR = new THREE.Vector3(0.32, 1.0, 0.95).normalize() // 남동쪽 위
const TOP_DIR = new THREE.Vector3(0, 1, 0.1).normalize() // 위에서 거의 수직
const TOP_PX = 16
const BOTTOM_PX = 56 // 아래 서랍 손잡이
const FLY_MS = 700
const FOLLOW_DIST = 75
const NEAR_DIST = 75 // 이보다 가까우면 설비 부가 설명(sub) 표시
const ROUTE_MS = 250 // 선택 AGV 경로 다시 계산 주기

let renderer, labelRenderer, scene, camera, controls, ro, raf
let S = createSceneLayout(null)
let staticRoot = null // 공장 + 상태 + 차체 + 겹침 표시 (기준정보가 바뀌면 다시 만든다)
let overlays, bodies, zoneStatus
let unmountBfCard = null // BF 위험 카드(T3-81)
let agvIssuesNow = {} // 가장 최근 AGV 이상(agvIssueMap). AGV 이름표를 눌렀을 때 서랍에서 보여 줄 카드를 고른다
const views = new Map() // agvId → AGV 3D 객체
let agvRoot
let hitMeshes = []
let zoneHits = []
let chargerHits = []
// 컨베이어 움직임 (T3-59): 구역별 슬랫, 그 구역을 움직이는 설비, 목표·지금 속도
let conveyors = []
let conveyorSigns = []
let conveyorHits = []
let drivers = new Map()
let convTargets = new Map()
const convSpeeds = new Map()
let fitPoints = []
let lastT = 0
let ready = false
let anim = null // 카메라 이동 { p0, t0, p1, t1, start, follow }
let follow = null // 따라가기 대상 { kind: 'agv' | 'vehicle', id }
let near = null
let statesDirty = true
let states = new Map()
let marksDirty = true
let kitStacks = null // 셀 키트 재고 상자·표지
let kitDirty = true
let marks = []
let routeCache = { key: '', at: 0, route: null }

// 포인터 상태 (클릭 vs 드래그 구분, 호버)
const mouse = new THREE.Vector2()
const raycaster = new THREE.Raycaster()
let down = null
let dragging = false
let pointerInside = false
let hoveredId = null
let hoverKey = ''

// ---------- 카메라: 공장 전체가 화면에 꽉 차는 위치 ----------

function computeFitPoints() {
  const pts = []
  const add = (x, y, h) => {
    const w = S.toWorld(x, y, h)
    pts.push(new THREE.Vector3(w.x, w.y, w.z))
  }
  const F = S.FACTORY
  add(0, 0, 0)
  add(F.width, 0, 0)
  add(F.width, F.depth, 0)
  add(0, F.depth, 0)
  for (const e of S.ZONES) {
    add(e.x, e.y, e.h)
    add(e.x + e.w, e.y, e.h)
    add(e.x + e.w, e.y + e.d, e.h)
    add(e.x, e.y + e.d, e.h)
  }
  fitPoints = pts
}

const _v = new THREE.Vector3()
function projectBounds(target, dir, d) {
  camera.position.copy(target).addScaledVector(dir, d)
  camera.lookAt(target)
  camera.updateMatrixWorld()
  const b = { minX: Infinity, maxX: -Infinity, minY: Infinity, maxY: -Infinity }
  for (const p of fitPoints) {
    _v.copy(p).project(camera)
    b.minX = Math.min(b.minX, _v.x)
    b.maxX = Math.max(b.maxX, _v.x)
    b.minY = Math.min(b.minY, _v.y)
    b.maxY = Math.max(b.maxY, _v.y)
  }
  return b
}

// dir 방향에서 볼 때 공장 전체가 화면에 들어오는 { pos, target }
function fitView(dir) {
  const savedPos = camera.position.clone()
  const savedQuat = camera.quaternion.clone()
  const H = host.value?.clientHeight || 1
  const top = 1 - (2 * TOP_PX) / H
  const bottom = -1 + (2 * BOTTOM_PX) / H
  const span = top - bottom
  const wantY = (top + bottom) / 2
  const tanH = Math.tan(THREE.MathUtils.degToRad(camera.fov / 2))
  const fwd = new THREE.Vector3(-dir.x, 0, -dir.z)
  if (fwd.lengthSq() < 1e-6) fwd.set(0, 0, -1)
  fwd.normalize()
  const right = new THREE.Vector3(-fwd.z, 0, fwd.x)
  const target = new THREE.Vector3()
  let d = 150
  for (let round = 0; round < 4; round++) {
    let lo = 10
    let hi = 400
    for (let i = 0; i < 30; i++) {
      const mid = (lo + hi) / 2
      const b = projectBounds(target, dir, mid)
      const fits = b.maxX - b.minX <= 1.9 && b.maxY - b.minY <= span * 0.98
      if (fits) hi = mid
      else lo = mid
    }
    d = hi
    const b = projectBounds(target, dir, d)
    target.addScaledVector(fwd, (((b.minY + b.maxY) / 2 - wantY) * d * tanH) / Math.max(0.2, dir.y))
    target.addScaledVector(right, ((b.minX + b.maxX) / 2) * d * tanH * camera.aspect)
  }
  d = Math.min(d, controls.maxDistance - 5)
  camera.position.copy(savedPos)
  camera.quaternion.copy(savedQuat)
  return { pos: target.clone().addScaledVector(dir, d), target }
}

function flyTo(pos, target, isFollow = false) {
  anim = {
    p0: camera.position.clone(),
    t0: controls.target.clone(),
    p1: pos.clone(),
    t1: target.clone(),
    start: performance.now(),
    follow: isFollow,
  }
}

const ease = (p) => (p < 0.5 ? 4 * p * p * p : 1 - Math.pow(-2 * p + 2, 3) / 2)

function followWorld(f) {
  if (!f) return null
  if (f.kind === 'agv') {
    const v = views.get(f.id)
    if (!v) return null
    const w = S.toWorld(v.x, v.y)
    return new THREE.Vector3(w.x, 0, w.z)
  }
  return bodies?.positionOf(f.id) || null
}

function followOffset(dist = FOLLOW_DIST) {
  const s = new THREE.Spherical().setFromVector3(camera.position.clone().sub(controls.target))
  s.radius = dist
  s.phi = Math.min(Math.max(s.phi, 0.5), 0.95)
  return new THREE.Vector3().setFromSpherical(s)
}

// 고른 것의 바닥 위치 (월드). AGV·차량은 지금 위치, 구역은 가운데, 설비는 그 설비가 있는 구역 가운데
function selectedWorld(sel) {
  if (!sel) return null
  if (sel.kind === 'agv' || sel.kind === 'vehicle') return followWorld(sel)
  let zoneId = sel.kind === 'zone' || sel.kind === 'charger' ? sel.id : null
  if (sel.kind === 'equipment') {
    zoneId =
      store.equipments?.[sel.id]?.zoneId ||
      S.ZONES.find((z) => S.unitsOfZone(z.id).some((u) => u.id === sel.id))?.id ||
      null
  }
  const e = zoneId ? S.zoneById[zoneId] : null
  if (!e) return null
  const w = S.toWorld(e.x + e.w / 2, e.y + e.d / 2)
  return new THREE.Vector3(w.x, 0, w.z)
}

function startFollow(f) {
  const p = followWorld(f)
  if (!p) return false
  follow = f
  flyTo(p.clone().add(followOffset()), p, true)
  return true
}

function applyCamera(name) {
  if (!ready) return
  follow = null
  if (name === 'overview' || name === 'top') {
    const v = fitView(name === 'top' ? TOP_DIR : OVERVIEW_DIR)
    flyTo(v.pos, v.target)
  } else if (name === 'follow') {
    const sel = store.selected
    if (sel?.kind === 'agv' || sel?.kind === 'vehicle') startFollow({ kind: sel.kind, id: sel.id })
  } else if (name === 'focus') {
    // 카드의 '3D에서 보기': 고른 것 쪽으로 한 번 옮긴다 (따라가지는 않음)
    const p = selectedWorld(store.selected)
    if (p) flyTo(p.clone().add(followOffset()), p)
  }
}

function stopCameraMotion() {
  anim = null
  follow = null
}

function updateCamera(dt, nowMs) {
  if (anim) {
    if (anim.follow && follow) {
      const p = followWorld(follow)
      if (p) {
        const off = anim.p1.clone().sub(anim.t1)
        anim.t1.copy(p)
        anim.p1.copy(p).add(off)
      }
    }
    const k = Math.min(1, (nowMs - anim.start) / FLY_MS)
    const e = ease(k)
    camera.position.lerpVectors(anim.p0, anim.p1, e)
    controls.target.lerpVectors(anim.t0, anim.t1, e)
    if (k >= 1) anim = null
  } else if (follow) {
    const p = followWorld(follow)
    if (!p) follow = null
    else {
      const delta = p.sub(controls.target).multiplyScalar(1 - Math.exp(-dt * 6))
      controls.target.add(delta)
      camera.position.add(delta)
    }
  }
}

// 팬으로 공장 밖으로 너무 멀리 나가지 않게
function clampTarget() {
  const t = controls.target
  const mx = S.FACTORY.width / 2 + 10
  const mz = S.FACTORY.depth / 2 + 10
  const cx = THREE.MathUtils.clamp(t.x, -mx, mx)
  const cz = THREE.MathUtils.clamp(t.z, -mz, mz)
  if (cx !== t.x || cz !== t.z || t.y !== 0) {
    camera.position.x += cx - t.x
    camera.position.z += cz - t.z
    camera.position.y -= t.y
    t.set(cx, 0, cz)
  }
}

// ---------- 정적 장면 (기준정보가 바뀌면 다시) ----------

function clearAgvViews() {
  for (const v of views.values()) {
    agvRoot.remove(v.group)
    disposeAgvView(v)
  }
  views.clear()
  hitMeshes = []
}

function disposeStatic() {
  unmountBfCard?.()
  unmountBfCard = null
  overlays?.dispose()
  bodies?.dispose()
  zoneStatus?.dispose()
  kitStacks?.dispose()
  overlays = bodies = zoneStatus = kitStacks = null
  if (staticRoot) {
    scene.remove(staticRoot)
    disposeObject(staticRoot)
    staticRoot = null
  }
  clearAgvViews()
  zoneHits = []
  chargerHits = []
  conveyors = []
  conveyorSigns = []
  conveyorHits = []
}

function buildStatic(layout) {
  disposeStatic()
  S = createSceneLayout(layout)
  staticRoot = new THREE.Group()
  staticRoot.name = 'static'
  const factory = buildFactory(S)
  zoneHits = factory.userData.zoneHits || []
  chargerHits = factory.userData.chargerHits || []
  conveyors = factory.userData.conveyors || []
  conveyorSigns = factory.userData.conveyorSigns || []
  conveyorHits = factory.userData.conveyorHits || []
  // 상태 표지를 누르면 그 설비 카드
  for (const s of conveyorSigns) s.el.onclick = () => store.select('equipment', s.id)
  drivers = conveyorDrivers(S)
  convSpeeds.clear()
  statesDirty = true
  staticRoot.add(factory)
  scene.add(staticRoot)
  bodies = createBodies(staticRoot)
  // BF 이름표는 비워 두고 그 자리에 BF 위험 카드를 올린다(서랍을 닫아도 BF 위에 늘 떠 있음, T3-81)
  zoneStatus = createZoneStatus(
    staticRoot,
    S,
    factory.userData.zoneMats,
    // BF 카드(이름표)를 누르면 버퍼 정보 카드가 아니라 오른쪽 경보 서랍에서 그 경보를 연다
    (zoneId) => (zoneStatus?.hosts[zoneId] ? openBfAlert(store) : store.select('zone', zoneId)),
    { hostBuffer: true },
  )
  if (zoneStatus.hosts.BF) unmountBfCard = mountBfCard(zoneStatus.hosts.BF, store)
  // 경보 위치 이름표를 누르면 오른쪽 경보 서랍에서 그 경보를 보여 준다
  overlays = createOverlays(staticRoot, S, (id) => store.focusAlert(id))
  kitStacks = createKitStacks(staticRoot, S, (zoneId) => store.select('zone', zoneId))
  kitDirty = true
  computeFitPoints()
  statesDirty = marksDirty = true
  routeCache = { key: '', at: 0, route: null }
  stopCameraMotion()
  if (ready) {
    const v = fitView(OVERVIEW_DIR)
    camera.position.copy(v.pos)
    controls.target.copy(v.target)
    controls.update()
  }
}

// ---------- 매 프레임 갱신 ----------

function agvKind(agv) {
  return agv.kind || S.layout?.AGV_FLEET?.find((a) => a.id === agv.agvId)?.kind || 'PART'
}

function syncAgvs(now) {
  const seen = new Set()
  let changed = false
  const sel = store.selected
  const stalled = stalledByAgv(store.alerts) // T3-76: 진행 없음 → 이름표 'N분째'
  const issues = agvIssueMap(store.alerts, store.agvs, store.tasks) // T3-76: 심각도 → 고리·이름표 색
  agvIssuesNow = issues
  const wall = Date.now()
  for (const agv of Object.values(store.agvs)) {
    if (!agv?.agvId) continue
    let v = views.get(agv.agvId)
    if (!v) {
      v = createAgvView({ ...agv, kind: agvKind(agv) }, (id) => {
        store.select('agv', id)
        // 이상이 있는 AGV 이름표(위험·주의 글자)면 서랍도 열어 그 이상 카드를 보여 준다 (AGV 선택은 그대로)
        const issue = agvIssuesNow[id]
        if (issue) store.focusAlert(issueFocusKey(issue))
      })
      views.set(agv.agvId, v)
      agvRoot.add(v.group)
      changed = true
    }
    updateAgvView(v, agv, {
      now,
      toWorld: S.toWorld,
      cargo: cargoOf(S.layout, agv.loads, {
        vehicles: store.vehicles,
        task: taskOfAgv(agv, store.tasks),
      }),
      tag: agvTag(agv, S.layout, stalled[agv.agvId] || null, wall, issues[agv.agvId] || null),
      hovered: hoveredId === agv.agvId,
      selected: sel?.kind === 'agv' && sel.id === agv.agvId,
      ring: issueRing(issues[agv.agvId]),
      edgeSegs: S.EDGE_SEGS[v.kind], // 단방향 간선 위면 차선 오프셋 0 (T3-109)
    })
    seen.add(agv.agvId)
  }
  for (const [id, v] of views) {
    if (seen.has(id)) continue
    agvRoot.remove(v.group)
    disposeAgvView(v)
    views.delete(id)
    changed = true
  }
  if (changed) hitMeshes = [...views.values()].map((v) => v.hit)
}

function selectedAgvRoute(agv, v, now) {
  if (!agv || !v) return null
  const task = taskOfAgv(agv, store.tasks)
  // 단계(status)·출발지가 바뀌면 목적지가 바뀐다 (T3-80)
  const key = `${agv.agvId}|${agv.lastNodeId}|${task?.taskId}|${task?.status}|${task?.fromStation}|${task?.toStation}|${task?.etaS}|${task?.updatedAt}`
  if (key !== routeCache.key || now - routeCache.at > ROUTE_MS) {
    routeCache = { key, at: now, route: agvRoute(S, agv, task, { x: v.x, y: v.y }) }
  }
  const r = routeCache.route
  if (r?.points.length) r.points[0] = { x: v.x, y: v.y }
  return r
}

// ---------- 포인터 ----------

function setMouse(e) {
  const r = renderer.domElement.getBoundingClientRect()
  mouse.set(((e.clientX - r.left) / r.width) * 2 - 1, -((e.clientY - r.top) / r.height) * 2 + 1)
}

// 클릭 대상 (우선순위: AGV > 차체 > 설비·구역). 없으면 null
const _local = new THREE.Vector3()
function pick() {
  raycaster.setFromCamera(mouse, camera)
  const agvHit = raycaster.intersectObjects(hitMeshes, false)[0]
  if (agvHit) return { kind: 'agv', id: agvHit.object.userData.agvId }
  const bodyHit = bodies ? raycaster.intersectObjects(bodies.hits, false)[0] : null
  if (bodyHit) return { kind: 'vehicle', id: bodyHit.object.userData.bodyNo }
  // 컨베이어 윗면: 구역 대표 설비보다 먼저 (검사 라인이면 Q-CV1 카드)
  const convHit = raycaster.intersectObjects(conveyorHits, false)[0]
  if (convHit) return conveyorPick(drivers, convHit.object.userData.conveyorZoneId)
  const chargerHit = raycaster.intersectObjects(chargerHits, false)[0]
  if (chargerHit) return { kind: 'charger', id: chargerHit.object.userData.chargerZoneId }
  const zoneHit = raycaster.intersectObjects(zoneHits, false)[0]
  if (zoneHit) {
    const zoneId = zoneHit.object.userData.zoneId
    zoneHit.object.parent.worldToLocal(_local.copy(zoneHit.point))
    const unitId = unitAtLocalX(S, zoneId, _local.x)
    return unitId ? { kind: 'equipment', id: unitId } : { kind: 'zone', id: zoneId }
  }
  return null
}

function onPointerDown(e) {
  down = { x: e.clientX, y: e.clientY }
  dragging = false
}

function onPointerMove(e) {
  pointerInside = true
  setMouse(e)
  if (down && !dragging && Math.hypot(e.clientX - down.x, e.clientY - down.y) > 5) {
    dragging = true
    stopCameraMotion() // 직접 돌리거나 옮기면 자동 이동·따라가기 해제
  }
}

function onPointerUp(e) {
  if (down && !dragging && e.button === 0) {
    setMouse(e)
    const p = pick()
    if (p) store.select(p.kind, p.id)
    else store.clearSelection()
  }
  down = null
  dragging = false
}

function onPointerLeave() {
  pointerInside = false
  hoveredId = null
  bodies?.setHover(null)
  hoverKey = ''
  renderer.domElement.style.cursor = ''
}

// ---------- 루프 ----------

function frame(t) {
  raf = requestAnimationFrame(frame)
  const dt = Math.min(0.1, (t - (lastT || t)) / 1000)
  lastT = t
  const now = performance.now()
  const sel = store.selected

  syncAgvs(now)
  bodies.update(S, store.vehicles, store.agvs, views, sel?.kind === 'vehicle' ? sel.id : null, dt)
  if (statesDirty) {
    states = zoneStates(S, store.equipments, store.zones, store.alerts)
    convTargets = conveyorTargets(S, store.equipments, store.zones, drivers)
    for (const s of conveyorSigns) {
      const { text, tone } = driverText(s.id, store.equipments?.[s.id])
      setText(s.el, text)
      setClass(s.el, `fs-cv is-${tone}`)
    }
    statesDirty = false
  }
  advanceConveyors(conveyors, rampSpeeds(convSpeeds, convTargets, dt), dt)
  zoneStatus.update(states, sel)
  if (kitDirty) {
    kitStacks.update(cellKitRows(S.layout, store.kitStocks))
    kitDirty = false
  }
  if (marksDirty) {
    marks = alertMarks(S, store.alerts)
    marksDirty = false
  }
  const agv = sel?.kind === 'agv' ? store.agvs[sel.id] : null
  const v = agv ? views.get(agv.agvId) : null
  overlays.update({ agv, view: v, route: selectedAgvRoute(agv, v, now), marks }, t / 1000)

  if (pointerInside && !down) {
    const h = pick()
    hoveredId = h?.kind === 'agv' ? h.id : null
    bodies.setHover(h?.kind === 'vehicle' ? h.id : null)
    const key = h ? h.kind + h.id : ''
    if (key !== hoverKey) {
      hoverKey = key
      renderer.domElement.style.cursor = h ? 'pointer' : ''
    }
  }

  updateCamera(dt, t)
  controls.update()
  clampTarget()

  const isNear = camera.position.distanceTo(controls.target) < NEAR_DIST
  if (isNear !== near) {
    near = isNear
    labelRenderer.domElement.classList.toggle('fs-near', isNear)
  }

  renderer.render(scene, camera)
  labelRenderer.render(scene, camera)
}

function resize() {
  const w = host.value.clientWidth
  const h = host.value.clientHeight
  if (!w || !h) return
  renderer.setSize(w, h)
  labelRenderer.setSize(w, h)
  camera.aspect = w / h
  camera.updateProjectionMatrix()
  if (!ready) {
    const v = fitView(OVERVIEW_DIR)
    camera.position.copy(v.pos)
    controls.target.copy(v.target)
    controls.update()
    ready = true
  }
}

function setupLights() {
  scene.add(new THREE.HemisphereLight('#ffffff', '#d6d6d0', 2.0))
  const sun = new THREE.DirectionalLight('#ffffff', 1.35)
  sun.position.set(-50, 90, 60)
  sun.castShadow = true
  sun.shadow.mapSize.set(2048, 2048)
  const c = sun.shadow.camera
  c.left = -80
  c.right = 80
  c.top = 60
  c.bottom = -60
  c.near = 10
  c.far = 260
  sun.shadow.bias = -0.0004
  sun.shadow.normalBias = 0.03
  scene.add(sun)
}

onMounted(() => {
  const el = host.value
  try {
    renderer = new THREE.WebGLRenderer({ antialias: true })
  } catch {
    webglError.value = '이 브라우저에서 3D를 그릴 수 없습니다 (WebGL을 켜 주세요)'
    return
  }
  renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 2))
  renderer.shadowMap.enabled = true
  renderer.shadowMap.type = THREE.PCFSoftShadowMap
  renderer.domElement.className = 'fs-canvas'
  el.appendChild(renderer.domElement)

  labelRenderer = new CSS2DRenderer()
  labelRenderer.domElement.className = 'fs-layer'
  el.appendChild(labelRenderer.domElement)

  scene = new THREE.Scene()
  scene.background = new THREE.Color(COLORS.ground)

  camera = new THREE.PerspectiveCamera(32, 1, 1, 1000)
  camera.position.set(40, 120, 120)

  controls = new OrbitControls(camera, renderer.domElement)
  controls.enableDamping = true
  controls.dampingFactor = 0.08
  controls.maxPolarAngle = 1.35 // 바닥 아래로 못 가게
  controls.minDistance = 15
  controls.maxDistance = 220
  controls.screenSpacePanning = false

  setupLights()
  agvRoot = new THREE.Group()
  agvRoot.name = 'agvs'
  scene.add(agvRoot)
  buildStatic(store.layout)

  const canvas = renderer.domElement
  canvas.addEventListener('pointerdown', onPointerDown)
  canvas.addEventListener('pointermove', onPointerMove)
  canvas.addEventListener('pointerup', onPointerUp)
  canvas.addEventListener('pointerleave', onPointerLeave)

  ro = new ResizeObserver(resize)
  ro.observe(el)
  resize()
  raf = requestAnimationFrame(frame)
})

// 기준정보가 바뀌면(처음 받았을 때 포함) 공장을 다시 만든다
watch(
  () => store.layout,
  (layout) => {
    if (scene) buildStatic(layout)
  },
)
const { language } = useControlLocale()
watch(language, () => {
  statesDirty = true
  kitDirty = true
  marksDirty = true
})
// 설비·구역·경보 값은 200ms마다 반영되므로, 바뀐 때만 다시 계산
watch(
  () => [store.equipments, store.zones],
  () => {
    statesDirty = true
  },
  { deep: true },
)
watch(
  () => store.kitStocks,
  () => {
    kitDirty = true
  },
  { deep: true },
)
watch(
  () => store.alerts,
  () => {
    marksDirty = true
    statesDirty = true // 라인 막힘 경보 → 구역 빨강 (T3-81)
  },
  { deep: true },
)
// 카메라 명령 (ControlOverlay 버튼 → 스토어 camera(name))
watch(
  () => store.cameraCommand.seq,
  () => applyCamera(store.cameraCommand.name),
)
// 따라가던 대상과 다른 것을 고르거나 선택을 풀면 따라가기 해제
watch(
  () => store.selected,
  (sel) => {
    if (follow && (!sel || sel.kind !== follow.kind || sel.id !== follow.id)) stopCameraMotion()
  },
)

onBeforeUnmount(() => {
  if (!renderer) return
  cancelAnimationFrame(raf)
  ro?.disconnect()
  const canvas = renderer.domElement
  canvas.removeEventListener('pointerdown', onPointerDown)
  canvas.removeEventListener('pointermove', onPointerMove)
  canvas.removeEventListener('pointerup', onPointerUp)
  canvas.removeEventListener('pointerleave', onPointerLeave)
  controls.dispose()
  disposeStatic()
  disposeObject(scene)
  renderer.dispose()
  renderer.forceContextLoss()
  canvas.remove()
  labelRenderer.domElement.remove()
  ready = false
  anim = null
  follow = null
})
</script>

<template>
  <div ref="host" class="factory-scene">
    <p v-if="webglError" class="fs-webgl-error">{{ uiText(webglError) }}</p>
  </div>
</template>

<style scoped>
.factory-scene {
  position: absolute;
  inset: 0;
  overflow: hidden;
  background: var(--bg-scene);
  isolation: isolate; /* CSS2D 라벨의 z-index가 헤더·패널 위로 올라가지 않게 쌓임 맥락을 가둔다 */
}
.fs-webgl-error {
  position: absolute;
  top: 40%;
  left: 0;
  right: 0;
  margin: 0;
  text-align: center;
  color: var(--text-2);
}
</style>

<!-- CSS2D 라벨은 JS로 만든 DOM이라 scoped 속성이 붙지 않는다 → fs- 접두사로 전역 스타일 -->
<style>
.fs-canvas {
  position: absolute;
  inset: 0;
  display: block;
  touch-action: none;
}
.fs-layer {
  position: absolute;
  top: 0;
  left: 0;
  pointer-events: none;
}

/* 구역 라벨 (창고·키팅·충전): 작고 조용하게. sub는 가까이 볼 때만 */
.fs-eq-label {
  display: flex;
  flex-direction: column;
  align-items: center;
  font-family: var(--font-sans);
  font-size: var(--fs-sm);
  line-height: 1.3;
  color: var(--text-2);
  white-space: nowrap;
  pointer-events: none;
  user-select: none;
}
.fs-eq-sub {
  display: none;
  font-size: var(--fs-xs);
  color: var(--text-3);
}
.fs-near .fs-eq-sub {
  display: block;
}

/* AGV 태그: ID(고정폭) + 상태. 왼쪽 띠 = AGV 종류 색 */
.fs-agv-tag {
  padding: 1px 5px 1px 4px;
  font-family: var(--font-sans);
  font-size: var(--fs-xs);
  line-height: 15px;
  color: var(--text);
  white-space: nowrap;
  background: var(--surface);
  border: 1px solid var(--line-strong);
  border-left: 3px solid var(--agv-color, var(--line-strong));
  border-radius: 2px;
  pointer-events: auto;
  cursor: pointer;
  user-select: none;
  font-variant-numeric: tabular-nums;
}
.fs-agv-id {
  font-family: var(--font-mono);
}
.fs-agv-tag:hover,
.fs-agv-tag.is-hover {
  border-color: var(--text-2);
  border-left-color: var(--agv-color);
}
.fs-agv-tag.is-selected {
  border-color: var(--text);
  border-left-color: var(--agv-color);
  font-weight: 600;
}
.fs-agv-tag.is-fault {
  color: var(--critical);
}
.fs-agv-tag.is-stalled {
  color: var(--text);
  background: var(--warning-bg);
  border-color: var(--warning);
  border-left-color: var(--warning);
  font-weight: 600;
}
.fs-agv-tag.is-danger {
  color: var(--critical);
  background: var(--critical-bg);
  border-color: var(--critical);
  border-left-color: var(--critical);
  font-weight: 600;
}
.fs-agv-tag.is-lost {
  color: var(--text-3);
  border-style: dashed;
  border-left-style: solid;
  border-left-color: var(--unknown);
}
/* 끊긴 채 위험(적재 중·작업 모름): 점선은 두고 글자·띠만 빨강 */
.fs-agv-tag.is-lost.is-danger {
  color: var(--critical);
  background: var(--critical-bg);
  border-left-color: var(--critical);
}

/* 선택 AGV 목적지 */
.fs-dest {
  padding: 2px 6px;
  font-family: var(--font-sans);
  font-size: var(--fs-xs);
  font-variant-numeric: tabular-nums;
  line-height: 15px;
  color: var(--text);
  white-space: nowrap;
  background: var(--surface);
  border: 1px solid var(--line-strong);
  border-radius: 2px;
  pointer-events: none;
}
/* 경로 정보 없음 이유 (T3-80): 경보가 아니라 정보 부족이라 회색 점선 */
.fs-dest.fs-route-missing {
  color: var(--text-2);
  border-style: dashed;
}

/* 경보 위치 (빨강/주황 예외) */
.fs-alarm {
  padding: 2px 6px;
  font-family: var(--font-sans);
  font-variant-numeric: tabular-nums;
  font-size: var(--fs-xs);
  font-weight: 600;
  line-height: 15px;
  white-space: pre;
  background: var(--surface);
  border: 1px solid currentColor;
  border-radius: 2px;
  pointer-events: auto; /* 누르면 경보 서랍에서 그 경보를 보여 준다 */
  cursor: pointer;
  user-select: none;
}
.fs-alarm:hover {
  text-decoration: underline;
}
.fs-alarm.is-critical {
  color: var(--critical);
}
.fs-alarm.is-warning {
  color: var(--warning);
}

/* 컨베이어 설비 상태 표지 (T3-59): 가동 = 진한 바탕(채움), 정지 = 흰 바탕, 고장 빨강, 끊김·모름 회색 */
.fs-cv {
  padding: 3px 9px;
  font-family: var(--font-sans);
  font-size: var(--fs-sm);
  font-weight: 700;
  line-height: 18px;
  white-space: nowrap;
  border: 1.5px solid var(--text);
  border-radius: 3px;
  pointer-events: auto;
  cursor: pointer;
  user-select: none;
  font-variant-numeric: tabular-nums;
}
.fs-cv.is-run {
  color: var(--surface);
  background: var(--text);
}
.fs-cv.is-stop {
  color: var(--text);
  background: var(--surface);
}
.fs-cv.is-critical {
  color: var(--surface);
  background: var(--critical);
  border-color: var(--critical);
}
.fs-cv.is-unknown {
  color: var(--text-2);
  background: var(--surface);
  border-color: var(--unknown);
  border-style: dashed;
}

/* BF 위험 카드를 올리는 자리 (T3-81). 모양은 BfRiskSummary 가 그린다. 다른 이름표 위에 보이도록 위로 올린다 */
.fs-bf-host {
  pointer-events: auto;
  user-select: none;
  z-index: 5;
}
.fs-bf-host.is-selected > .bf {
  outline: 3px solid var(--text);
  outline-offset: 1px;
}

/* 구역 상태 태그 (항상 보임). 정상은 무채색, 정지·결품·막힘 주황, 고장 빨강, 모름 회색 */
.fs-st {
  display: flex;
  flex-direction: column;
  gap: 1px;
  padding: 2px 6px 3px;
  font-family: var(--font-sans);
  font-size: var(--fs-xs);
  line-height: 15px;
  color: var(--text);
  white-space: nowrap;
  background: var(--surface);
  border: 1px solid var(--line-strong);
  border-radius: 2px;
  pointer-events: auto;
  cursor: pointer;
  user-select: none;
}
.fs-st:hover {
  border-color: var(--text-2);
}
.fs-st-head {
  display: flex;
  align-items: baseline;
  gap: 5px;
}
.fs-st-id {
  font-family: var(--font-mono);
  font-weight: 600;
}
.fs-st-name {
  color: var(--text-2);
}
.fs-st-state:empty {
  display: none;
}
.fs-st-state {
  font-weight: 600;
}
/* 셀 키트 재고 표지 (kitStacks.js): 키트별 칩 = 색 점 + 수량/최대 */
.fs-kit {
  display: flex;
  gap: 4px;
  padding: 1px 4px;
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  line-height: 15px;
  white-space: nowrap;
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: 2px;
  pointer-events: auto;
  cursor: pointer;
  user-select: none;
}
.fs-kit:hover {
  border-color: var(--text-2);
}
.fs-kit-chip {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  color: var(--text-2);
}
.fs-kit-chip i {
  width: 7px;
  height: 7px;
  border-radius: 1px;
}
.fs-kit-chip b {
  font-weight: 500;
}
.fs-kit-chip.is-warning b {
  color: var(--warning);
  font-weight: 700;
}
.fs-kit-chip.is-critical b {
  color: var(--critical);
  font-weight: 700;
}
.fs-kit-chip.is-unknown b {
  color: var(--text-3);
}
.fs-st-row {
  display: flex;
  align-items: center;
  gap: 6px;
  color: var(--text-2);
  font-variant-numeric: tabular-nums;
}
/* 셀 설비 ①② 상태 점 */
.fs-st-unit {
  display: inline-flex;
  align-items: center;
  gap: 2px;
}
.fs-st-unit::before {
  content: attr(data-n);
}
.fs-st-unit::after {
  content: '';
  width: 7px;
  height: 7px;
  border-radius: 50%;
  border: 1px solid var(--text-2);
  background: var(--text-2);
}
.fs-st-unit.is-idle::after,
.fs-st-unit.is-none::after {
  background: transparent;
}
.fs-st-unit.is-none::after {
  border-style: dashed;
  border-color: var(--text-3);
}
.fs-st-unit.is-stop::after,
.fs-st-unit.is-starved::after,
.fs-st-unit.is-blocked::after {
  border-color: var(--warning);
  background: var(--warning);
}
.fs-st-unit.is-down::after {
  border-color: var(--critical);
  background: var(--critical);
}
.fs-st-unit.is-unknown::after {
  border-color: var(--unknown);
  background: var(--unknown);
}
.fs-st-info:empty {
  display: none;
}
.fs-st.is-warning {
  border-color: var(--warning);
}
.fs-st.is-warning .fs-st-state {
  color: var(--warning);
}
.fs-st.is-critical {
  border-color: var(--critical);
}
.fs-st.is-critical .fs-st-state {
  color: var(--critical);
}
.fs-st.is-unknown .fs-st-state {
  color: var(--text-3);
}
.fs-st.is-selected {
  border-color: var(--select);
  box-shadow: inset 0 0 0 1px var(--select);
}

/* 차체(바디번호) 라벨: 선택·호버 때만 */
.fs-body-tag {
  padding: 1px 6px;
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  line-height: 15px;
  color: var(--text);
  white-space: nowrap;
  background: var(--surface);
  border: 1px solid var(--line-strong);
  border-radius: 2px;
  pointer-events: none;
}
.fs-body-tag.is-selected {
  border-color: var(--select);
  font-weight: 600;
}

/* 교통 통제 구역 이름 (바닥 점선 사각형 옆) */
.fs-int {
  font-family: var(--font-mono);
  font-size: 10px;
  color: var(--text-3);
  pointer-events: none;
  user-select: none;
}
</style>
