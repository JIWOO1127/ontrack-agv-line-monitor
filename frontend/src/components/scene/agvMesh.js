// 부품 AGV·차체 AGV 3D 모델과 매 프레임 갱신.
// 저상형 플랫폼(본체 = 종류 색, 앞쪽에 어두운 표시) + 운송물(부품 계열 색, 차체) + 오류 경광등 + CSS2D 태그.
// 위치는 interpolate.js로 메시지 사이를 선형 보간한다. 통신 끊김이면 그 자리에 멈추고 회색.

import * as THREE from 'three'
import { COLORS, agvColor, grayOf } from './colors'
import {
  startTrack,
  nextTrack,
  poseAt,
  hold,
  laneShift,
  stepLane,
  onOneWayEdge,
} from './interpolate'
import { makeLabel, disposeObject, setText, setClass } from './sceneUtil'
import { uiText } from '@/components/control/displayText'
import { specBodyGroup } from './specBodies'

// 길이(L, 진행 방향) × 높이(H) × 폭(W), m.  PART = 부품 AGV, BODY = 차체 AGV
export const AGV_SIZE = {
  PART: { L: 2.4, H: 0.35, W: 1.5 },
  BODY: { L: 4.4, H: 0.35, W: 2.1 },
}
const BASE_Y = 0.05 // 바닥 ~ 본체 아래면 (바퀴 자리)
// 차선 간격(m): 진행 방향 오른쪽으로 이만큼 비켜 그린다. 마주 오는 두 대 사이가 LANE_GAP만큼 비게
// (통로 폭 4m라 차체 AGV는 바닥 선을 조금 넘는다. 비스듬히 내려다보면 폭에 딱 맞추면 겹쳐 보여서 띄움)
export const LANE_GAP = 0.6
export const LANE_OFFSET = {
  PART: (AGV_SIZE.PART.W + LANE_GAP) / 2,
  BODY: (AGV_SIZE.BODY.W + LANE_GAP) / 2,
}
const BODY_JIG = 0.18 // 차체 AGV 위 받침 블록 높이
export const BODY_ON_AGV_Y = BASE_Y + 0.35 + BODY_JIG
const DARK = '#2B2B29'

const tint = (hex, lost) => new THREE.Color(lost ? grayOf(hex) : hex)

// 색 있는 상자 (+ 선택적으로 어두운 모서리선)
function part(parent, w, h, d, x, y0, z, mat, edgeMat = null) {
  const geo = new THREE.BoxGeometry(w, h, d)
  const mesh = new THREE.Mesh(geo, mat)
  mesh.position.set(x, y0 + h / 2, z)
  mesh.castShadow = true
  mesh.receiveShadow = true
  if (edgeMat) mesh.add(new THREE.LineSegments(new THREE.EdgesGeometry(geo), edgeMat))
  parent.add(mesh)
  return mesh
}

// 차체: 옆모습 다각형을 폭만큼 밀어낸 단순 밴 (앞쪽 = +X). 라인 위 차체에도 씀
export function vanGeometry(len, width) {
  const h = len / 2
  const s = new THREE.Shape()
  s.moveTo(-h, 0)
  s.lineTo(h, 0)
  s.lineTo(h, 0.62)
  s.lineTo(h - 0.65, 0.78)
  s.lineTo(h - 1.25, 1.55)
  s.lineTo(-h, 1.6)
  s.closePath()
  const geo = new THREE.ExtrudeGeometry(s, { depth: width, bevelEnabled: false })
  geo.translate(0, 0, -width / 2)
  return geo
}

