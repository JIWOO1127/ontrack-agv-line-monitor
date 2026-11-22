// 정적 공장 모델: 바닥 판, 통로 흰 선, 메인·검사 라인 연속 컨베이어, 구역(흰 면 + 연회색 모서리선)과 구역 안 설비,
// 키트 도킹 자리, 교통 통제 구역 표시. 위치·크기·흐름·통로는 모두 기준정보 배치(S = createSceneLayout(layout))에서 온다.
// 색은 쓰지 않는다(흰 모형). 설비 상태 색은 구역마다 따로 둔 재질(zoneMats)을 FactoryScene이 바꾼다.
// buildFactory(S) → THREE.Group. userData.zoneHits = 구역 클릭 판정 상자(userData.zoneId), userData.chargerHits = 충전 구역 클릭 판정, userData.zoneMats = { zoneId: 재질 }
// userData.conveyors = 구역별 슬랫 [{ zoneId, dir, obj, baseX }] (움직임은 conveyorMotion.js가 FactoryScene 루프에서 바꾼다)
// userData.conveyorHits = 구역별 컨베이어 클릭 판정 상자(userData.conveyorZoneId), userData.conveyorSigns = 설비 상태 표지

import * as THREE from 'three'
import { mergeGeometries } from 'three/addons/utils/BufferGeometryUtils.js'
import { COLORS } from './colors'
import { makeLabel } from './sceneUtil'
import { AGV_SIZE } from './agvMesh'
import { BED_W, BED_H, JIG_H, unitLocalX } from './sceneLayout'
import { ARROW_GAP, ARROW_LEN, ARROW_OPACITY, SLAT_GAP, conveyorDrivers } from './conveyorMotion'
import { KIT_PAD } from './kitStacks'

const LINE_Y = 0.012 // 바닥 선 높이 (바닥과 겹쳐 깜빡이지 않게 살짝 띄움)
const FENCE_H = 1.4 // 셀 펜스 높이

function createMaterials() {
  const offset = { polygonOffset: true, polygonOffsetFactor: -2, polygonOffsetUnits: -2 }
  return {
    floor: new THREE.MeshStandardMaterial({ color: COLORS.floor, roughness: 1 }),
    white: new THREE.MeshStandardMaterial({ color: COLORS.equipment, roughness: 0.9 }),
    edge: new THREE.LineBasicMaterial({ color: COLORS.edge }),
    paint: new THREE.MeshStandardMaterial({ color: COLORS.aisleLine, roughness: 1, ...offset }), // 바닥 흰 선
    mark: new THREE.MeshBasicMaterial({ color: COLORS.edge, ...offset }), // 흰 컨베이어 위 흐름 화살표
  }
}

// 설비 앞 정차 지점: 설비 x 범위 안, 북쪽 또는 남쪽 가장자리에서 3m 이내
function docksOf(S, e) {
  return S.NODES.filter(
    (n) =>
      n.kind === 'dock' &&
      n.x >= e.x &&
      n.x <= e.x + e.w &&
      (Math.abs(n.y - e.y) < 3 || Math.abs(n.y - (e.y + e.d)) < 3),
  ).map((n) => ({ lx: n.x - (e.x + e.w / 2), north: Math.abs(n.y - e.y) < 3 }))
}

// ---------- 기본 도형 ----------

// 흰 상자 + 모서리선. (cx, cz) = 가운데, y0 = 아래면 높이
function box(parent, M, w, h, d, cx, y0, cz, edges = true) {
  const geo = new THREE.BoxGeometry(w, h, d)
  const mesh = new THREE.Mesh(geo, M.white)
  mesh.position.set(cx, y0 + h / 2, cz)
  mesh.castShadow = true
  mesh.receiveShadow = true
  if (edges) mesh.add(new THREE.LineSegments(new THREE.EdgesGeometry(geo), M.edge))
  parent.add(mesh)
  return mesh
}

// 흰 원기둥 + 위·아래 테두리선
function cylinder(parent, M, r, h, cx, y0, cz) {
  const geo = new THREE.CylinderGeometry(r, r, h, 20)
  const mesh = new THREE.Mesh(geo, M.white)
  mesh.position.set(cx, y0 + h / 2, cz)
  mesh.castShadow = true
  mesh.receiveShadow = true
  mesh.add(new THREE.LineSegments(new THREE.EdgesGeometry(geo, 30), M.edge))
  parent.add(mesh)
  return mesh
}

// 평평한 띠(사각형) 하나를 positions 배열에 넣는다. a → b, 폭 w (월드 좌표 x, z)
function quad(arr, ax, az, bx, bz, w, y = LINE_Y) {
  const len = Math.hypot(bx - ax, bz - az)
  if (len < 1e-4) return
  const px = (-(bz - az) / len) * (w / 2)
  const pz = ((bx - ax) / len) * (w / 2)
  // 위에서 볼 때 반시계 방향(앞면이 위를 보게)
  arr.push(ax + px, y, az + pz, bx + px, y, bz + pz, ax - px, y, az - pz)
  arr.push(bx + px, y, bz + pz, bx - px, y, bz - pz, ax - px, y, az - pz)
}

