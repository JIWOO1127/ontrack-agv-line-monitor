// 로그인한 사람과 역할. 화면은 can(action)으로 버튼을 숨긴다(막는 것은 서버. interface.md §5).
import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import * as auth from '@/api/auth'

// 화면 설계서 §8 / interface.md §5 권한표
//  ack: 권고·경보 확인, reassign: task 수동 재배정, planUpload: 투입 계획 업로드·발행
//  auditLog: 감사 로그 보기, admin: 관리 메뉴(기준정보·사용자), inject: 고장·시나리오 주입
export const ACTIONS = ['ack', 'reassign', 'planUpload', 'auditLog', 'admin', 'inject']
const ROLE_ACTIONS = {
  OPERATOR: new Set(['ack', 'reassign', 'planUpload']),
  ADMIN: new Set(ACTIONS), // ADMIN은 OPERATOR 권한을 모두 가진다
}

export const ROLE_LABEL = { OPERATOR: '관제 요원', ADMIN: '관리자' }

export function roleCan(role, action) {
  return Boolean(role && ROLE_ACTIONS[role]?.has(action))
}

export const useSessionStore = defineStore('session', () => {
  const user = ref(null) // { employeeNo, name, role } | null
  const loaded = ref(false) // me()를 한 번이라도 확인했는지

  const role = computed(() => user.value?.role ?? null)
  const isAdmin = computed(() => role.value === 'ADMIN')
  const isLoggedIn = computed(() => user.value !== null)

  let pending = null
  // 앱을 열 때 한 번: 서버 세션이 살아 있으면 사용자 정보를 채운다
  async function loadMe({ force = false } = {}) {
    if (loaded.value && !force) return user.value
    if (!pending) {
      pending = auth
        .me()
        .then((u) => {
          user.value = u
        })
        .catch(() => {
          user.value = null
        })
        .finally(() => {
          loaded.value = true
          pending = null
        })
    }
    await pending
    return user.value
  }

  async function login(employeeNo, password) {
    const u = await auth.login(employeeNo, password)
    user.value = u
    loaded.value = true
    return u
  }

  async function logout() {
    try {
      await auth.logout()
    } finally {
      user.value = null
      loaded.value = true
    }
  }

  // http.js 가 401을 받으면 부른다 (main.js 에서 연결). 로그인 화면으로 보내는 것은 라우터가 한다.
  function handleUnauthorized() {
    user.value = null
    loaded.value = true
  }

  function can(action) {
    return roleCan(role.value, action)
  }

  return { user, loaded, role, isAdmin, isLoggedIn, loadMe, login, logout, handleUnauthorized, can }
})
