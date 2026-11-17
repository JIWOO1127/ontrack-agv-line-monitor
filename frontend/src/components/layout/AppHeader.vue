<script setup>
// 공통 헤더 (48px): 로고 · 메뉴(관제 / 투입 계획 / 이력 / 관리는 ADMIN만) · 데이터 모드 · 실시간 연결 상태 · 시각 · 사용자·로그아웃
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { apiMode } from '@/api/mode'
import { ROLE_LABEL, useSessionStore } from '@/stores/session'
import { usePlantStore } from '@/stores/plant'

const session = useSessionStore()
const plant = usePlantStore()
const route = useRoute()
const router = useRouter()

const isFake = apiMode() !== 'server'

// 실시간 연결 상태. 관제 화면을 떠나면 연결을 닫으므로 그때의 closed는 '꺼짐'(경보 아님)
const conn = computed(() => {
  const s = plant.realtimeStatus
  if (s === 'open') return { cls: '', text: '실시간 연결됨' }
  if (s === 'fake') return { cls: '', text: '가짜 데이터 수신 중' }
  if (s === 'connecting') return { cls: 'is-warning', text: '연결 중' }
  if (route.name !== 'control') return { cls: 'is-off', text: '실시간 꺼짐' }
  return { cls: 'is-critical', text: '연결 끊김' }
})

const now = ref(new Date())
let timer = null
onMounted(() => {
  timer = setInterval(() => (now.value = new Date()), 1000)
})
onUnmounted(() => clearInterval(timer))
const clock = computed(() => now.value.toLocaleTimeString('ko-KR', { hour12: false }))

const busy = ref(false)
async function onLogout() {
  if (busy.value) return
  busy.value = true
  try {
    await session.logout()
  } catch {
    // 서버 로그아웃이 실패해도 화면에서는 나간다
  } finally {
    busy.value = false
    router.push({ name: 'login' })
  }
}
</script>

<template>
  <header class="hdr">
    <div class="hdr-left">
      <RouterLink to="/" class="brand">OnTrack</RouterLink>
      <nav class="tabs" aria-label="메뉴">
        <RouterLink to="/" class="tab" exact-active-class="is-active">관제</RouterLink>
        <RouterLink to="/plans" class="tab" active-class="is-active">투입 계획</RouterLink>
        <RouterLink to="/history" class="tab" active-class="is-active" data-test="nav-history"
          >이력</RouterLink
        >
        <RouterLink
          v-if="session.can('admin')"
          to="/admin"
          class="tab"
          active-class="is-active"
          data-test="nav-admin"
          >관리</RouterLink
        >
      </nav>
    </div>

    <div class="hdr-right">
      <span
        v-if="isFake"
        class="badge"
        title="서버 없이 예시 데이터로 움직입니다 (VITE_API_MODE=fake)"
        >가짜 데이터</span
      >
      <span class="item conn" :class="conn.cls" data-test="conn">
        <span class="dot" aria-hidden="true" />
        {{ conn.text }}
      </span>
      <span class="item num clock">{{ clock }}</span>
      <span v-if="session.user" class="item user">
        <span class="name">{{ session.user.name }}</span>
        <span class="role">{{ ROLE_LABEL[session.role] ?? session.role }}</span>
      </span>
      <button type="button" class="logout" :disabled="busy" @click="onLogout">로그아웃</button>
    </div>
  </header>
</template>

<style scoped>
.hdr {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex: none;
  height: var(--header-h);
  padding: 0 var(--gap);
  background: var(--surface);
  border-bottom: 1px solid var(--line);
  position: relative;
  z-index: 20;
}
.hdr-left,
.hdr-right {
  display: flex;
  align-items: center;
  gap: 16px;
  min-width: 0;
}
.brand {
  font-weight: 700;
  font-size: var(--fs-lg);
  color: var(--text);
  text-decoration: none;
  letter-spacing: 0.02em;
}
.tabs {
  display: flex;
  height: var(--header-h);
}
.tab {
  display: flex;
  align-items: center;
  padding: 0 14px;
  color: var(--text-2);
  text-decoration: none;
  border-bottom: 2px solid transparent;
}
.tab:hover {
  color: var(--text);
}
.tab.is-active {
  color: var(--text);
  font-weight: 600;
  border-bottom-color: var(--text);
}
.item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--text-2);
  white-space: nowrap;
}
.badge {
  padding: 2px 8px;
  border: 1px solid var(--line-strong);
  border-radius: var(--radius);
  font-size: var(--fs-sm);
  color: var(--text-2);
  background: var(--surface-2);
}
.dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--text-3);
}
.conn.is-warning {
  color: var(--warning);
}
.conn.is-warning .dot {
  background: var(--warning);
}
.conn.is-critical {
  color: var(--critical);
  font-weight: 600;
}
.conn.is-critical .dot {
  background: var(--critical);
}
.conn.is-off .dot {
  background: transparent;
  border: 1px solid var(--text-3);
}
.clock {
  color: var(--text);
}
.user .name {
  color: var(--text);
}
.user .role {
  font-size: var(--fs-sm);
  color: var(--text-3);
}
.logout {
  height: 28px;
  padding: 0 10px;
  border: 1px solid var(--line);
  border-radius: var(--radius);
  background: var(--surface);
  cursor: pointer;
}
.logout:hover {
  background: var(--surface-2);
}
@media (max-width: 1100px) {
  .clock {
    display: none;
  }
}
</style>