// 레이아웃 좌표 점 목록 [[x, y], …]을 이어 실선
function solidLine(tw, arr, pts, w, y = LINE_Y) {
  for (let i = 1; i < pts.length; i++) {
    const a = tw(pts[i - 1][0], pts[i - 1][1])
    const b = tw(pts[i][0], pts[i][1])
    quad(arr, a.x, a.z, b.x, b.z, w, y)
  }
}

// 레이아웃 좌표 a → b 점선
function dashedLine(tw, arr, a, b, w, dash = 1.2, gap = 1.0) {
  const len = Math.hypot(b.x - a.x, b.y - a.y)
  if (len < 1e-4) return
  const ux = (b.x - a.x) / len
  const uy = (b.y - a.y) / len
  for (let s = gap / 2; s < len; s += dash + gap) {
    const e = Math.min(s + dash, len)
    const p = tw(a.x + ux * s, a.y + uy * s)
    const q = tw(a.x + ux * e, a.y + uy * e)
    quad(arr, p.x, p.z, q.x, q.z, w)
  }
}

// 화살표 (레이아웃 좌표 p 가운데, 방향 u, 길이 size)
function arrow(tw, arr, p, u, size, y) {
  const tip = [p.x + u.x * size * 0.5, p.y + u.y * size * 0.5]
  const tail = [p.x - u.x * size * 0.5, p.y - u.y * size * 0.5]
  const back = [tip[0] - u.x * size * 0.45, tip[1] - u.y * size * 0.45]
  const side = [-u.y * size * 0.35, u.x * size * 0.35]
  solidLine(tw, arr, [tail, tip], 0.14, y)
  solidLine(
    tw,
    arr,
    [[back[0] + side[0], back[1] + side[1]], tip, [back[0] - side[0], back[1] - side[1]]],
    0.14,
    y,
  )
}

function flatMesh(arr, mat) {
  const geo = new THREE.BufferGeometry()
  geo.setAttribute('position', new THREE.Float32BufferAttribute(arr, 3))
  const normals = new Float32Array(arr.length)
  for (let i = 1; i < normals.length; i += 3) normals[i] = 1
  geo.setAttribute('normal', new THREE.BufferAttribute(normals, 3))
  const mesh = new THREE.Mesh(geo, mat)
  mesh.receiveShadow = true
  return mesh
}

// ---------- 바닥·통로·충전 패드 ----------

// 단방향 간선마다 가운데에 진행 방향 화살표 하나 (T3-109). → [{ p: {x,y}, u: {x,y}, size }] (레이아웃 좌표)
export function oneWayArrows(S) {
  const out = []
  for (const [p, q, oneWay] of S.EDGES) {
    const P = S.nodeById[p]
    const Q = S.nodeById[q]
    if (!oneWay || !P || !Q) continue
    const len = Math.hypot(Q.x - P.x, Q.y - P.y)
    if (len < 1e-4) continue
    out.push({
      p: { x: (P.x + Q.x) / 2, y: (P.y + Q.y) / 2 },
      u: { x: (Q.x - P.x) / len, y: (Q.y - P.y) / len },
      size: Math.min(1.2, len * 0.4), // 작게: 간선이 짧아도 이웃 화살표와 붙지 않게
    })
  }
  return out
}

