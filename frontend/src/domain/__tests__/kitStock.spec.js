import { describe, expect, it } from 'vitest'
import { buildLayout } from '../master/adapter'
import { loadGithubSheets } from '../master/__tests__/loadMaster'
import { cellKitRows, kitLevel } from '../kitStock'
import { mapKitStock } from '@/api/mappers'

const L = buildLayout(loadGithubSheets())

describe('셀 키트 재고', () => {
  it('단계: 0 결품, 재주문점 이하 보충, 값 없음', () => {
    expect(kitLevel(0, 3)).toBe('empty')
    expect(kitLevel(-2, 3)).toBe('empty') // 시뮬레이터는 결품을 음수로 보낼 수 있다
    expect(kitLevel(3, 3)).toBe('low')
    expect(kitLevel(4, 3)).toBe('ok')
    expect(kitLevel(null, 3)).toBe('unknown')
  })
  it('서버 값이 없으면 기준값만 (qty null)', () => {
    const rows = cellKitRows(L, {})
    expect(rows.map((r) => r.zoneId)).toEqual(L.KIT_STOCK.map((k) => k.zoneId))
    expect(rows.every((r) => r.qty === null && r.level === 'unknown')).toBe(true)
    expect(rows[0].maxQty).toBe(L.KIT_STOCK[0].max)
  })
  it('실시간 값이 오면 그 값과 단계', () => {
    const s2 = mapKitStock({
      zone_id: 'S2',
      kit_code: 'KIT-S2',
      qty: 2,
      max_qty: 8,
      reorder_point: 3,
      inbound_qty: 5,
      updated_at: '2026-11-18T10:00:00+09:00',
    })
    expect(s2).toMatchObject({ zoneId: 'S2', qty: 2, inboundQty: 5 })
    expect(mapKitStock({ qty: 1 })).toBeNull()
    const rows = cellKitRows(L, { 'S2|KIT-S2': s2 })
    const row = rows.find((r) => r.zoneId === 'S2')
    expect(row.kitName).toBeTruthy()
    expect(row).toMatchObject({ qty: 2, maxQty: 8, level: 'low', inboundQty: 5 })
    // S4는 셀 하나에 키트 세 종류 → 세 줄, 같은 키트라도 S4 재고는 따로
    expect(rows.filter((r) => r.zoneId === 'S4').map((r) => r.kitCode)).toEqual([
      'KIT-S1',
      'KIT-S2',
      'KIT-S3',
    ])
    expect(rows.find((r) => r.zoneId === 'S4' && r.kitCode === 'KIT-S2').qty).toBeNull()
  })
  it('음수 재고: 값은 그대로, 단계는 결품', () => {
    const neg = mapKitStock({
      zone_id: 'S2',
      kit_code: 'KIT-S2',
      qty: -2,
      max_qty: 8,
      reorder_point: 3,
    })
    expect(neg.qty).toBe(-2)
    const row = cellKitRows(L, { 'S2|KIT-S2': neg }).find((r) => r.zoneId === 'S2')
    expect(row).toMatchObject({ qty: -2, level: 'empty' })
  })
})
