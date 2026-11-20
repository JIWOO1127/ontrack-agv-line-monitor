// 설비 상태 표시 (누르지 않아도 설비 상태가 보이게)
// - 생산 구역마다 구역 위에 작은 태그: 구역 ID + 이름 + 상태. 정상(가동)은 글자 없음, 대기는 무채색, 정지·결품·막힘 주황, 고장 빨강, 모름 회색.
//   셀은 ①② 설비 상태 점, 버퍼는 사용 칸 수. 태그를 누르면 onSelect(zoneId).
// - 구역 3D 색: 정상 흰색, DOWN 빨강, STOP·STARVED·BLOCKED 주황, UNKNOWN 회색 (buildFactory의 구역별 재질을 바꿈)
//   라인 막힘 경보(LINE_BLOCKED)가 열린 구역은 빨강 (T3-81, 색은 zoneStates의 tone을 그대로 따른다)
// - 선택 구역 테두리(진한 선), 선택 설비(셀의 ①·②) 테두리
// createZoneStatus(root, S, zoneMats, onSelect, { hostBuffer }) → { update(states, selected), dispose(), hosts }
//   hostBuffer=true(T3-81): 버퍼 구역(BF)의 이름표를 비워 두고 hosts[zoneId] 요소로 내준다. 그 안에 BF 위험 카드(bfCard.js)를 올린다.
//   이름표를 누르면 구역을 고르고, 선택이면 is-selected 클래스가 붙는다(기본 이름표와 같다). 끄면 hosts 는 비어 있다

import * as THREE from 'three'
import { COLORS, STATE_LABEL, toneColor } from './colors'
import { makeLabel, setText, setClass } from './sceneUtil'
import { uiText } from '@/components/control/displayText'
import { unitLocalX } from './sceneLayout'
import { mainBlockedTagText } from '@/domain/lineBlocked'

const CIRCLED = ['①', '②', '③', '④']
const FRAME_W = 0.28 // 선택 테두리 폭 (m)

function flatMat(color) {
  return new THREE.MeshBasicMaterial({
    color,
    side: THREE.DoubleSide,
    depthWrite: false,
    polygonOffset: true,
    polygonOffsetFactor: -4,
    polygonOffsetUnits: -4,
  })
}

// 바닥 사각 테두리 (레이아웃 좌표 x0,y0 ~ x1,y1)
function frameGeometry(tw, x0, y0, x1, y1, w, y = 0.06) {
  const p = []
  const q = (ax, az, bx, bz, cx, cz, dx, dz) =>
    p.push(ax, y, az, bx, y, bz, cx, y, cz, ax, y, az, cx, y, cz, dx, y, dz)
  const a = tw(x0, y0)
  const b = tw(x1, y1)
  q(a.x, a.z, b.x, a.z, b.x, a.z + w, a.x, a.z + w)
  q(a.x, b.z - w, b.x, b.z - w, b.x, b.z, a.x, b.z)
  q(a.x, a.z, a.x + w, a.z, a.x + w, b.z, a.x, b.z)
  q(b.x - w, a.z, b.x, a.z, b.x, b.z, b.x - w, b.z)
  const geo = new THREE.BufferGeometry()
  geo.setAttribute('position', new THREE.Float32BufferAttribute(p, 3))
  return geo
}