function buildFloor(S, group, M, paint) {
  const tw = S.toWorld
  const F = S.FACTORY
  const geo = new THREE.BoxGeometry(F.width, 0.4, F.depth)
  const slab = new THREE.Mesh(geo, M.floor)
  slab.position.y = -0.2
  slab.receiveShadow = true
  slab.add(new THREE.LineSegments(new THREE.EdgesGeometry(geo), M.edge))
  group.add(slab)

  const a = F.aisleWidth / 2
  for (const [p, q, oneWay] of S.EDGES) {
    const P = S.nodeById[p]
    const Q = S.nodeById[q]
    if (!P || !Q) continue
    // 통로 양쪽 가장자리 실선 (통로 노드끼리의 간선만).
    // 단방향 지도의 차선 사이 연결(가로가 아닌 단방향 간선)은 생략: 선이 두 차선을 가로지르지 않게 (T3-109).
    // 차선은 가로로 놓인다고 본다 (BODY_AISLE_Y·PART_AISLE_Y와 같은 가정)
    const laneLink = oneWay && Math.abs(Q.y - P.y) > 1e-6
    if (P.kind === 'aisle' && Q.kind === 'aisle' && !laneLink) {
      const len = Math.hypot(Q.x - P.x, Q.y - P.y)
      if (len > 1e-4) {
        const nx = (-(Q.y - P.y) / len) * a
        const ny = ((Q.x - P.x) / len) * a
        solidLine(
          tw,
          paint,
          [
            [P.x + nx, P.y + ny],
            [Q.x + nx, Q.y + ny],
          ],
          0.12,
        )
        solidLine(
          tw,
          paint,
          [
            [P.x - nx, P.y - ny],
            [Q.x - nx, Q.y - ny],
          ],
          0.12,
        )
      }
    }
    // 가운데 점선: 모든 간선 (통로 + 정차 지점 연결)
    dashedLine(tw, paint, P, Q, 0.1)
  }
  for (const r of oneWayArrows(S)) arrow(tw, paint, r.p, r.u, r.size, LINE_Y)

  // 정차·대기 지점 표시: 작은 네모 테두리
  for (const n of S.NODES) {
    if (n.kind !== 'dock' && n.kind !== 'park') continue
    const r = 0.8
    solidLine(
      tw,
      paint,
      [
        [n.x - r, n.y - r],
        [n.x + r, n.y - r],
        [n.x + r, n.y + r],
        [n.x - r, n.y + r],
        [n.x - r, n.y - r],
      ],
      0.08,
    )
  }

  // 셀 키트 도킹 자리: 키트 상자를 내려놓는 바닥 사각형 (도킹 지점 동쪽)
  for (const id of Object.values(S.CELL_KIT_DOCK)) {
    const n = S.nodeById[id]
    if (!n) continue
    const x0 = n.x + KIT_PAD.dx0
    const x1 = n.x + KIT_PAD.dx1
    const y0 = n.y + KIT_PAD.dy0
    const y1 = n.y + KIT_PAD.dy1
    solidLine(
      tw,
      paint,
      [
        [x0, y0],
        [x1, y0],
        [x1, y1],
        [x0, y1],
        [x0, y0],
      ],
      0.08,
    )
  }

  // 교통 통제 구역 테두리: 점선 사각형
  for (const z of S.TRAFFIC_ZONES) {
    const r = z.rect
    const c = [
      [r.x, r.y],
      [r.x + r.w, r.y],
      [r.x + r.w, r.y + r.d],
      [r.x, r.y + r.d],
      [r.x, r.y],
    ]
    for (let i = 1; i < c.length; i++)
      dashedLine(
        tw,
        paint,
        { x: c[i - 1][0], y: c[i - 1][1] },
        { x: c[i][0], y: c[i][1] },
        0.1,
        0.6,
        0.4,
      )
  }
}

// 충전 슬롯마다 바닥 패드 + 충전 기둥. 크기는 그 통로를 쓰는 AGV에 맞춘다
function buildChargers(S, group, M) {
  for (const n of S.NODES) {
    if (n.kind !== 'charge') continue
    const A = AGV_SIZE[n.network] || AGV_SIZE.PART
    const link = S.EDGES.find(([p, q]) => p === n.id || q === n.id)
    const other = link && S.nodeById[link[0] === n.id ? link[1] : link[0]]
    // 진입 방향(이웃 노드 → 충전 노드). 기둥은 그 반대편 끝에 둔다
    const len = other ? Math.hypot(n.x - other.x, n.y - other.y) || 1 : 1
    const ux = other ? (n.x - other.x) / len : 0
    const uy = other ? (n.y - other.y) / len : -1
    const along = Math.abs(uy) > Math.abs(ux)
    const c = S.toWorld(n.x, n.y)
    const padW = along ? A.W + 0.8 : A.L + 0.6
    const padD = along ? A.L + 0.6 : A.W + 0.8
    box(group, M, padW, 0.04, padD, c.x, 0.04, c.z)
    const off = A.L / 2 + 0.6
    const post = S.toWorld(n.x + ux * off, n.y + uy * off)
    box(group, M, along ? 0.5 : 0.35, 1.5, along ? 0.35 : 0.5, post.x, 0.04, post.z)
  }
}

// ---------- 메인·검사 라인: 연속 컨베이어 + 흐름 화살표 ----------

