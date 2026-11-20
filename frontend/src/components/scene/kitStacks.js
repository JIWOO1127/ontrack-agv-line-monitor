// 3D 셀 키트 재고: 셀 키트 도킹 자리(바닥 사각형, buildFactory KIT_PAD) 위에 재고 수만큼 키트 상자를 쌓고,
// 위에 작은 표지(키트별 수량/최대)를 띄운다. 표지를 누르면 그 셀 구역 카드(onSelect(zoneId)).
// 상자 색 = 키트 색(범례 '운송 화물'과 같음). 재주문점 이하 주황, 0 빨강 표지. 서버 값이 없으면 상자 없이 '—/최대'.
// createKitStacks(root, S, onSelect) → { update(rows), dispose() }   rows = domain/kitStock.cellKitRows 결과
import * as THREE from 'three'
import { makeLabel, setText, setClass, disposeObject } from './sceneUtil'
import { useControlLocale } from '@/domain/controlLocale'

const { t } = useControlLocale()

// 키트 도킹 자리 사각형: 도킹 노드 기준 오프셋 (레이아웃 좌표, m). buildFactory의 바닥 선과 같은 값
export const KIT_PAD = { dx0: 1.4, dx1: 4.0, dy0: -1.3, dy1: 0.7 }
export const KIT_BOX = { w: 0.55, d: 0.5, h: 0.4, gap: 0.1 }

/**
 * 상자 자리 계산 (순수). 키트마다 x 방향으로 띠를 나누고, 띠 안에서 격자로 놓은 뒤 위로 쌓는다.
 * @param pad {x0,y0,x1,y1} 레이아웃 좌표
 * @param counts 키트별 수량 [n, ...]
 * @returns [[{x, y, z}], ...] 키트별 상자 가운데 (z = 바닥에서 높이)
 */
export function kitBoxSlots(pad, counts) {
  const n = Math.max(1, counts.length)
  const stripW = (pad.x1 - pad.x0) / n
  const pitchX = KIT_BOX.w + KIT_BOX.gap
  const pitchY = KIT_BOX.d + KIT_BOX.gap
  const cols = Math.max(1, Math.floor(stripW / pitchX))
  const rows = Math.max(1, Math.floor((pad.y1 - pad.y0) / pitchY))
  const perLayer = cols * rows
  return counts.map((c, k) => {
    const sx = pad.x0 + stripW * k + (stripW - cols * pitchX + KIT_BOX.gap) / 2
    const sy = pad.y0 + (pad.y1 - pad.y0 - rows * pitchY + KIT_BOX.gap) / 2
    const out = []
    for (let i = 0; i < Math.max(0, c || 0); i++) {
      const layer = Math.floor(i / perLayer)
      const j = i % perLayer
      out.push({
        x: sx + (j % cols) * pitchX + KIT_BOX.w / 2,
        y: sy + Math.floor(j / cols) * pitchY + KIT_BOX.d / 2,
        z: layer * KIT_BOX.h,
      })
    }
    return out
  })
}

export function kitPadOf(S, zoneId) {
  const n = S?.nodeById?.[S?.CELL_KIT_DOCK?.[zoneId]]
  if (!n) return null
  return {
    x0: n.x + KIT_PAD.dx0,
    x1: n.x + KIT_PAD.dx1,
    y0: n.y + KIT_PAD.dy0,
    y1: n.y + KIT_PAD.dy1,
  }
}

const TONE = { empty: 'is-critical', low: 'is-warning', ok: '', unknown: 'is-unknown' }