// 운송물 만들기 → { group, top(윗면 높이) }. cargo = sceneLayout.cargoOf 결과
function buildCargo(kind, cargo, lost) {
  const S = AGV_SIZE[kind] || AGV_SIZE.PART
  const deck = BASE_Y + S.H
  const g = new THREE.Group()
  const color = tint(cargo.color, lost)
  const mat = new THREE.MeshStandardMaterial({ color, roughness: 0.75 })
  const edge = new THREE.LineBasicMaterial({ color: color.clone().multiplyScalar(0.6) })
  const rackMat = new THREE.MeshStandardMaterial({ color: COLORS.rack, roughness: 0.8 })
  let top

  if (cargo.family === 'SEAT') {
    // 시트 세트: 카트 위 시트 2개 (방석 + 등받이)
    part(g, S.L * 0.86, 0.08, S.W * 0.86, 0, deck, 0, rackMat)
    for (const sx of [-1, 1]) {
      const x = sx * S.L * 0.2
      part(g, S.L * 0.34, 0.22, S.W * 0.7, x, deck + 0.08, 0, mat, edge)
      part(g, 0.14, 0.6, S.W * 0.7, x - S.L * 0.14, deck + 0.3, 0, mat, edge)
    }
    top = deck + 0.9
  } else if (cargo.family === 'CARGO') {
    // 내장재·파티션 세트: 바닥 매트 위 랙에 세운 파티션 판 3장
    part(g, S.L * 0.86, 0.05, S.W * 0.84, 0, deck, 0, mat, edge)
    part(g, S.L * 0.86, 0.06, S.W * 0.86, 0, deck + 0.05, 0, rackMat)
    part(g, 0.06, 1.0, S.W * 0.8, -S.L * 0.4, deck + 0.11, 0, rackMat)
    part(g, 0.06, 1.0, S.W * 0.8, S.L * 0.4, deck + 0.11, 0, rackMat)
    for (const z of [-0.3, 0, 0.3])
      part(g, S.L * 0.66, 0.85, 0.05, 0, deck + 0.11, z * (S.W / 1.2), mat, edge)
    top = deck + 1.11
  } else if (cargo.family === 'WAV') {
    // 램프·고정장치 세트: 비스듬히 누운 램프 판 + 고정장치 상자 2개
    part(g, S.L * 0.86, 0.08, S.W * 0.86, 0, deck, 0, rackMat)
    const ramp = part(g, S.L * 0.78, 0.06, S.W * 0.7, 0, deck + 0.3, 0, mat, edge)
    ramp.rotation.z = 0.18
    for (const sx of [-1, 1])
      part(g, 0.35, 0.3, 0.35, sx * S.L * 0.32, deck + 0.08, S.W * 0.3, mat, edge)
    top = deck + 0.7
  } else if (cargo.family === 'BODY') {
    // 차체: 받침 블록 4개 위에 밴 형태
    for (const sx of [-1, 1]) {
      for (const sz of [-1, 1])
        part(g, 0.3, BODY_JIG, 0.3, sx * S.L * 0.3, deck, sz * S.W * 0.3, rackMat)
    }
    if (cargo.spec) {
      // 검사로 가는 차체: 사양 모양 (T3-60)
      const glass = new THREE.MeshStandardMaterial({ color: COLORS.bodyEdge, roughness: 0.4 })
      const body = specBodyGroup(cargo.spec, S.L * 0.92, S.W * 0.88, {
        body: mat,
        edge,
        glass,
        frame: rackMat,
      })
      body.position.y = deck + BODY_JIG
      g.add(body)
    } else {
      const geo = vanGeometry(S.L * 0.92, S.W * 0.88)
      const van = new THREE.Mesh(geo, mat)
      van.position.y = deck + BODY_JIG
      van.castShadow = true
      van.receiveShadow = true
      van.add(new THREE.LineSegments(new THREE.EdgesGeometry(geo, 20), edge))
      g.add(van)
    }
    top = deck + BODY_JIG + 1.6
  } else {
    part(g, S.L * 0.7, 0.6, S.W * 0.7, 0, deck, 0, mat, edge)
    top = deck + 0.6
  }
  return { group: g, top }
}