// 컨베이어 받침 + 윗면 슬랫(가로줄). 슬랫은 구역마다 따로 만들어 구역 단위로 흐르고 멈출 수 있게 한다
function buildLineBeds(S, group, M) {
  const conveyors = []
  const hits = []
  const hitMat = new THREE.MeshBasicMaterial({ visible: false })
  for (const run of S.runs) {
    const first = run.items[0]
    const last = run.items[run.items.length - 1]
    const x0 = Math.min(first.x, last.x)
    const x1 = Math.max(first.x + first.w, last.x + last.w)
    const len = x1 - x0
    const cx = (x0 + x1) / 2
    const c = S.toWorld(cx, run.cy)
    const bed = box(group, M, len, BED_H, BED_W, c.x, 0, c.z)
    const dir = last.x >= first.x ? 1 : -1 // 흐름 순서대로 (서 → 동이면 +1)
    for (const e of run.items) {
      // 구역 서쪽 끝부터 간격마다. 0 ≤ 이동 < 간격이라 슬랫이 구역 밖으로 나가지 않는다
      const n = Math.floor(e.w / SLAT_GAP)
      if (n < 1) continue
      const y = BED_H / 2 + 0.008 // 윗면 판보다 살짝 위
      const p = []
      for (let k = 0; k < n; k++) p.push(k * SLAT_GAP, y, -BED_W / 2, k * SLAT_GAP, y, BED_W / 2)
      const geo = new THREE.BufferGeometry()
      geo.setAttribute('position', new THREE.Float32BufferAttribute(p, 3))
      const slats = new THREE.LineSegments(geo, M.edge)
      slats.name = `slats-${e.id}`
      const baseX = e.x - cx
      slats.position.x = baseX
      bed.add(slats)
      // 구역 윗면 판: 흐르면 옅은 회색, 멈추면 흰색 (재질을 구역마다 따로)
      const topMat = M.white.clone()
      const top = new THREE.Mesh(new THREE.BoxGeometry(e.w, 0.004, BED_W), topMat)
      top.name = `belt-${e.id}`
      top.position.set(baseX + e.w / 2, BED_H / 2 + 0.002, 0)
      top.receiveShadow = true
      bed.add(top)
      const from = new THREE.Color(COLORS.equipment)
      const to = new THREE.Color(COLORS.conveyorRun)
      const conv = { zoneId: e.id, dir, obj: slats, baseX, top: { mat: topMat, from, to } }
      // 흐름 화살표: ARROW_GAP마다, 흐르면 흰색·진하게 멈추면 연하게 (재질을 구역마다 따로)
      const na = Math.floor((e.w - ARROW_LEN) / ARROW_GAP)
      if (na >= 1) {
        const local = (x, y) => ({ x, z: y })
        const arr = []
        for (let k = 0; k < na; k++)
          arrow(
            local,
            arr,
            { x: k * ARROW_GAP + ARROW_LEN / 2, y: 0 },
            { x: dir, y: 0 },
            ARROW_LEN,
            BED_H / 2 + 0.012,
          )
        const arrowMat = new THREE.MeshBasicMaterial({
          color: COLORS.edge,
          transparent: true,
          opacity: ARROW_OPACITY[0],
          polygonOffset: true,
          polygonOffsetFactor: -3,
          polygonOffsetUnits: -3,
        })
        const arrows = flatMesh(arr, arrowMat)
        arrows.name = `arrows-${e.id}`
        arrows.receiveShadow = false
        arrows.position.x = baseX
        bed.add(arrows)
        conv.arrows = {
          obj: arrows,
          baseX,
          mat: arrowMat,
          from: new THREE.Color(COLORS.edge),
          to: new THREE.Color(COLORS.flowArrowRun),
        }
      }
      conveyors.push(conv)
      // 클릭 판정: 컨베이어 윗면 위 (누르면 그 컨베이어를 움직이는 설비 카드, 없으면 구역 카드)
      const hit = new THREE.Mesh(new THREE.BoxGeometry(e.w, 1.2, BED_W), hitMat)
      hit.position.set(baseX + e.w / 2, BED_H / 2 + 0.6, 0)
      hit.userData.conveyorZoneId = e.id
      bed.add(hit)
      hits.push(hit)
    }
  }
  return { conveyors, hits }
}

// 컨베이어 설비(Q-CV1 등) 상태 표지: 그 설비가 움직이는 구역들의 가운데, 컨베이어 북쪽 위에 띄운다.
// 글자·색은 FactoryScene이 driverText로 바꾼다. → [{ id, obj, el }]
function buildConveyorSigns(S, group) {
  const zonesOf = new Map()
  for (const [zid, ids] of conveyorDrivers(S))
    for (const id of ids) zonesOf.set(id, [...(zonesOf.get(id) || []), zid])
  const signs = []
  for (const [id, zids] of zonesOf) {
    const es = zids.map((z) => S.zoneById[z]).filter(Boolean)
    const run = S.RUN_OF.get(es[0]?.id)
    if (!run) continue
    const x0 = Math.min(...es.map((e) => e.x))
    const x1 = Math.max(...es.map((e) => e.x + e.w))
    const p = S.toWorld((x0 + x1) / 2, run.cy - BED_W / 2)
    const { obj, el } = makeLabel('fs-cv', 0.5, 1)
    el.dataset.equip = id
    obj.position.set(p.x, BED_H + 1.6, p.z)
    group.add(obj)
    signs.push({ id, obj, el })
  }
  return signs
}

// 사각형 e를 u 방향으로 빠져나가는 점 (레이아웃 좌표)
function rectExit(e, u) {
  const c = { x: e.x + e.w / 2, y: e.y + e.d / 2 }
  const tx = u.x ? e.w / 2 / Math.abs(u.x) : Infinity
  const ty = u.y ? e.d / 2 / Math.abs(u.y) : Infinity
  const t = Math.min(tx, ty)
  return { x: c.x + u.x * t, y: c.y + u.y * t }
}

