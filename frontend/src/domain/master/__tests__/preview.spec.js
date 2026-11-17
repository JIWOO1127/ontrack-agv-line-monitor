import { describe, expect, it } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { buildLayout } from '../adapter'
import { masterStats, mergeSheets, nodeBreakdown, parseSheetFiles, sheetKeyOf } from '../preview'
import { loadGithubSheets, clone } from './loadMaster'
import MasterPreview from '@/components/admin/MasterPreview.vue'
import LayoutPlan from '@/components/admin/LayoutPlan.vue'

const gh = loadGithubSheets()
const L = buildLayout(gh)
const val = (stats, key) => stats.find((s) => s.key === key).value

describe('masterStats · nodeBreakdown', () => {
  it('GitHub 기준정보: 구역 19 · 설비 행 수 · 노드·간선 · AGV 종류별 · 사양', () => {
    const s = masterStats(L, gh)
    expect(val(s, 'zones')).toBe(19)
    expect(val(s, 'equipment')).toBe(gh.equipment.rows.length)
    expect(val(s, 'nodes')).toBe(L.NODES.length)
    expect(val(s, 'edges')).toBe(L.EDGES.length)
    expect(val(s, 'bodyAgv') + val(s, 'partAgv')).toBe(L.AGV_FLEET.length)
    expect(val(s, 'specs')).toBe(L.SPEC_CODES.length)
    const n = nodeBreakdown(L)
    expect(n.body + n.part).toBe(n.total)
  })
  it('배치가 없으면 0', () => {
    expect(masterStats(null, null).every((x) => x.value === 0)).toBe(true)
  })
})

describe('parseSheetFiles · sheetKeyOf · mergeSheets', () => {
  it('파일 이름 또는 시트 이름(한국어)으로 키를 찾는다', () => {
    expect(sheetKeyOf('zones.json')).toBe('zones')
    expect(sheetKeyOf('a/b/agvs.JSON')).toBe('agvs')
    expect(sheetKeyOf('x.json', { sheet: '구역' })).toBe('zones')
    expect(sheetKeyOf('x.json', { sheet: '없는 시트' })).toBeNull()
  })
  it('JSON이 아니거나 모르는 시트는 건너뛰고 이유를 남긴다', () => {
    const { sheets, skipped } = parseSheetFiles([
      { name: 'zones.json', text: JSON.stringify(gh.zones) },
      { name: 'bad.json', text: '{' },
      { name: 'what.json', text: '{"rows": []}' },
    ])
    expect(Object.keys(sheets)).toEqual(['zones'])
    expect(skipped.map((s) => s.name)).toEqual(['bad.json', 'what.json'])
  })
  it('올린 시트만 바꾸고 나머지는 지금 값', () => {
    const m = mergeSheets(gh, { zones: { sheet: '구역', columns: [], rows: [] } })
    expect(m.zones.rows).toEqual([])
    expect(m.agvs).toBe(gh.agvs)
  })
})

describe('LayoutPlan', () => {
  it('구역 상자·간선·정차 노드를 그린다', () => {
    const w = mount(LayoutPlan, { props: { layout: L } })
    expect(w.findAll('[data-test="plan-zone"]')).toHaveLength(19)
    expect(w.findAll('[data-test="plan-edge"]')).toHaveLength(L.EDGES.length)
    const stops = L.NODES.filter((n) => n.kind && n.kind !== 'aisle').length
    expect(w.findAll('[data-test="plan-stop"]')).toHaveLength(stops)
  })
  it('배치가 없으면 안내', () => {
    expect(mount(LayoutPlan, { props: { layout: null } }).text()).toContain(
      '배치를 만들 수 없습니다',
    )
  })
})

describe('MasterPreview', () => {
  const file = (name, body) => ({ name, text: async () => JSON.stringify(body) })

  it('지금 수치와 지금 배치, 올린 게 없으면 올린 배치 없음', () => {
    const w = mount(MasterPreview, { props: { sheets: gh } })
    expect(w.get('[data-test="stat-zones"]').text()).toContain('19')
    expect(w.find('[data-test="plan-current"]').exists()).toBe(true)
    expect(w.find('[data-test="plan-upload"]').exists()).toBe(false)
  })

  it('AGV 시트를 올리면 수치 비교(바뀐 값 강조)·검사 통과·올린 배치', async () => {
    const agvs = clone(gh.agvs)
    const body = agvs.rows.find((r) => String(r.agv_kind).includes('차체') || r.agv_kind === 'BODY')
    agvs.rows.push({ ...body, agv_id: 'AGV-B99' })
    const w = mount(MasterPreview, { props: { sheets: gh } })
    await w.vm.readFiles([file('agvs.json', agvs)])
    await flushPromises()
    expect(w.get('[data-test="json-summary"]').text()).toContain('올린 시트 1개')
    const next = w.get('[data-test="stat-bodyAgv"] [data-test="stat-next"]')
    expect(next.classes()).toContain('changed')
    expect(w.get('[data-test="stat-zones"] [data-test="stat-next"]').classes()).not.toContain(
      'changed',
    )
    expect(w.find('[data-test="json-ok"]').exists()).toBe(true)
    expect(w.find('[data-test="plan-upload"]').exists()).toBe(true)
  })

  it('틀린 시트는 오류 표, 버리면 처음으로', async () => {
    const zones = clone(gh.zones)
    zones.rows.push({ ...zones.rows[0] }) // 같은 구역 ID 두 번
    const w = mount(MasterPreview, { props: { sheets: gh } })
    await w.vm.readFiles([file('zones.json', zones)])
    await flushPromises()
    expect(w.find('[data-test="json-errors"]').exists()).toBe(true)
    await w.get('[data-test="json-clear"]').trigger('click')
    expect(w.find('[data-test="json-summary"]').exists()).toBe(false)
  })
})
