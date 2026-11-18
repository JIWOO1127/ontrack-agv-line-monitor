import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { applyMasterJson, fetchVersions, resetFakeMasterAdmin } from '@/api/masterAdmin'
import { fetchMasterSheets } from '@/api/masterData'
import { getFakeGenerator, peekFakeGenerator } from '@/api/fake/runtime'
import { loadGithubSheets, clone } from '@/domain/master/__tests__/loadMaster'
import MasterPreview from '../MasterPreview.vue'

const gh = loadGithubSheets()
const file = (name, body) => ({ name, text: async () => JSON.stringify(body) })
// 차체 AGV 한 대를 더한 AGV 시트
function moreAgvs() {
  const agvs = clone(gh.agvs)
  const body = agvs.rows.find((r) => String(r.agv_kind).includes('차체'))
  agvs.rows.push({ ...body, agv_id: 'AGV-B99' })
  return agvs
}

afterEach(() => resetFakeMasterAdmin())

describe('applyMasterJson (가짜 모드)', () => {
  it('기준정보를 바꾸고 버전을 올리며, 가짜 발생기를 새로 만들게 한다', async () => {
    await getFakeGenerator()
    expect(peekFakeGenerator()).not.toBeNull()
    const sheets = { ...(await fetchMasterSheets()), agvs: moreAgvs() }
    const r = await applyMasterJson(sheets, ['agvs'])
    expect(r.version).toBeGreaterThan(1)
    expect(peekFakeGenerator()).toBeNull()
    const now = await fetchMasterSheets()
    expect(now.agvs.rows.some((x) => x.agv_id === 'AGV-B99')).toBe(true)
    const versions = await fetchVersions()
    expect(versions[0].summary).toContain('JSON 적용')
    expect(versions[0].source).toBe('FILE')
  })

  it('새로 생긴 오류가 있으면 반영하지 않는다', async () => {
    const zones = clone(gh.zones)
    zones.rows.push({ ...zones.rows[0] })
    const before = await fetchMasterSheets()
    await expect(applyMasterJson({ ...before, zones }, ['zones'])).rejects.toBeTruthy()
    expect((await fetchMasterSheets()).zones.rows).toHaveLength(before.zones.rows.length)
  })
})

describe('MasterPreview [적용]', () => {
  it('검사 통과면 적용 버튼 → applied 이벤트, 올린 것은 비운다', async () => {
    const w = mount(MasterPreview, { props: { sheets: await fetchMasterSheets() } })
    expect(w.find('[data-test="json-apply"]').exists()).toBe(false)
    await w.vm.readFiles([file('agvs.json', moreAgvs())])
    await flushPromises()
    const btn = w.get('[data-test="json-apply"]')
    expect(btn.attributes('disabled')).toBeUndefined()
    await btn.trigger('click')
    // 적용은 기준정보 파일을 비동기로 다시 읽으므로 끝날 때까지 기다린다
    await vi.waitFor(() => expect(w.emitted('applied')).toBeTruthy())
    await flushPromises()
    expect(w.find('[data-test="json-apply-error"]').exists()).toBe(false)
    expect(w.emitted('applied')[0][0].text).toContain('AGV')
    expect(w.find('[data-test="json-summary"]').exists()).toBe(false)
  })

  it('틀린 곳이 있으면 적용 버튼이 꺼진다', async () => {
    const zones = clone(gh.zones)
    zones.rows.push({ ...zones.rows[0] })
    const w = mount(MasterPreview, { props: { sheets: await fetchMasterSheets() } })
    await w.vm.readFiles([file('zones.json', zones)])
    await flushPromises()
    expect(w.get('[data-test="json-apply"]').attributes('disabled')).toBeDefined()
  })
})