export function createKitStacks(root, S, onSelect) {
  const group = new THREE.Group()
  group.name = 'kit-stacks'
  root.add(group)
  const geo = new THREE.BoxGeometry(KIT_BOX.w, KIT_BOX.h, KIT_BOX.d)
  const edgeGeo = new THREE.EdgesGeometry(geo)
  const mats = new Map() // color → { mat, edge }
  const matOf = (color) => {
    if (!mats.has(color)) {
      const c = new THREE.Color(color)
      mats.set(color, {
        mat: new THREE.MeshStandardMaterial({ color: c, roughness: 0.8 }),
        edge: new THREE.LineBasicMaterial({ color: c.clone().multiplyScalar(0.6) }),
      })
    }
    return mats.get(color)
  }
  const colorOf = (code) => {
    const fam = S.layout?.PARTS?.[code]?.family
    return S.layout?.PART_FAMILIES?.[fam]?.color || '#9A9A94'
  }

  const cells = new Map() // zoneId → { boxes: Group, label, chips: Map(code → el), key }
  function cellOf(zoneId) {
    if (cells.has(zoneId)) return cells.get(zoneId)
    const pad = kitPadOf(S, zoneId)
    if (!pad) return null
    const boxes = new THREE.Group()
    group.add(boxes)
    const label = makeLabel('fs-kit', 0.5, 1)
    const updateTitle = () => {
      label.el.title = t(
        `${zoneId} 키트 재고 (누르면 구역 카드)`,
        `${zoneId} kit stock (open zone details)`,
        `${zoneId} キット在庫（区画詳細を開く）`,
        `${zoneId} 套件库存（打开区域详情）`,
        `Tồn kho kit ${zoneId} (mở thẻ khu vực)`,
      )
    }
    updateTitle()
    label.el.addEventListener('pointerenter', updateTitle)
    label.el.addEventListener('click', (ev) => {
      ev.stopPropagation()
      onSelect?.(zoneId)
    })
    const w = S.toWorld((pad.x0 + pad.x1) / 2, (pad.y0 + pad.y1) / 2)
    label.obj.position.set(w.x, 1.2, w.z)
    group.add(label.obj)
    const c = { pad, boxes, label, chips: new Map(), key: '' }
    cells.set(zoneId, c)
    return c
  }

  function update(rows) {
    const byCell = new Map()
    for (const r of rows || []) {
      if (!byCell.has(r.zoneId)) byCell.set(r.zoneId, [])
      byCell.get(r.zoneId).push(r)
    }
    for (const [zoneId, list] of byCell) {
      const c = cellOf(zoneId)
      if (!c) continue
      const key = list.map((r) => `${r.kitCode}:${r.qty}`).join('|')
      if (key !== c.key) {
        c.key = key
        // 상자 다시 놓기
        c.boxes.clear() // 상자는 공용 geometry·재질이라 dispose하지 않는다
        const slots = kitBoxSlots(
          c.pad,
          list.map((r) => r.qty ?? 0),
        )
        let top = 0
        list.forEach((r, k) => {
          const { mat, edge } = matOf(colorOf(r.kitCode))
          for (const s of slots[k]) {
            const w = S.toWorld(s.x, s.y)
            const m = new THREE.Mesh(geo, mat)
            m.position.set(w.x, 0.06 + s.z + KIT_BOX.h / 2, w.z)
            m.castShadow = true
            m.add(new THREE.LineSegments(edgeGeo, edge))
            c.boxes.add(m)
            top = Math.max(top, s.z + KIT_BOX.h)
          }
        })
        c.label.obj.position.y = Math.max(1.2, top + 0.7)
      }
      // 표지 글자 (키트별 한 칩)
      for (const r of list) {
        let el = c.chips.get(r.kitCode)
        if (!el) {
          el = document.createElement('span')
          el.dataset.kit = r.kitCode
          const dot = document.createElement('i')
          dot.style.background = colorOf(r.kitCode)
          el.appendChild(dot)
          el.appendChild(document.createElement('b'))
          c.label.el.appendChild(el)
          c.chips.set(r.kitCode, el)
        }
        const short = list.length > 1 ? String(r.kitCode).replace(/^KIT-/, '') + ' ' : '키트 '
        const inbound = r.inboundQty ? ` +${r.inboundQty}` : ''
        setText(el.lastChild, `${short}${r.qty ?? '—'}/${r.maxQty}${inbound}`)
        setClass(el, ['fs-kit-chip', TONE[r.level]].filter(Boolean).join(' '))
      }
    }
  }

  function dispose() {
    for (const c of cells.values()) c.label.el.remove()
    root.remove(group)
    disposeObject(group)
    geo.dispose()
    edgeGeo.dispose()
    for (const { mat, edge } of mats.values()) {
      mat.dispose()
      edge.dispose()
    }
  }

  return { update, dispose, group }
}
