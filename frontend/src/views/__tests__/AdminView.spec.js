import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory } from 'vue-router'
import { createPinia, setActivePinia } from 'pinia'
import { createAppRouter } from '@/router'
import { useSessionStore } from '@/stores/session'
import { usePlantStore } from '@/stores/plant'
import * as auth from '@/api/auth'
import { resetFakeMasterAdmin } from '@/api/masterAdmin'
import { resetFakeUsers } from '@/api/users'
import { useControlLocale } from '@/domain/controlLocale'
import AdminView from '../AdminView.vue'

// 가짜 모드 그대로 쓴다 (화면 → api/masterAdmin → validateMaster 전체 흐름)
vi.mock('@/views/ControlView.vue', () => ({ default: { template: '<div>control</div>' } }))

async function setup(path = '/admin') {
  const pinia = createPinia()
  setActivePinia(pinia)
  await auth.logout()
  await useSessionStore().login('00000001', 'admin')
  const router = createAppRouter(createMemoryHistory())
  await router.push(path)
  const w = mount(AdminView, { global: { plugins: [pinia, router] }, attachTo: document.body })
  // 기준정보 JSON은 동적 import라 한 번 flush로는 안 끝난다
  await vi.waitFor(() => {
    const ready = path.includes('tab=users') || w.find('[data-test="current-version"]').exists()
    if (!ready) throw new Error('아직 읽는 중')
  })
  await flushPromises()
  return { w, router }
}

async function fill(w, field, value) {
  const el = w.find(`[data-test="row-form"] [data-field="${field}"]`)
  await el.setValue(value)
}

beforeEach(() => {
  vi.unstubAllEnvs()
  resetFakeMasterAdmin()
  resetFakeUsers()
  document.body.innerHTML = ''
})

