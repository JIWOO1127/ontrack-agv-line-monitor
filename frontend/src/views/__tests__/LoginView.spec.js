import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createMemoryHistory } from 'vue-router'
import { createPinia, setActivePinia } from 'pinia'
import LoginView from '../LoginView.vue'
import { createAppRouter } from '@/router'
import { useSessionStore } from '@/stores/session'
import * as auth from '@/api/auth'
import { ApiError } from '@/api/http'

vi.mock('@/views/ControlView.vue', () => ({ default: { template: '<div>control</div>' } }))
vi.mock('@/views/PlansView.vue', () => ({ default: { template: '<div>plans</div>' } }))

async function setup(path = '/login') {
  const pinia = createPinia()
  setActivePinia(pinia)
  const router = createAppRouter(createMemoryHistory())
  await router.push(path)
  const wrapper = mount(LoginView, { global: { plugins: [pinia, router] } })
  return { wrapper, router }
}

describe('LoginView', () => {
  beforeEach(async () => {
    vi.restoreAllMocks()
    await auth.logout()
  })

  it('가짜 모드 안내를 보여 준다', async () => {
    const { wrapper } = await setup()
    expect(wrapper.find('[data-test="fake-hint"]').text()).toContain('admin')
  })

  it('사번이 8자리 숫자가 아니면 버튼이 꺼지고 안내가 나온다', async () => {
    const { wrapper } = await setup()
    await wrapper.find('input[name="employeeNo"]').setValue('1234')
    await wrapper.find('input[name="password"]').setValue('pw')
    expect(wrapper.find('button[type="submit"]').attributes('disabled')).toBeDefined()
    expect(wrapper.text()).toContain('8자리 숫자')
  })

  it('로그인하면 redirect 로 이동한다', async () => {
    const { wrapper, router } = await setup('/login?redirect=/plans')
    await wrapper.find('input[name="employeeNo"]').setValue('20261116')
    await wrapper.find('input[name="password"]').setValue('admin')
    await wrapper.find('form').trigger('submit')
    await flushPromises()
    expect(useSessionStore().isAdmin).toBe(true)
    expect(router.currentRoute.value.name).toBe('plans')
  })

  it('서버 오류 코드를 쉬운 말로 보여 준다', async () => {
    vi.spyOn(auth, 'login').mockRejectedValue(
      new ApiError({ status: 401, code: 'ACCOUNT_DEACTIVATED', message: 'x' }),
    )
    const { wrapper } = await setup()
    await wrapper.find('input[name="employeeNo"]').setValue('20261116')
    await wrapper.find('input[name="password"]').setValue('pw')
    await wrapper.find('form').trigger('submit')
    await flushPromises()
    expect(wrapper.find('[role="alert"]').text()).toBe('비활성화 된 계정입니다.')
  })
})