export function createZoneStatus(root, S, zoneMats, onSelect, options = {}) {
  const group = new THREE.Group()
  group.name = 'zone-status'
  root.add(group)

  // ---------- 1) 상태 태그 ----------
  const lineY = S.runs[0]?.cy ?? 0
  const hosts = {} // hostBuffer 일 때 카드를 올릴 이름표 요소 (zoneId → 요소)
  // 출고(검사 흐름 끝 입출 구역)는 태그 없음
  const tagZones = S.PRODUCTION_ZONES.filter(
    (id) =>
      S.zoneById[id] && !(S.zoneById[id].zoneType === '입출' && S.INSPECTION_FLOW.includes(id)),
  )
  const tags = tagZones.map((zoneId) => {
    const e = S.zoneById[zoneId]
    const units = S.unitsOfZone(zoneId).filter((u) => u.signal === 'STATUS')
    // 메인 라인 위 구역은 구역 북쪽 가장자리 위로, 그 밖은 가운데보다 조금 남쪽에서 아래로 늘어뜨린다
    const south = e.y + e.d / 2 > lineY + 1
    const isBuffer = e.zoneType === '버퍼'
    const host = isBuffer && !!options.hostBuffer
    // BF 카드는 기준점에서 오른쪽으로 비껴 선다(0.3): 위쪽 M5 이름표와 겹치지 않게
    const { obj, el } = makeLabel(host ? 'fs-bf-host' : 'fs-st', host ? 0.3 : 0.5, south ? 0 : 1)
    const c = S.toWorld(e.x + e.w / 2, south ? e.y + e.d / 2 + 1.5 : e.y + 1.2)
    obj.position.set(c.x, south ? e.h + 0.5 : e.h + 0.6, c.z)
    if (host) {
      el.addEventListener('click', (ev) => {
        ev.stopPropagation()
        onSelect(zoneId)
      })
      group.add(obj)
      hosts[zoneId] = el
      return {
        zoneId,
        units: [],
        isBuffer,
        host: true,
        el,
        stateEl: null,
        dotEls: [],
        infoEl: null,
      }
    }
    const head = document.createElement('div')
    head.className = 'fs-st-head'
    const idEl = document.createElement('span')
    idEl.className = 'fs-st-id'
    idEl.textContent = zoneId
    const nameEl = document.createElement('span')
    nameEl.className = 'fs-st-name'
    nameEl.textContent = e.name || ''
    const stateEl = document.createElement('span')
    stateEl.className = 'fs-st-state'
    head.append(idEl, nameEl, stateEl)
    el.appendChild(head)
    let dotEls = []
    let infoEl = null
    if (units.length || isBuffer) {
      const row = document.createElement('div')
      row.className = 'fs-st-row'
      dotEls = units.map((u, i) => {
        const d = document.createElement('span')
        d.className = 'fs-st-unit is-none'
        d.dataset.n = CIRCLED[i] || String(i + 1)
        d.title = u.name
        row.appendChild(d)
        return d
      })
      infoEl = document.createElement('span')
      infoEl.className = 'fs-st-info'
      row.appendChild(infoEl)
      el.appendChild(row)
    }
    el.addEventListener('click', (ev) => {
      ev.stopPropagation()
      onSelect(zoneId)
    })
    group.add(obj)
    return { zoneId, units, isBuffer, el, stateEl, dotEls, infoEl }
  })

  function updateTags(states, selected) {
    const selZone =
      selected?.kind === 'zone'
        ? selected.id
        : selected?.kind === 'equipment'
          ? S.layout?.unitById?.[selected.id]?.zoneId
          : null
    for (const t of tags) {
      if (t.host) {
        // 카드가 내용을 그린다. 선택 표시만 클래스로 (className 을 덮어쓰지 않는다)
        t.el.classList.toggle('is-selected', selZone === t.zoneId)
        continue
      }
      const z = states.get(t.zoneId)
      const state = z?.state || null
      // 메인 라인(IN·M1~M5)이 막히면 구역마다 "막힘"을 찍지 않고 첫 막힌 구역에만 "메인 라인 막힘"
      const blockedText = mainBlockedTagText(t.zoneId, (id) => states.get(id)?.state)
      setText(
        t.stateEl,
        blockedText != null
          ? uiText(blockedText)
          : state && state !== 'RUN'
            ? uiText(STATE_LABEL[state] || state)
            : '',
      )
      t.dotEls.forEach((d, i) => {
        const s = z?.units?.[t.units[i].id]
        setClass(d, `fs-st-unit ${s ? 'is-' + s.toLowerCase() : 'is-none'}`)
      })
      if (t.infoEl) {
        const cap = z?.bufferCapacity
        setText(
          t.infoEl,
          t.isBuffer && cap != null ? `${z.bufferUsed ?? 0}/${cap}${uiText('칸')}` : '',
        )
      }
      const tone = z?.tone
      setClass(
        t.el,
        ['fs-st', tone && `is-${tone}`, selZone === t.zoneId && 'is-selected']
          .filter(Boolean)
          .join(' '),
      )
    }
  }

  // ---------- 2) 구역 3D 색 ----------
  const matColor = {}
  function updateColors(states) {
    for (const [zoneId, mat] of Object.entries(zoneMats || {})) {
      const color = toneColor(states.get(zoneId)?.tone)
      if (matColor[zoneId] === color) continue
      mat.color.set(color)
      matColor[zoneId] = color
    }
  }

  // ---------- 3) 선택 구역 · 선택 설비 테두리 ----------
  const selMat = flatMat(COLORS.select)
  const zoneFrame = new THREE.Mesh(new THREE.BufferGeometry(), selMat)
  const unitFrame = new THREE.Mesh(new THREE.BufferGeometry(), selMat)
  zoneFrame.renderOrder = unitFrame.renderOrder = 3
  zoneFrame.visible = unitFrame.visible = false
  group.add(zoneFrame, unitFrame)
  let frameKey = ''
  function updateFrames(selected) {
    const unit = selected?.kind === 'equipment' ? S.layout?.unitById?.[selected.id] : null
    const z = selected?.kind === 'zone' ? selected.id : unit?.zoneId || null
    const key = `${z}|${unit?.id || ''}`
    if (key === frameKey) return
    frameKey = key
    const e = z && S.zoneById[z]
    zoneFrame.visible = !!e
    unitFrame.visible = false
    if (!e) return
    zoneFrame.geometry.dispose()
    zoneFrame.geometry = frameGeometry(
      S.toWorld,
      e.x - 0.4,
      e.y - 0.4,
      e.x + e.w + 0.4,
      e.y + e.d + 0.4,
      FRAME_W,
    )
    const count = S.unitsOfZone(z).length
    if (unit && count >= 2) {
      const cx = e.x + e.w / 2 + unitLocalX(e, unit.slot, count)
      unitFrame.geometry.dispose()
      unitFrame.geometry = frameGeometry(
        S.toWorld,
        cx - 2.4,
        e.y + 1,
        cx + 2.4,
        e.y + e.d - 1,
        FRAME_W * 0.7,
        0.07,
      )
      unitFrame.visible = true
    }
  }

  // states = sceneLayout.zoneStates 결과, selected = store.selected
  function update(states, selected) {
    updateTags(states, selected)
    updateColors(states)
    updateFrames(selected)
  }

  function dispose() {
    root.remove(group)
    for (const t of tags) t.el.remove()
    zoneFrame.geometry.dispose()
    unitFrame.geometry.dispose()
    selMat.dispose()
  }

  return { update, dispose, hosts }
}
