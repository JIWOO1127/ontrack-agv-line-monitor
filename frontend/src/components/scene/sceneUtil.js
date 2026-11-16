// 3D 화면 공용 도우미: 시간 글자(m:ss), CSS2D 라벨 만들기, three 객체 정리(dispose).

import { CSS2DObject } from 'three/addons/renderers/CSS2DRenderer.js'

// 초 → "1:12". 음수는 "−1:15" (마이너스 기호 U+2212). 값이 없으면 "—"
export function fmtMmss(sec) {
  if (sec == null || !Number.isFinite(sec)) return '—'
  const s = Math.floor(Math.abs(sec))
  const text = `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`
  return sec < 0 && s > 0 ? `−${text}` : text
}

// CSS2D 라벨. (cx, cy) = 3D 점이 라벨 상자의 어디에 오는지 (0.5, 1 = 라벨 아래 가운데 → 점 위에 뜸)
export function makeLabel(className, cx = 0.5, cy = 1) {
  const el = document.createElement('div')
  el.className = className
  const obj = new CSS2DObject(el)
  obj.center.set(cx, cy)
  return { obj, el }
}

// 글자를 바뀔 때만 넣는다 (매 프레임 DOM 쓰기 방지)
export function setText(el, text) {
  if (el.textContent !== text) el.textContent = text
}

export function setClass(el, cls) {
  if (el.className !== cls) el.className = cls
}

// 하위 객체의 geometry·material·texture를 정리하고 CSS2D 라벨 DOM도 지운다
export function disposeObject(root) {
  root.traverse((o) => {
    if (o.isCSS2DObject) o.element.remove()
    if (o.geometry) o.geometry.dispose()
    const mats = Array.isArray(o.material) ? o.material : o.material ? [o.material] : []
    for (const m of mats) {
      if (m.map) m.map.dispose()
      m.dispose()
    }
  })
}
