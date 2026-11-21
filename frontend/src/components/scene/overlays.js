// 3D 위에 겹쳐 그리는 표시: 선택 AGV(바닥 링·남은 경로 점선·목적지 핀·경로 정보 없음 이유), 열린 경보 위치(주황·빨강 링 + 제목).
// 정상 상태에서는 아무것도 그리지 않는다. 경보 표시만 빨강/주황을 쓴다.
// createOverlays(root, S, onAlarm) → { update({ agv, view, route, marks }, timeSec), dispose() }
//   경보 위치 이름표를 누르면 onAlarm(경보 id) — 서랍에서 그 경보를 보여 준다 (T3-81)

import * as THREE from 'three'
import { COLORS, agvColor } from './colors'
import { makeLabel, setText, setClass, disposeObject } from './sceneUtil'
import { AGV_SIZE } from './agvMesh'
import { etaLabel } from './sceneLayout'
import { useControlLocale } from '@/domain/controlLocale'

const { t } = useControlLocale()

const MAX_DASHES = 1200 // 경로 점선 조각 최대 수 (미리 버퍼를 잡아 둠)
const DASH = 1.0
const GAP = 0.7
const ROUTE_W = 0.38 // 경로 띠 폭 (m)
const PULSE_SEC = 1.5

function flatRing(inner, outer, mat) {
  const geo = new THREE.RingGeometry(inner, outer, 64)
  geo.rotateX(-Math.PI / 2)
  const mesh = new THREE.Mesh(geo, mat)
  mesh.renderOrder = 2
  return mesh
}

function flatMaterial(color) {
  return new THREE.MeshBasicMaterial({
    color,
    side: THREE.DoubleSide,
    depthWrite: false,
    polygonOffset: true,
    polygonOffsetFactor: -4,
    polygonOffsetUnits: -4,
  })
}

// 경로 점선: 목적지 쪽에서 거꾸로 패턴을 깐다 → AGV가 움직여도 점선이 기어가 보이지 않음
function writeDashes(tw, buf, pts, y) {
  let n = 0
  let inDash = true
  let remain = DASH
  for (let i = pts.length - 1; i > 0 && n < MAX_DASHES; i--) {
    const a = pts[i]
    const b = pts[i - 1]
    const len = Math.hypot(b.x - a.x, b.y - a.y)
    if (len < 1e-4) continue
    const ux = (b.x - a.x) / len
    const uy = (b.y - a.y) / len
    const px = -uy * (ROUTE_W / 2)
    const py = ux * (ROUTE_W / 2)
    let s = 0
    while (len - s > 1e-6 && n < MAX_DASHES) {
      const step = Math.min(remain, len - s)
      if (inDash) {
        const p = tw(a.x + ux * s, a.y + uy * s)
        const q = tw(a.x + ux * (s + step), a.y + uy * (s + step))
        const o = n * 18
        buf.set([p.x + px, y, p.z + py, p.x - px, y, p.z - py, q.x + px, y, q.z + py], o)
        buf.set([q.x + px, y, q.z + py, p.x - px, y, p.z - py, q.x - px, y, q.z - py], o + 9)
        n++
      }
      s += step
      remain -= step
      if (remain <= 1e-6) {
        inDash = !inDash
        remain = inDash ? DASH : GAP
      }
    }
  }
  return n * 6
}