// AGV 한 대의 3D 객체 묶음. onSelect(id): 태그 클릭 시 호출
export function createAgvView(agv, onSelect) {
  const kind = AGV_SIZE[agv.kind] ? agv.kind : 'PART'
  const S = AGV_SIZE[kind]
  const color = agvColor(kind)
  const group = new THREE.Group()
  group.name = agv.agvId

  const bodyMat = new THREE.MeshStandardMaterial({ color, roughness: 0.7 })
  const bodyEdge = new THREE.LineBasicMaterial({
    color: new THREE.Color(color).multiplyScalar(0.65),
  })
  const darkMat = new THREE.MeshStandardMaterial({ color: DARK, roughness: 0.8 })

  part(group, S.L - 0.2, BASE_Y, S.W - 0.2, 0, 0, 0, darkMat) // 바퀴 자리
  part(group, S.L, S.H, S.W, 0, BASE_Y, 0, bodyMat, bodyEdge) // 본체
  // 진행 방향 표시: 앞면 띠 + 윗면 앞쪽 끝 띠
  part(group, 0.03, S.H * 0.5, S.W * 0.7, S.L / 2 + 0.015, BASE_Y + S.H * 0.25, 0, darkMat)
  part(group, 0.12, 0.02, S.W * 0.6, S.L / 2 - 0.08, BASE_Y + S.H, 0, darkMat)

  // 오류 경광등 (단색, 빛 효과 없음)
  const beacon = new THREE.Mesh(
    new THREE.CylinderGeometry(0.14, 0.14, 0.22, 16),
    new THREE.MeshStandardMaterial({ color: COLORS.critical, roughness: 0.6 }),
  )
  beacon.visible = false
  group.add(beacon)

  // AGV 이상 바닥 고리 (T3-76, control/agvIssues.issueRing): 위험 빨강·주의 주황, 미확인 위험 경보면 퍼진다.
  // 통신 끊김 회색 본체·오류 빨간 경광등과 같이 보여도 바닥에 있어 겹치지 않는다
  const ringR = Math.max(S.L, S.W) / 2 + 0.35
  const stallRing = new THREE.Mesh(
    new THREE.RingGeometry(ringR, ringR + 0.25, 40),
    new THREE.MeshBasicMaterial({
      color: COLORS.warning,
      side: THREE.DoubleSide,
      transparent: true,
    }),
  )
  stallRing.rotation.x = -Math.PI / 2
  stallRing.position.y = 0.03
  stallRing.visible = false
  group.add(stallRing)

  // 클릭 판정용 투명 상자 (실제보다 넉넉하게)
  const hit = new THREE.Mesh(
    new THREE.BoxGeometry(S.L + 0.8, 2.4, S.W + 0.8),
    new THREE.MeshBasicMaterial({ visible: false }),
  )
  hit.position.y = 1.2
  hit.userData.agvId = agv.agvId
  group.add(hit)

  // 태그: ID(고정폭) + 상태
  const label = makeLabel('fs-agv-tag', 0.5, 1)
  label.el.style.setProperty('--agv-color', color)
  const idEl = document.createElement('span')
  idEl.className = 'fs-agv-id'
  idEl.textContent = agv.agvId
  const stateEl = document.createElement('span')
  stateEl.className = 'fs-agv-state'
  label.el.append(idEl, stateEl)
  label.el.addEventListener('click', (ev) => {
    ev.stopPropagation()
    onSelect(agv.agvId)
  })
  group.add(label.obj)

  return {
    id: agv.agvId,
    kind,
    color,
    group,
    hit,
    bodyMat,
    bodyEdge,
    beacon,
    stallRing,
    label,
    stateEl,
    cargo: null,
    cargoKey: null,
    lost: false,
    track: null,
    lane: 0, // 차선 비율 (0 = 노드 위, 1 = 진행 방향 오른쪽)
    laneAt: null, // 마지막 차선 계산 시각(ms)
    // 지금 그리는 위치 (레이아웃 좌표, 보간됨 + 차선)
    x: 0,
    y: 0,
    theta: 0,
    tagText: null,
    tagClass: '',
  }
}

