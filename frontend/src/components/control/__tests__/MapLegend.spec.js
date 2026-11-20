import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import MapLegend from '../MapLegend.vue'

const layout = {
  PART_FAMILIES: {
    SEAT: { label: '시트 세트', color: '#13A08B' },
    CARGO: { label: '내장재·파티션 세트', color: '#C8357E' },
    BODY: { label: '도장 차체', color: '#A08ED0' },
  },
}

describe('MapLegend', () => {
  it('AGV·운송 화물(기준정보 부품군 + 라인 위 차체)·설비 색을 보인다', () => {
    const w = mount(MapLegend, { props: { layout } })
    expect(w.text()).toContain('부품 AGV')
    expect(w.text()).toContain('차체 AGV')
    const cargo = w.get('[data-test="legend-cargo"]').findAll('li')
    expect(cargo.map((li) => li.text())).toEqual([
      '시트 세트',
      '내장재·파티션 세트',
      '도장 차체',
      '라인 위 차체 (무채색)',
    ])
    expect(w.text()).toContain('고장')
  })

  it('라인 막힘(경보)은 빨강, 설비 막힘은 주황으로 따로 적는다 (T3-81)', () => {
    const w = mount(MapLegend, { props: { layout } })
    const items = w.findAll('li').map((li) => li.text())
    expect(items).toContain('고장 · 라인 막힘 (경보)')
    expect(items).toContain('결품·정지·설비 막힘')
  })

  it('기준정보가 아직 없으면 라인 위 차체만', () => {
    const w = mount(MapLegend, { props: { layout: null } })
    expect(w.get('[data-test="legend-cargo"]').findAll('li')).toHaveLength(1)
  })

  it('접으면 내용을 숨기고 머리를 누르면 toggle', async () => {
    const w = mount(MapLegend, { props: { layout, open: false } })
    expect(w.find('[data-test="legend-cargo"]').exists()).toBe(false)
    expect(w.get('[data-test="legend-toggle"]').attributes('aria-expanded')).toBe('false')
    await w.get('[data-test="legend-toggle"]').trigger('click')
    expect(w.emitted('toggle')).toHaveLength(1)
  })
})