export function createOverlays(root, S, onAlarm = () => {}) {
  const tw = S.toWorld
  const group = new THREE.Group()
  group.name = 'overlays'
  root.add(group)

  // ---------- 1) 선택 AGV: 바닥 링 + 남은 경로 + 목적지 ----------
  const selMat = flatMaterial('#000000')
  const selRing = flatRing(1, 1.08, selMat)
  selRing.visible = false
  group.add(selRing)

  const routeBuf = new Float32Array(MAX_DASHES * 18)
  const routeGeo = new THREE.BufferGeometry()
  routeGeo.setAttribute(
    'position',
    new THREE.BufferAttribute(routeBuf, 3).setUsage(THREE.DynamicDrawUsage),
  )
  const route = new THREE.Mesh(routeGeo, selMat)
  route.frustumCulled = false
  route.renderOrder = 2
  route.visible = false
  group.add(route)

  const dest = new THREE.Group()
  dest.visible = false
  dest.add(flatRing(0.5, 0.78, selMat))
  const poleMat = new THREE.MeshStandardMaterial({ color: '#000000', roughness: 0.7 })
  const pole = new THREE.Mesh(new THREE.CylinderGeometry(0.05, 0.05, 2.2, 8), poleMat)
  pole.position.y = 1.1
  dest.add(pole)
  const head = new THREE.Mesh(new THREE.CylinderGeometry(0.22, 0.22, 0.12, 20), poleMat)
  head.position.y = 2.25
  dest.add(head)
  const destLabel = makeLabel('fs-dest', 0.5, 1)
  destLabel.obj.position.y = 2.6
  dest.add(destLabel.obj)
  group.add(dest)
  // 일하는 중인데 목적지를 모를 때: AGV 옆에 이유 (T3-80)
  const missLabel = makeLabel('fs-dest fs-route-missing', 0, 0.5)
  missLabel.obj.visible = false
  group.add(missLabel.obj)
  let selColor = ''

  // ---------- 2) 경보 위치 (key마다 하나, 필요할 때 만든다) ----------
  const levelMat = {
    CRITICAL: flatMaterial(COLORS.critical),
    WARNING: flatMaterial(COLORS.warning),
  }
  const alarmMarks = new Map() // key → { ring, label }
  function alarmMark(m) {
    let a = alarmMarks.get(m.key)
    if (a) return a
    const w = tw(m.x, m.y)
    const ring = flatRing(1.7, 2.0, levelMat.WARNING)
    ring.position.set(w.x, 0.03, w.z)
    const label = makeLabel('fs-alarm', 1, 0) // 링 왼쪽 아래 (위로 뜨는 태그와 겹치지 않게)
    label.obj.position.set(w.x - 1.8, 0.2, w.z)
    group.add(ring, label.obj)
    a = { ring, label, focusId: null }
    label.el.addEventListener('click', (ev) => {
      ev.stopPropagation()
      if (a.focusId != null) onAlarm(a.focusId)
    })
    alarmMarks.set(m.key, a)
    return a
  }

  // ctx = { agv(store 값), view(agvMesh 객체), route(sceneLayout.agvRoute 결과|null), marks(alertMarks 결과) }
  function update(ctx, time) {
    // 1) 선택 AGV
    const { agv, view: v } = ctx
    if (!agv || !v) {
      selRing.visible = route.visible = dest.visible = missLabel.obj.visible = false
    } else {
      const color = agvColor(v.kind)
      if (color !== selColor) {
        selColor = color
        selMat.color.set(color)
        poleMat.color.set(color)
      }
      const A = AGV_SIZE[v.kind] || AGV_SIZE.PART
      const here = tw(v.x, v.y)
      selRing.position.set(here.x, 0.03, here.z)
      selRing.scale.setScalar(A.L / 2 + 0.7)
      selRing.visible = true

      const r = ctx.route
      const count = r && r.points.length > 1 ? writeDashes(tw, routeBuf, r.points, 0.04) : 0
      routeGeo.attributes.position.needsUpdate = true
      routeGeo.setDrawRange(0, count)
      route.visible = count > 0

      const end = r?.destNodeId ? S.nodeById[r.destNodeId] : null
      dest.visible = !!end
      if (end) {
        const w = tw(end.x, end.y)
        dest.position.set(w.x, 0.03, w.z)
        // 싣으러 가는 중이면 출발지(싣는 곳), 그 뒤로는 도착지(내릴 곳) (T3-80)
        // 도착은 AGV 카드와 같은 시각(task를 받은 시각 + eta_s). 매 프레임 지금 시각과 비교해 '지남'을 붙인다
        const eta = r.leg === 'PICKUP' ? '' : etaLabel(r, Date.now())
        const legText =
          r.leg === 'PICKUP'
            ? t('싣는 곳', 'Pickup', '積込場所', '装载点', 'Điểm nhận hàng')
            : t('내릴 곳', 'Drop-off', '荷下ろし先', '卸载点', 'Điểm giao hàng')
        setText(destLabel.el, `${legText}: ${r.destLabel}${eta ? ` · ${eta}` : ''}`)
      }
      missLabel.obj.visible = !!r?.missing
      if (r?.missing) {
        missLabel.obj.position.set(here.x + A.L / 2 + 1, 0.6, here.z)
        setText(missLabel.el, r.missing)
      }
    }

    // 2) 경보 위치
    const byKey = new Map((ctx.marks || []).map((m) => [m.key, m]))
    for (const m of byKey.values()) alarmMark(m)
    const pulse = 1 + 0.2 * (0.5 - 0.5 * Math.cos((2 * Math.PI * time) / PULSE_SEC))
    for (const [key, a] of alarmMarks) {
      const m = byKey.get(key)
      a.ring.visible = a.label.obj.visible = !!m
      if (!m) continue
      a.focusId = m.focusId ?? null
      a.ring.material = levelMat[m.level] || levelMat.WARNING
      a.ring.scale.setScalar(pulse)
      setText(a.label.el, m.rows.join('\n'))
      setClass(a.label.el, `fs-alarm ${m.level === 'CRITICAL' ? 'is-critical' : 'is-warning'}`)
    }
  }

  function dispose() {
    root.remove(group)
    disposeObject(group)
    levelMat.CRITICAL.dispose()
    levelMat.WARNING.dispose()
  }

  return { update, dispose }
}