// 매 프레임 호출. ctx = { now(ms), toWorld, cargo(cargoOf 결과|null), tag({text,cls}), hovered, selected,
//   ring({tone:'critical'|'warning', pulse}|null, AGV 이상 고리), edgeSegs(그 통로망 간선 선분, 없으면 []) }
export function updateAgvView(v, agv, ctx) {
  // 받은 적 없는 AGV(NONE)도 끊김처럼 회색으로 홈 스테이션에 둔다
  const lost = agv.comm === 'LOST' || agv.comm === 'NONE'

  // 위치: 통신 끊김이면 지금 위치에 고정, 아니면 새 값 쪽으로 보간
  if (!v.track) v.track = startTrack(agv, ctx.now)
  else if (lost && !v.lost) v.track = hold(v.track, ctx.now)
  else if (!lost) v.track = nextTrack(v.track, agv, ctx.now)
  const p = poseAt(v.track, ctx.now)
  // 차선: 달리는 중(driving, 또는 보간 중 위치가 바뀜)이면 오른쪽으로 비켜 서고, 서면 노드 위로 돌아온다.
  // 단방향 간선 위는 차선이 따로 있어 비키지 않는다 (T3-109)
  const sliding =
    !p.settled && Math.hypot(v.track.to.x - v.track.from.x, v.track.to.y - v.track.from.y) > 0.01
  const oneWay = onOneWayEdge(ctx.edgeSegs, p.x, p.y)
  const target = lost ? v.lane : !oneWay && (agv.driving || sliding) ? 1 : 0
  v.lane = stepLane(v.lane, target, v.laneAt == null ? 0 : (ctx.now - v.laneAt) / 1000)
  v.laneAt = ctx.now
  const off = laneShift(p.theta, v.lane * LANE_OFFSET[v.kind])
  v.x = p.x + off.dx
  v.y = p.y + off.dy
  v.theta = p.theta
  const w = ctx.toWorld(v.x, v.y)
  v.group.position.set(w.x, 0, w.z)
  v.group.rotation.y = -v.theta

  // 통신 끊김 → 본체 회색
  if (lost !== v.lost) {
    v.lost = lost
    v.bodyMat.color.copy(tint(v.color, lost))
    v.bodyEdge.color.copy(tint(v.color, lost).multiplyScalar(0.65))
  }

  // 운송물 (종류·색·통신 상태가 바뀔 때만 다시 만든다)
  const key = ctx.cargo
    ? `${ctx.cargo.family}|${ctx.cargo.color}|${ctx.cargo.spec || ''}|${lost ? 'L' : ''}`
    : ''
  if (key !== v.cargoKey) {
    if (v.cargo) {
      v.group.remove(v.cargo.group)
      disposeObject(v.cargo.group)
    }
    v.cargo = ctx.cargo ? buildCargo(v.kind, ctx.cargo, lost) : null
    if (v.cargo) v.group.add(v.cargo.group)
    v.cargoKey = key
  }
  const S = AGV_SIZE[v.kind]
  const top = v.cargo ? v.cargo.top : BASE_Y + S.H

  // 고리는 통신이 끊겨도 보인다(끊긴 채 적재 중이면 위험)
  const ring = ctx.ring || null
  v.stallRing.visible = !!ring
  if (ring) {
    if (ring.tone !== v.ringTone) {
      v.stallRing.material.color.set(ring.tone === 'critical' ? COLORS.critical : COLORS.warning)
      v.ringTone = ring.tone
    }
    // 퍼짐: 1.2초마다 1 → 1.6배로 커지며 옅어진다
    const k = ring.pulse ? (ctx.now % 1200) / 1200 : 0
    v.stallRing.scale.setScalar(1 + 0.6 * k)
    v.stallRing.material.opacity = 1 - 0.8 * k
  }
  v.beacon.visible = (agv.errors || []).length > 0 && !lost
  v.beacon.position.y = top + 0.11
  v.label.obj.position.y = top + (v.beacon.visible ? 0.75 : 0.5)

  // 태그
  const { text, cls } = ctx.tag
  if (text !== v.tagText) {
    setText(v.stateEl, text ? ` · ${uiText(text)}` : '')
    v.tagText = text
  }
  const className = [
    'fs-agv-tag',
    cls,
    ctx.hovered ? 'is-hover' : '',
    ctx.selected ? 'is-selected' : '',
  ]
    .filter(Boolean)
    .join(' ')
  if (className !== v.tagClass) {
    setClass(v.label.el, className)
    v.tagClass = className
  }
}

export function disposeAgvView(v) {
  disposeObject(v.group)
}
