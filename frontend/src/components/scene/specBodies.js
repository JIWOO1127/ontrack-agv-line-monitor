// 사양별 차체 모양 (T3-60). 어떤 차체를 사양 모양으로 그릴지는 sceneLayout.bodyShapeSpec
// (샤시캡은 어디서나, 나머지는 셀 작업 뒤 검사로 갈 때만).
// 색은 쓰지 않는다(원칙: 색은 이상일 때만). 모양으로만 구분한다.
// - PASSENGER 패신저: 옆 창문 줄 (2·3열 좌석 자리)
// - CARGO 카고: 운전석 창만, 짐칸은 막힘 + 뒷문 선
// - WAV: 창문 + 오른쪽 옆면 휠체어 램프(접힌 판)
// - CHASSIS 샤시캡: 운전석만, 뒤는 사다리꼴 프레임 (상부 특장은 공장 밖)
// 좌표: x = 길이(앞 = +x), y = 위, z = 폭. 바닥 y = 0. vanGeometry와 같은 크기.
import * as THREE from 'three'
import { vanGeometry } from './agvMesh'

export const SPEC_SHAPES = ['PASSENGER', 'CARGO', 'WAV', 'CHASSIS']

// 운전석(캡) 옆모습: vanGeometry 앞부분과 같은 선, 뒤는 cabLen에서 끊는다
function cabGeometry(len, width, cabLen) {
  const h = len / 2
  const back = h - cabLen
  const s = new THREE.Shape()
  s.moveTo(back, 0)
  s.lineTo(h, 0)
  s.lineTo(h, 0.62)
  s.lineTo(h - 0.65, 0.78)
  s.lineTo(h - 1.25, 1.55)
  s.lineTo(back, 1.58)
  s.closePath()
  const geo = new THREE.ExtrudeGeometry(s, { depth: width, bevelEnabled: false })
  geo.translate(0, 0, -width / 2)
  return geo
}

function addBox(g, mat, sx, sy, sz, x, y, z, edgeMat) {
  const geo = new THREE.BoxGeometry(sx, sy, sz)
  const m = new THREE.Mesh(geo, mat)
  m.position.set(x, y + sy / 2, z)
  m.castShadow = true
  if (edgeMat) m.add(new THREE.LineSegments(new THREE.EdgesGeometry(geo), edgeMat))
  g.add(m)
  return m
}

// 양옆 창문 (x0~x1 구간, 높이 y0~y1). 몸체에 붙은 얇은 판
function sideWindows(g, mat, width, x0, x1, y0 = 0.95, y1 = 1.38) {
  for (const sz of [-1, 1])
    addBox(g, mat, x1 - x0, y1 - y0, 0.02, (x0 + x1) / 2, y0, sz * (width / 2 + 0.01))
}

/**
 * 사양 차체 묶음.
 * @param spec PASSENGER | CARGO | WAV | CHASSIS (그 밖은 공통 밴)
 * @param mats { body, edge, glass, frame }
 */
export function specBodyGroup(spec, len, width, mats) {
  const g = new THREE.Group()
  g.name = `spec-${spec || 'VAN'}`
  g.userData.spec = SPEC_SHAPES.includes(spec) ? spec : null
  const h = len / 2

  if (spec === 'CHASSIS') {
    const cabLen = 1.75
    const cab = cabGeometry(len, width, cabLen)
    const m = new THREE.Mesh(cab, mats.body)
    m.castShadow = true
    m.add(new THREE.LineSegments(new THREE.EdgesGeometry(cab, 20), mats.edge))
    g.add(m)
    // 운전석 옆 창
    sideWindows(g, mats.glass, width, h - 1.2, h - 0.75, 0.95, 1.4)
    // 사다리꼴 프레임: 세로 2줄 + 가로 4줄 (상부 특장 없음)
    const fx0 = -h + 0.1
    const fx1 = h - cabLen
    const fl = fx1 - fx0
    for (const sz of [-1, 1])
      addBox(g, mats.frame, fl, 0.14, 0.14, fx0 + fl / 2, 0.36, sz * width * 0.32, mats.edge)
    for (let i = 0; i < 4; i++)
      addBox(g, mats.frame, 0.1, 0.1, width * 0.64, fx0 + 0.1 + (i * (fl - 0.2)) / 3, 0.38, 0)
    return g
  }

  const van = vanGeometry(len, width)
  const body = new THREE.Mesh(van, mats.body)
  body.castShadow = true
  body.receiveShadow = true
  body.add(new THREE.LineSegments(new THREE.EdgesGeometry(van, 20), mats.edge))
  g.add(body)

  if (spec === 'PASSENGER' || spec === 'WAV') {
    // 운전석 창 + 2·3열 창 3칸
    sideWindows(g, mats.glass, width, h - 1.2, h - 0.75)
    for (let i = 0; i < 3; i++) {
      const x1 = h - 1.4 - i * 0.95
      sideWindows(g, mats.glass, width, x1 - 0.8, x1)
    }
  }
  if (spec === 'CARGO') {
    sideWindows(g, mats.glass, width, h - 1.2, h - 0.75)
    // 뒷문 선 (가운데 세로선)
    addBox(g, mats.glass, 0.02, 1.25, 0.04, -h - 0.01, 0.15, 0)
  }
  if (spec === 'WAV') {
    // 오른쪽(-z) 옆면 휠체어 램프: 접힌 판, 몸체 밖으로 살짝
    const ramp = addBox(g, mats.frame, 1.05, 1.15, 0.06, -0.2, 0.18, -(width / 2 + 0.05), mats.edge)
    ramp.name = 'wav-ramp'
    // 휠체어 고정 표시: 램프 위 가로 줄 2개
    for (const y of [0.55, 0.95])
      addBox(g, mats.glass, 0.9, 0.04, 0.02, -0.2, y, -(width / 2 + 0.09))
  }
  return g
}

// 묶음이 만든 geometry만 정리 (재질은 함께 쓰므로 두고)
export function disposeSpecBody(g) {
  g.traverse((o) => o.geometry?.dispose())
}