// 흐름 순서대로 이웃 구역 사이에 화살표. 같은 컨베이어 구간이면 컨베이어 위, 아니면 바닥 틈
function flowArrows(S, paint, mark, flow) {
  for (let i = 0; i < flow.length - 1; i++) {
    const a = S.zoneById[flow[i]]
    const b = S.zoneById[flow[i + 1]]
    if (!a || !b) continue
    const dx = b.x + b.w / 2 - (a.x + a.w / 2)
    const dy = b.y + b.d / 2 - (a.y + a.d / 2)
    const len = Math.hypot(dx, dy)
    if (len < 1e-4) continue
    const u = { x: dx / len, y: dy / len }
    const pa = rectExit(a, u)
    const pb = rectExit(b, { x: -u.x, y: -u.y })
    const mid = { x: (pa.x + pb.x) / 2, y: (pa.y + pb.y) / 2 }
    const sameRun = S.RUN_OF.get(a.id) && S.RUN_OF.get(a.id) === S.RUN_OF.get(b.id)
    if (sameRun) {
      // 같은 컨베이어 위는 구역별로 흐르는 화살표(buildLineBeds)가 대신한다 (T3-59)
    } else {
      const gap = Math.hypot(pb.x - pa.x, pb.y - pa.y)
      if (gap > 0.6) arrow(S.toWorld, paint, mid, u, Math.min(1.4, gap * 0.7), LINE_Y)
    }
  }
}

// ---------- 설비 종류별 모양 (설비 가운데를 원점으로 한 지역 좌표) ----------

// 단순 로봇 팔: 받침(원기둥 2단) + 아래팔 + 윗팔. 팔 끝이 (tx, tz)를 향한다
function robotArm(parent, M, x, z, reach, tx = 0, tz = 0) {
  const g = new THREE.Group()
  g.position.set(x, 0, z)
  g.rotation.y = Math.atan2(z - tz, tx - x)
  cylinder(g, M, 0.55, 0.45, 0, 0, 0)
  cylinder(g, M, 0.38, 0.5, 0, 0.45, 0)
  const lower = new THREE.Group()
  lower.position.y = 0.95
  lower.rotation.z = -0.35
  g.add(lower)
  box(lower, M, 0.34, reach, 0.34, 0, 0, 0)
  const upper = new THREE.Group()
  upper.position.y = reach
  upper.rotation.z = -1.5
  lower.add(upper)
  box(upper, M, 0.28, reach * 0.85, 0.28, 0, 0, 0)
  box(upper, M, 0.22, 0.35, 0.22, 0, reach * 0.85, 0)
  parent.add(g)
}

// 작업대: 상판 + 다리 4개
function bench(parent, M, x, z, len = 3.2, depth = 1.0, top = 0.84) {
  box(parent, M, len, 0.06, depth, x, top, z)
  for (const lx of [-len / 2 + 0.1, len / 2 - 0.1]) {
    for (const lz of [-depth / 2 + 0.08, depth / 2 - 0.08])
      box(parent, M, 0.06, top, 0.06, x + lx, 0, z + lz, false)
  }
}

// 펜스 한 변. along = 'x'(동서) | 'z'(남북), fixed = 반대 축 위치, gaps = [{ c, w }] 입구
function fenceRun(g, M, along, fixed, len, gaps) {
  const cuts = gaps.map((q) => [q.c - q.w / 2, q.c + q.w / 2]).sort((p, q) => p[0] - q[0])
  let s = -len / 2
  for (const [g0, g1] of [...cuts, [len / 2, len / 2]]) {
    const e = Math.min(g0, len / 2)
    if (e - s > 0.05) {
      const mid = (s + e) / 2
      if (along === 'x') box(g, M, e - s, FENCE_H, 0.06, mid, 0, fixed)
      else box(g, M, 0.06, FENCE_H, e - s, fixed, 0, mid)
    }
    s = Math.max(s, g1)
  }
}

