import { createRouter, createWebHistory } from 'vue-router'
import { useSessionStore } from '@/stores/session'
import LoginView from '@/views/LoginView.vue'
import { safeRedirect } from './redirect'
import { useControlLocale } from '@/domain/controlLocale'

export { safeRedirect }

const titles = {
  login: ['로그인', 'Sign in', 'ログイン', '登录'],
  control: ['관제', 'Control', '監視', '监控'],
  plans: ['투입 계획', 'Plans', '投入計画', '投产计划'],
  history: ['이력', 'History', '履歴', '历史记录'],
  margins: [
    '여유시간 분석',
    'Margin analysis',
    '余裕時間分析',
    '余量分析',
    'Phân tích biên thời gian',
  ],
  report: ['관제 근무 정리', 'Shift report', '勤務レポート', '值班报告', 'Báo cáo ca trực'],
  admin: ['관리', 'Admin', '管理', '管理'],
}

export function syncDocumentLocale(route) {
  if (typeof document === 'undefined') return
  const { language, t } = useControlLocale()
  const title = titles[route.name]
  document.documentElement.lang = language.value
  document.title = title ? `${t(...title)} · OnTrack` : 'OnTrack'
}

// 이번 범위: 로그인 · 관제(3D, 기본) · 투입 계획 · 이력 · 운영 보고서 · 관리(ADMIN) (화면 설계서 §1)
// meta.action: 이 권한(session.can)이 없으면 관제로 보낸다. 막는 것은 서버(interface.md §5), 화면은 길만 막는다.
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
  {
    path: '/history',
    name: 'history',
    component: () => import('@/views/HistoryView.vue'),
    meta: { title: '이력' },
  },
  {
    // 여유시간 분석 (T3-107). GET /api/line-margins 는 OPERATOR 이상 → 로그인한 모든 역할
    path: '/margins',
    name: 'margins',
    component: () => import('@/views/MarginsView.vue'),
    meta: { title: '여유시간 분석' },
  },
  {
    // 관제 근무 정리 보고서 (T3-72). 이력과 같은 조회 API만 쓴다 → 로그인한 모든 역할
    path: '/report',
    name: 'report',
    component: () => import('@/views/ReportView.vue'),
    // 보고서 종류는 ?type= (없거나 모르는 값이면 기본 종류)
    props: (route) => ({ type: typeof route.query.type === 'string' ? route.query.type : '' }),
    meta: { title: '관제 근무 정리' },
  },
  {
    path: '/admin',
    name: 'admin',
    component: () => import('@/views/AdminView.vue'),
    meta: { title: '관리', action: 'admin' },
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
    if (to.meta.action && !session.can(to.meta.action)) return { name: 'control' }
    return true
  })
  router.afterEach(syncDocumentLocale)
  return router
}

export function createAppRouter(history = createWebHistory(import.meta.env.BASE_URL)) {
  return installGuards(createRouter({ history, routes }))
}

export default createAppRouter()
