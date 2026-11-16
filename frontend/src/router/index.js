import { createRouter, createWebHistory } from 'vue-router'
import { useSessionStore } from '@/stores/session'
import LoginView from '@/views/LoginView.vue'
import { safeRedirect } from './redirect'

export { safeRedirect }

// 이번 범위: 로그인 · 관제(3D, 기본) · 투입 계획 (화면 설계서 §1)
export const routes = [
  { path: '/login', name: 'login', component: LoginView, meta: { title: '로그인', public: true } },
  {
    path: '/',
    name: 'control',
    component: () => import('@/views/ControlView.vue'),
    meta: { title: '관제', fullscreen: true },
  },
  {
    path: '/plans',
    name: 'plans',
    component: () => import('@/views/PlansView.vue'),
    meta: { title: '투입 계획' },
  },
  { path: '/:pathMatch(.*)*', redirect: '/' },
]

export function installGuards(router) {
  router.beforeEach(async (to) => {
    const session = useSessionStore()
    await session.loadMe()
    if (to.meta.public) {
      // 이미 로그인했으면 로그인 화면 대신 원래 가려던 곳으로
      if (to.name === 'login' && session.isLoggedIn) return safeRedirect(to.query.redirect)
      return true
    }
    if (!session.isLoggedIn) {
      return { name: 'login', query: to.fullPath === '/' ? {} : { redirect: to.fullPath } }
    }
    return true
  })
  router.afterEach((to) => {
    if (typeof document !== 'undefined')
      document.title = to.meta.title ? `${to.meta.title} · OnTrack` : 'OnTrack'
  })
  return router
}

export function createAppRouter(history = createWebHistory(import.meta.env.BASE_URL)) {
  return installGuards(createRouter({ history, routes }))
}

export default createAppRouter()