// 셀 설비 1대 (구역 가운데 기준 x 위치, 차체 받침은 x = 0). 설비 이름으로 모양을 고른다
function buildCellUnit(g, M, u, x, e) {
  const reach = Math.min(2.6, e.h * 0.55)
  const side = x < 0 ? 1 : -1 // 차체(가운데) 쪽 방향
  const n = u.name || ''
  if (n.includes('갠트리')) {
    const gx = x + side * 1.2
    const half = 2.4
    for (const sx of [-1.4, 1.4])
      for (const sz of [-half, half]) box(g, M, 0.25, e.h, 0.25, gx + sx, 0, sz)
    for (const sz of [-half, half]) box(g, M, 3.05, 0.25, 0.25, gx, e.h - 0.25, sz)
    box(g, M, 0.3, 0.25, half * 2 + 0.25, gx + side * 1.4, e.h - 0.25, 0)
    box(g, M, 0.9, 0.3, 1.6, gx + side * 0.6, e.h - 1.1, 0)
    box(g, M, 0.12, 0.8, 0.12, gx + side * 0.6, e.h - 0.85, 0, false)
    return
  }
  if (n.includes('시험기')) {
    box(g, M, 1.0, 1.9, 1.4, x, 0, -1.6)
    box(g, M, 1.6, 0.15, 2.2, x - side * 0.2, 0, 1.2)
    box(g, M, 0.1, 1.2, 0.1, x + side * 0.4, 0.15, 0.6, false)
    return
  }
  robotArm(g, M, x, -0.6, reach, 0, 0)
  if (n.includes('시트 투입')) {
    box(g, M, 1.6, 0.25, 1.2, x, 0, 1.8)
    for (const dx of [-0.4, 0.4]) {
      box(g, M, 0.6, 0.35, 0.8, x + dx, 0.25, 1.8)
      box(g, M, 0.6, 0.6, 0.15, x + dx, 0.6, 2.15)
    }
  } else if (n.includes('툴 체인저')) {
    box(g, M, 0.6, 1.2, 2.2, x - side * 1.3, 0, 1.4)
    for (const dz of [-0.75, -0.25, 0.25, 0.75])
      cylinder(g, M, 0.12, 0.35, x - side * 1.3, 1.2, 1.4 + dz)
  } else if (n.includes('너트러너')) {
    box(g, M, 0.8, 1.3, 0.7, x, 0, 2.0)
    box(g, M, 1.0, 0.7, 0.6, x - side * 0.2, 0, -2.4)
  } else if (n.includes('램프 장착')) {
    const rack = box(g, M, 1.8, 0.08, 1.2, x - side * 0.2, 0.7, 1.9)
    rack.rotation.x = -0.35
    box(g, M, 0.1, 0.7, 1.0, x - side * 0.2, 0, 1.9, false)
  }
}

// 셀(라인 위 로봇 공정, 사양별 셀, 검사 로봇): 낮은 펜스(정차 지점 앞 입구, 라인 셀은 컨베이어 통로) + 설비
function buildCell(S, g, M, e) {
  const W = e.w - 0.8
  const D = e.d - 0.8
  const onLine = S.RUN_OF.has(e.id)
  const docks = docksOf(S, e)
  const gate = 3.2
  const lineGap = onLine ? [{ c: 0, w: BED_W + 0.6 }] : []
  fenceRun(
    g,
    M,
    'x',
    -D / 2,
    W,
    docks.filter((k) => k.north).map((k) => ({ c: k.lx, w: gate })),
  )
  fenceRun(
    g,
    M,
    'x',
    D / 2,
    W,
    docks.filter((k) => !k.north).map((k) => ({ c: k.lx, w: gate })),
  )
  fenceRun(g, M, 'z', -W / 2, D, lineGap)
  fenceRun(g, M, 'z', W / 2, D, lineGap)

  const reach = Math.min(2.6, e.h * 0.55)
  const units = S.unitsOfZone(e.id)
  if (onLine) {
    // 컨베이어 양옆에서 차체를 향한 로봇. 설비가 2대(로봇 + 작업대)면 서쪽 로봇 · 동쪽 작업대
    const rz = BED_W / 2 + 1.6
    if (units.length >= 2) {
      const xr = unitLocalX(e, 0, 2)
      robotArm(g, M, xr, -rz, reach, xr, 0)
      robotArm(g, M, xr, rz, reach, xr, 0)
      const xb = unitLocalX(e, 1, 2)
      for (const s of [-1, 1]) bench(g, M, xb, s * (BED_W / 2 + 1.7), 2.6)
    } else {
      const xs = e.w >= 15 ? [-e.w * 0.2, e.w * 0.2] : [0]
      for (const x of xs) {
        robotArm(g, M, x, -rz, reach, x, 0)
        robotArm(g, M, x, rz, reach, x, 0)
      }
    }
  } else {
    // 사양별 셀: 가운데 차체 받침 + ① 서쪽 · ② 동쪽 설비
    box(g, M, 4.6, JIG_H, 2.4, 0, 0, 0)
    units.forEach((u) => buildCellUnit(g, M, u, unitLocalX(e, u.slot, units.length), e))
  }
}

// 차체 리프터: 컨베이어 양옆 기둥 4개 + 들어 올리는 팔 + 사람 작업대
function buildLifter(g, M, e) {
  const half = BED_W / 2 + 0.7
  for (const x of [-2.6, 2.6]) {
    for (const s of [-1, 1]) {
      box(g, M, 0.45, e.h, 0.45, x, 0, s * half)
      box(g, M, 0.3, 0.2, 1.0, x, 1.0, s * (half - 0.6))
    }
  }
  for (const s of [-1, 1]) box(g, M, 5.65, 0.3, 0.3, 0, e.h - 0.3, s * half)
  for (const s of [-1, 1]) bench(g, M, e.w * 0.3, s * (BED_W / 2 + 1.9), 2.6)
}

