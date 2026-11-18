// 셀 키트 재고 표 (순수 함수). 기준정보 재고 기준(KIT_STOCK) + 실시간 재고(kitStocks).
// 서버가 아직 재고를 보내지 않으면 qty = null → 화면은 '서버 데이터 없음'과 기준값만 보인다.
// 서버 qty는 시뮬레이터 stock 그대로라 음수일 수 있다(결품 허용 정책). 음수도 empty, 막대는 0.
// level: empty(0 이하) · low(재주문점 이하) · ok · unknown(값 없음)

export function kitLevel(qty, reorderPoint) {
  if (!Number.isFinite(qty)) return 'unknown'
  if (qty <= 0) return 'empty'
  if (Number.isFinite(reorderPoint) && qty <= reorderPoint) return 'low'
  return 'ok'
}

// 키트 이름 (기준정보 키트 시트 kit_name). 없으면 빈 글자
function kitNameOf(layout, code) {
  return layout?.PARTS?.[code]?.label || ''
}

// 셀·키트마다 한 줄 (S4는 KIT-S1·S2·S3 세 줄). kitStocks 키는 'S4|KIT-S2'
export function cellKitRows(layout, kitStocks) {
  const live = kitStocks || {}
  return (layout?.KIT_STOCK || [])
    .filter((p) => p.zoneId)
    .map((p) => {
      const s = live[`${p.zoneId}|${p.kitCode ?? ''}`] || null
      const maxQty = s?.maxQty ?? p.max
      const reorderPoint = s?.reorderPoint ?? p.reorder
      const qty = Number.isFinite(s?.qty) ? s.qty : null
      return {
        zoneId: p.zoneId,
        name: layout.zoneById?.[p.zoneId]?.name || '',
        kitCode: s?.kitCode ?? p.kitCode,
        kitName: kitNameOf(layout, p.kitCode),
        qty,
        maxQty,
        reorderPoint,
        inboundQty: s?.inboundQty ?? 0,
        updatedAt: s?.updatedAt ?? null,
        level: kitLevel(qty, reorderPoint),
      }
    })
}

export const KIT_LEVEL_CLASS = { empty: 'is-critical', low: 'is-warning', ok: '', unknown: '' }
