import { describe, it, expect } from 'vitest'
import * as THREE from 'three'
import { buildLayout } from '@/domain/master/adapter'
import { loadGithubSheets } from '@/domain/master/__tests__/loadMaster'
import { cellKitRows } from '@/domain/kitStock'
import { createSceneLayout } from '../sceneLayout'
import { createKitStacks, kitBoxSlots, kitPadOf, KIT_BOX } from '../kitStacks'

const L = buildLayout(loadGithubSheets())
const S = createSceneLayout(L)
const pad = { x0: 0, x1: 2.6, y0: 0, y1: 2.0 }

describe('3D 셀 키트 재고', () => {
  it('상자 자리: 바닥 사각형 안, 다 차면 위로 쌓는다', () => {
    const [a] = kitBoxSlots(pad, [20])
    expect(a).toHaveLength(20)
    for (const s of a) {
      expect(s.x - KIT_BOX.w / 2).toBeGreaterThanOrEqual(pad.x0 - 1e-9)
      expect(s.x + KIT_BOX.w / 2).toBeLessThanOrEqual(pad.x1 + 1e-9)
      expect(s.y + KIT_BOX.d / 2).toBeLessThanOrEqual(pad.y1 + 1e-9)
    }
    expect(a[0].z).toBe(0)
    expect(a.at(-1).z).toBeGreaterThan(0) // 한 층에 다 안 들어감 → 쌓임
  })
  it('키트가 여럿이면 띠를 나눠 겹치지 않는다 (S4)', () => {
    const [k1, k2, k3] = kitBoxSlots(pad, [1, 3, 1])
    const maxX1 = Math.max(...k1.map((s) => s.x))
    expect(Math.min(...k2.map((s) => s.x))).toBeGreaterThan(maxX1)
    expect(Math.min(...k3.map((s) => s.x))).toBeGreaterThan(Math.max(...k2.map((s) => s.x)))
    expect(kitBoxSlots(pad, [0, null, -3])).toEqual([[], [], []])
  })
  it('셀마다 도킹 자리가 있고, 재고만큼 상자·표지를 만든다', () => {
    for (const c of L.CELL_IDS) expect(kitPadOf(S, c)).not.toBeNull()
    const root = new THREE.Group()
    let picked = null
    const ks = createKitStacks(root, S, (id) => (picked = id))
    const live = {
      'S2|KIT-S2': { zoneId: 'S2', kitCode: 'KIT-S2', qty: 2, maxQty: 8, reorderPoint: 3 },
      'S4|KIT-S2': { zoneId: 'S4', kitCode: 'KIT-S2', qty: 0, maxQty: 6, reorderPoint: 2 },
    }
    ks.update(cellKitRows(L, live))
    const meshes = []
    ks.group.traverse((o) => o.isMesh && meshes.push(o))
    expect(meshes).toHaveLength(2)
    const labels = []
    ks.group.traverse((o) => o.element && labels.push(o.element))
    const s2 = labels.find((e) => e.title.startsWith('S2'))
    expect(s2.textContent).toContain('2/8')
    expect(s2.querySelector('.is-warning')).not.toBeNull() // 재주문점 이하
    const s4 = labels.find((e) => e.title.startsWith('S4'))
    expect(s4.querySelectorAll('.fs-kit-chip')).toHaveLength(3)
    expect(s4.querySelector('.is-critical').textContent).toContain('S2 0/6')
    s2.click()
    expect(picked).toBe('S2')
    // 수량이 바뀌면 상자 수도 바뀜
    ks.update(cellKitRows(L, { ...live, 'S2|KIT-S2': { ...live['S2|KIT-S2'], qty: 5 } }))
    const after = []
    ks.group.traverse((o) => o.isMesh && after.push(o))
    expect(after).toHaveLength(5)
    ks.dispose()
    expect(root.children).toHaveLength(0)
  })
})
