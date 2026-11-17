<script setup>
// 이력 화면 (/history, 화면 설계서 §4). 텍스트 중심, 행을 누르면 오른쪽에 상세.
// 탭: 경보·권고 / 차량 / 설비 / AGV 이벤트(준비 중) / 감사 로그(ADMIN, 준비 중). 지금 탭은 주소 ?tab= 에 남긴다.
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useSessionStore } from '@/stores/session'
import AlertHistoryTab from '@/components/history/AlertHistoryTab.vue'
import VehicleHistoryTab from '@/components/history/VehicleHistoryTab.vue'
import EquipEventTab from '@/components/history/EquipEventTab.vue'
import '@/components/plans/plans.css'
import '@/components/history/history.css'

const session = useSessionStore()
const route = useRoute()
const router = useRouter()

const TABS = [
  { id: 'alerts', label: '경보·권고' },
  { id: 'vehicles', label: '차량' },
  { id: 'equipments', label: '설비' },
  { id: 'agvs', label: 'AGV 이벤트' },
  { id: 'audit', label: '감사 로그', action: 'auditLog' },
]
const tabs = computed(() => TABS.filter((t) => !t.action || session.can(t.action)))
const current = computed(() => {
  const q = route.query.tab
  return tabs.value.some((t) => t.id === q) ? q : 'alerts'
})

function go(id) {
  if (id !== current.value) router.replace({ query: { ...route.query, tab: id } })
}
</script>

<template>
  <div class="pv-page hs-page">
    <header class="page-head">
      <h1>이력</h1>
    </header>

    <nav class="hs-tabs" role="tablist" aria-label="이력 종류">
      <button
        v-for="t in tabs"
        :key="t.id"
        type="button"
        role="tab"
        class="hs-tab"
        :class="{ 'is-active': t.id === current }"
        :aria-selected="t.id === current"
        :data-test="`tab-${t.id}`"
        @click="go(t.id)"
      >
        {{ t.label }}
      </button>
    </nav>

    <AlertHistoryTab v-if="current === 'alerts'" />
    <VehicleHistoryTab v-else-if="current === 'vehicles'" />
    <EquipEventTab v-else-if="current === 'equipments'" />
    <section v-else class="pv-card" data-test="not-ready">
      <p class="hs-ready">
        <template v-if="current === 'agvs'">
          AGV 충전·고장·통신 끊김·배정 기록은 서버 API가 생기면 보입니다(준비 중).
        </template>
        <template v-else>
          재배정·권고 확인·계획 발행·기준정보 반영·역할 변경 기록은 서버 API가 생기면 보입니다(준비
          중).
        </template>
      </p>
    </section>
  </div>
</template>

<style scoped>
.hs-page {
  height: calc(100vh - var(--header-h, 48px));
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 12px;
  max-width: 1600px;
  margin: 0 auto;
  padding: 16px 24px 32px;
}
.page-head h1 {
  margin: 0;
  font-size: var(--fs-xl);
  font-weight: 600;
}
.hs-tabs + * {
  margin-top: -12px;
}
</style>