describe('AdminView', () => {
  it('기본은 기준정보 탭: 시트 표, 버전 v1, 가짜 모드도 내보내기 켜짐', async () => {
    const { w } = await setup()
    expect(w.find('[data-test="current-version"]').text()).toBe('기준정보 v1')
    expect(w.find('[data-test="sheet-table"]').text()).toContain('AGV-B01')
    expect(w.findAll('[data-test="version-row"]')).toHaveLength(1)
    expect(w.find('[data-test="export"]').attributes('disabled')).toBeUndefined()
  })

  it('탭을 누르면 주소(?tab=)가 바뀐다', async () => {
    const { w, router } = await setup()
    await w.find('[data-test="tab-equipment"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query.tab).toBe('equipment')
    expect(w.findAll('[data-test="row"]')).toHaveLength(23)
  })

  it('AGV 추가: 폼 → v2 적용됨, 표에 보임', async () => {
    const { w } = await setup('/admin?tab=agvs')
    expect(w.findAll('[data-test="row"]')).toHaveLength(6)
    await w.find('[data-test="row-add"]').trigger('click')
    await fill(w, 'agv_id', 'AGV-B05')
    await fill(w, 'agv_kind', '차체')
    await fill(w, 'home_station', 'ST-WAIT-B1')
    await fill(w, 'charge_zone', 'CH-B')
    await fill(w, 'battery_low_pct', '20')
    await fill(w, 'battery_full_pct', '80')
    await w.find('[data-test="row-form"] form').trigger('submit')
    await flushPromises()
    expect(w.find('[data-test="applied"]').text()).toBe('AGV AGV-B05 추가 · v2 적용됨')
    expect(w.findAll('[data-test="row"]')).toHaveLength(7)
    expect(w.find('[data-test="row-form"]').exists()).toBe(false)
  })

  it('가짜 모드: 적용이 성공하면 plant.reloadMaster로 3D를 바로 다시 그린다 (실패하면 부르지 않음)', async () => {
    const { w } = await setup('/admin?tab=agvs')
    const reload = vi.spyOn(usePlantStore(), 'reloadMaster').mockImplementation(() => {})
    // 실패: 폼 검사에서 막힘 → 적용 없음
    await w.find('[data-test="row-add"]').trigger('click')
    await w.find('[data-test="row-form"] form').trigger('submit')
    await flushPromises()
    expect(reload).not.toHaveBeenCalled()
    // 성공: v2 적용 → 한 번
    await fill(w, 'agv_id', 'AGV-B05')
    await fill(w, 'agv_kind', '차체')
    await fill(w, 'home_station', 'ST-WAIT-B1')
    await fill(w, 'charge_zone', 'CH-B')
    await fill(w, 'battery_low_pct', '20')
    await fill(w, 'battery_full_pct', '80')
    await w.find('[data-test="row-form"] form').trigger('submit')
    await flushPromises()
    expect(w.find('[data-test="applied"]').text()).toContain('v2 적용됨')
    expect(reload).toHaveBeenCalledTimes(1)
  })

  it('폼에서 알 수 있는 오류는 보내기 전에 필드 옆에', async () => {
    const { w } = await setup('/admin?tab=agvs')
    await w.find('[data-test="row-add"]').trigger('click')
    await fill(w, 'battery_low_pct', '150')
    await w.find('[data-test="row-form"] form').trigger('submit')
    await flushPromises()
    expect(w.find('[data-error="agv_id"]').text()).toBe('값을 넣어야 합니다')
    expect(w.find('[data-error="battery_low_pct"]').text()).toContain('0~100')
    expect(w.find('[data-test="current-version"]').text()).toBe('기준정보 v1')
  })

  it('설비 수정: ID는 읽기 전용, 바꾼 값만 저장', async () => {
    const { w } = await setup('/admin?tab=equipment')
    const row = w.findAll('[data-test="row"]').find((r) => r.text().includes('S2-EQ1'))
    await row.find('[data-test="row-edit"]').trigger('click')
    expect(w.find('[data-field="equip_id"]').attributes('readonly')).toBeDefined()
    await fill(w, 'endpoint', '192.168.0.41:4840')
    await w.find('[data-test="row-form"] form').trigger('submit')
    await flushPromises()
    expect(w.find('[data-test="applied"]').text()).toContain('S2-EQ1 수정 · v2 적용됨')
    expect(w.text()).toContain('192.168.0.41:4840')
  })

  it('참조 중인 설비 삭제는 확인 → 409 이유를 그대로', async () => {
    const { w } = await setup('/admin?tab=equipment')
    const row = w.findAll('[data-test="row"]').find((r) => r.text().includes('BF-EQ1'))
    await row.find('[data-test="row-delete"]').trigger('click')
    expect(document.body.querySelector('[data-test="confirm-dialog"]')).not.toBeNull()
    document.body.querySelector('[data-test="confirm-ok"]').click()
    await flushPromises()
    expect(w.find('[data-test="delete-message"]').text()).toContain('ST-BF-OUT')
    expect(w.find('[data-test="current-version"]').text()).toBe('기준정보 v1')
  })

  it('사용자 탭: 발급하면 목록에, 중지는 확인 후', async () => {
    const { w } = await setup('/admin?tab=users')
    expect(w.findAll('[data-test="user-row"]')).toHaveLength(3)
    await w.find('[data-field="employee_no"]').setValue('12345678')
    await w.find('[data-field="name"]').setValue('홍길동')
    await w.find('[data-field="password"]').setValue('abc')
    await w.find('[data-test="user-form"]').trigger('submit')
    await flushPromises()
    expect(w.text()).toContain('영문과 숫자')
    await w.find('[data-field="password"]').setValue('user1234')
    await w.find('[data-test="user-form"]').trigger('submit')
    await flushPromises()
    expect(w.findAll('[data-test="user-row"]')).toHaveLength(4)
    expect(w.find('[data-test="users-message"]').text()).toContain('12345678')

    const first = w.findAll('[data-test="user-row"]').find((r) => r.text().includes('20261101'))
    await first.find('[data-test="user-toggle"]').trigger('click')
    document.body.querySelector('[data-test="confirm-ok"]').click()
    await flushPromises()
    const after = w.findAll('[data-test="user-row"]').find((r) => r.text().includes('20261101'))
    expect(after.text()).toContain('중지')
    expect(after.find('[data-test="user-toggle"]').text()).toBe('다시 사용')
  })

  it('일본어와 중국어 선택 시 관리 탭과 주요 동작을 해당 언어로 표시한다', async () => {
    const locale = useControlLocale()
    try {
      await locale.setLanguage('ja', { translate: false })
      const { w } = await setup('/admin?tab=equipment')
      expect(w.find('h1').text()).toBe('管理')
      expect(w.find('[data-test="tab-master"]').text()).toBe('マスターデータ')
      expect(w.find('[data-test="row-add"]').text()).toContain('追加')
      w.unmount()

      await locale.setLanguage('zh-CN', { translate: false })
      const { w: chinese } = await setup('/admin?tab=users')
      expect(chinese.find('h1').text()).toBe('管理')
      expect(chinese.find('[data-test="tab-users"]').text()).toBe('用户')
      expect(chinese.find('[data-test="user-create"]').text()).toBe('创建')
      chinese.unmount()
    } finally {
      await locale.setLanguage('ko', { translate: false })
    }
  })
})