// 프레임형 설비(외관 비전): 컨베이어를 감싸는 문 모양 틀 여러 개 + 위 보 + 카메라 상자
function buildFrame(g, M, e) {
  const span = Math.min(e.d * 0.6, 6)
  const len = e.w * 0.7
  const n = Math.max(2, Math.round(len / 2.5) + 1)
  const p = 0.25
  for (let i = 0; i < n; i++) {
    const x = -len / 2 + (i * len) / (n - 1)
    for (const s of [-1, 1]) {
      box(g, M, p, e.h, p, x, 0, (s * span) / 2)
      box(g, M, 0.3, 0.25, 0.35, x, e.h * 0.6, s * (span / 2 - 0.3))
    }
    box(g, M, p, p, span + p, x, e.h - p, 0)
  }
  for (const s of [-1, 1]) box(g, M, len, 0.2, 0.2, 0, e.h - 0.2, (s * span) / 2)
}

// 사람 작업 구역
function buildManual(S, g, M, e) {
  if (e.zoneType === '키팅') {
    // 키팅대: 작업대 2열 + 선반
    const n = 3
    const len = (e.w - 2) / n - 0.6
    for (let i = 0; i < n; i++) {
      const x = -e.w / 2 + 1 + (i + 0.5) * ((e.w - 2) / n)
      bench(g, M, x, -0.2, len, 1.2, 0.85)
      bench(g, M, x, 2.0, len, 1.2, 0.85)
    }
    for (const x of [-e.w / 4, e.w / 4]) box(g, M, e.w / 2 - 2, e.h, 0.6, x, 0, -e.d / 2 + 0.6)
    return
  }
  if (S.RUN_OF.has(e.id)) {
    // 라인 위 사람 공정: 컨베이어 양옆 작업대 + 가운데 조명 문틀
    for (const s of [-1, 1]) {
      for (const x of [-e.w * 0.25, e.w * 0.25]) bench(g, M, x, s * (BED_W / 2 + 1.7))
    }
    const pz = BED_W / 2 + 0.6
    for (const s of [-1, 1]) box(g, M, 0.2, e.h, 0.2, 0, 0, s * pz)
    box(g, M, 0.2, 0.2, pz * 2 + 0.2, 0, e.h - 0.2, 0)
    return
  }
  for (const x of [-e.w / 4, 0, e.w / 4]) bench(g, M, x, 0)
}

// 롤러 컨베이어(투입·버퍼·출고): 양쪽 레일 + 다리 + 롤러(한 덩어리). x 방향으로 흐름
function buildConveyor(S, g, M, e) {
  const Lc = e.w - 1
  const B = Math.min(3, e.d * 0.4)
  const top = e.h
  for (const s of [-1, 1]) {
    box(g, M, Lc, 0.22, 0.12, 0, top - 0.22, (s * B) / 2)
    for (let x = -Lc / 2 + 0.3; x <= Lc / 2; x += 2)
      box(g, M, 0.12, top - 0.22, 0.12, x, 0, (s * B) / 2, false)
  }
  const rollers = []
  for (let x = -Lc / 2 + 0.2; x <= Lc / 2 - 0.2; x += 0.4) {
    const r = new THREE.CylinderGeometry(0.06, 0.06, B - 0.1, 10)
    r.rotateX(Math.PI / 2)
    r.translate(x, top - 0.1, 0)
    rollers.push(r)
  }
  if (!rollers.length) return
  const merged = mergeGeometries(rollers)
  rollers.forEach((r) => r.dispose())
  const mesh = new THREE.Mesh(merged, M.white)
  mesh.castShadow = true
  mesh.receiveShadow = true
  g.add(mesh)
}

// 부품창고: 랙 2열(격자 선) + 가운데 스태커 크레인
function rackGrid(w, h, d, bay, level) {
  const p = []
  const nb = Math.max(1, Math.round(w / bay))
  const nl = Math.max(1, Math.round(h / level))
  for (const z of [d / 2 + 0.01, -d / 2 - 0.01]) {
    for (let i = 1; i < nb; i++) {
      const x = -w / 2 + (i * w) / nb
      p.push(x, 0, z, x, h, z)
    }
    for (let j = 1; j < nl; j++) {
      const y = (j * h) / nl
      p.push(-w / 2, y, z, w / 2, y, z)
    }
  }
  for (const x of [w / 2 + 0.01, -w / 2 - 0.01]) {
    for (let j = 1; j < nl; j++) {
      const y = (j * h) / nl
      p.push(x, y, -d / 2, x, y, d / 2)
    }
  }
  const geo = new THREE.BufferGeometry()
  geo.setAttribute('position', new THREE.Float32BufferAttribute(p, 3))
  return geo
}

function buildRack(S, g, M, e) {
  const rowD = 2.4
  const w = e.w - 1
  for (const s of [-1, 1]) {
    const z = s * (e.d / 2 - 0.3 - rowD / 2)
    const block = box(g, M, w, e.h, rowD, 0, 0, z)
    const grid = new THREE.LineSegments(rackGrid(w, e.h, rowD, 2.4, 1.5), M.edge)
    grid.position.y = -e.h / 2
    block.add(grid)
  }
  box(g, M, w, 0.12, 0.25, 0, 0, 0, false)
  box(g, M, w, 0.15, 0.25, 0, e.h - 0.15, 0)
  box(g, M, 0.4, e.h - 0.15, 0.4, -w * 0.2, 0, 0)
  box(g, M, 1.0, 0.5, 0.9, -w * 0.2, 2.4, 0)
}

// 설비 종류(equip_type)로 모양 고르기. 리프터 구역은 리프터 모양
function builderOf(S, e) {
  const units = S.unitsOfZone(e.id)
  if (e.kind === 'lift' && units.some((u) => /리프터/.test(u.type || u.name || '')))
    return (S2, g, M) => buildLifter(g, M, e)
  switch (e.kind) {
    case 'rack':
      return buildRack
    case 'cell':
      return buildCell
    case 'lift':
      return (S2, g, M) => buildFrame(g, M, e)
    case 'manual':
      return buildManual
    case 'conveyor':
      return buildConveyor
    default:
      return null // pad: 충전 패드는 buildChargers에서 슬롯 위치에 그린다
  }
}

// 생산 구역이 아닌 곳(창고·키팅·충전)의 이름 라벨. 생산 구역 이름·상태는 zoneStatus.js가 띄운다
function zoneLabel(e) {
  const { obj, el } = makeLabel('fs-eq-label', 0.5, 1)
  const name = document.createElement('span')
  name.className = 'fs-eq-name'
  name.textContent = e.label
  el.appendChild(name)
  if (e.sub) {
    const sub = document.createElement('span')
    sub.className = 'fs-eq-sub'
    sub.textContent = e.sub
    el.appendChild(sub)
  }
  if (e.kind === 'pad') obj.position.set(0, 1.2, e.d / 2 - 1.2)
  else obj.position.set(0, e.h + 0.8, 0)
  return obj
}

function trafficLabel(S, z) {
  const { obj, el } = makeLabel('fs-int', 0.5, 0)
  el.textContent = z.id
  const w = S.toWorld(z.rect.x + z.rect.w / 2, z.rect.y + z.rect.d)
  obj.position.set(w.x, 0.1, w.z + 0.2)
  return obj
}

export function buildFactory(S) {
  const M = createMaterials()
  const group = new THREE.Group()
  group.name = 'factory'

  const paint = [] // 바닥 흰 선
  const mark = [] // 컨베이어 위 화살표
  buildFloor(S, group, M, paint)
  flowArrows(S, paint, mark, S.MAIN_FLOW)
  flowArrows(S, paint, mark, S.INSPECTION_FLOW)
  if (paint.length) group.add(flatMesh(paint, M.paint))
  if (mark.length) group.add(flatMesh(mark, M.mark))

  buildChargers(S, group, M)
  const { conveyors, hits: conveyorHits } = buildLineBeds(S, group, M)

  const hitMat = new THREE.MeshBasicMaterial({ visible: false })
  const zoneHits = []
  const chargerHits = [] // 충전 구역 클릭 판정 (userData.chargerZoneId) → 충전소 카드
  const zoneMats = {}
  const production = new Set(S.PRODUCTION_ZONES)
  for (const e of S.ZONES) {
    // 구역마다 흰 재질을 따로 둔다 → 설비 상태 색을 구역 단위로 바꿀 수 있게
    const Mz = { ...M, white: M.white.clone() }
    zoneMats[e.id] = Mz.white
    const c = S.toWorld(e.x + e.w / 2, e.y + e.d / 2)
    const g = new THREE.Group()
    g.name = e.id
    g.position.set(c.x, 0, c.z)
    const base = box(g, Mz, e.w, 0.04, e.d, 0, 0, 0)
    base.castShadow = false
    const build = builderOf(S, e)
    if (build) build(S, g, Mz, e)
    if (production.has(e.id)) {
      // 클릭 판정용 투명 상자 (구역 전체)
      const hh = Math.max(e.h, 2)
      const hit = new THREE.Mesh(new THREE.BoxGeometry(e.w, hh, e.d), hitMat)
      hit.position.y = hh / 2
      hit.userData.zoneId = e.id
      g.add(hit)
      zoneHits.push(hit)
    } else {
      g.add(zoneLabel(e))
      if (e.kind === 'pad') {
        const hit = new THREE.Mesh(new THREE.BoxGeometry(e.w, 2, e.d), hitMat)
        hit.position.y = 1
        hit.userData.chargerZoneId = e.id
        g.add(hit)
        chargerHits.push(hit)
      }
    }
    group.add(g)
  }
  for (const z of S.TRAFFIC_ZONES) group.add(trafficLabel(S, z))
  group.userData.zoneHits = zoneHits
  group.userData.chargerHits = chargerHits
  group.userData.zoneMats = zoneMats
  group.userData.conveyors = conveyors
  group.userData.conveyorHits = conveyorHits
  group.userData.conveyorSigns = buildConveyorSigns(S, group)
  return group
}
