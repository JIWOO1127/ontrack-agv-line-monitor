<script setup>
// 이력 화면 (/history, 화면 설계서 §4). 텍스트 중심, 행을 누르면 오른쪽에 상세.
// 탭: 경보·권고 / 차량 / 운송 작업 / 설비 / AGV 이벤트(준비 중) / 감사 로그(ADMIN, 준비 중). 지금 탭은 주소 ?tab= 에 남긴다.
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useSessionStore } from '@/stores/session'
import { fetchAlertHistory } from '@/api/history'
import { fetchVehicles } from '@/api/plant'
import { hms } from '@/components/control/format'
import { historySummary } from '@/domain/historyExport'
import AlertHistoryTab from '@/components/history/AlertHistoryTab.vue'
import VehicleHistoryTab from '@/components/history/VehicleHistoryTab.vue'
import EquipEventTab from '@/components/history/EquipEventTab.vue'
import TaskHistoryTab from '@/components/history/TaskHistoryTab.vue'
import '@/components/plans/plans.css'
import '@/components/history/history.css'

const session = useSessionStore()
const route = useRoute()
const router = useRouter()

const TABS = [
  { id: 'alerts', label: '경보·권고' },
  { id: 'vehicles', label: '차량' },
  { id: 'tasks', label: '운송 작업' },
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
  // 탭을 바꾸면 차량 바로 열기(body)는 버린다
  if (id === current.value) return
  const rest = Object.fromEntries(Object.entries(route.query).filter(([k]) => k !== 'body'))
  router.replace({ query: { ...rest, tab: id } })
}

// 제목 옆 오늘 요약 (목업 07). 하나라도 못 받으면 그 칸은 비운다
const sum = ref(null)
const sumAt = ref(null)
onMounted(async () => {
  const [a, v] = await Promise.allSettled([fetchAlertHistory(), fetchVehicles()])
  const alerts = a.status === 'fulfilled' ? a.value : null
  const vehicles = v.status === 'fulfilled' ? v.value : null
  if (!alerts && !vehicles) return
  sum.value = { ...historySummary(alerts, vehicles), hasAlerts: !!alerts, hasVehicles: !!vehicles }
  sumAt.value = Date.now()
})
</script>

<template>
  <div class="pv-page hs-page">
    <header class="page-head">
      <h1>이력</h1>
      <span v-if="sumAt" class="asof mono">기준 시각 {{ hms(sumAt) }}</span>
      <dl v-if="sum" class="sum" data-test="history-summary">
        <div v-if="sum.hasAlerts">
          <dt>오늘 경보</dt>
          <dd>
            <b class="mono">{{ sum.alerts }}</b
            >건
            <span class="dim"
              >— 위험 <span class="mono">{{ sum.critical }}</span> · 주의
              <span class="mono">{{ sum.warning }}</span></span
            >
          </dd>
        </div>
        <div v-if="sum.hasAlerts">
          <dt>미확인</dt>
          <dd :class="{ bad: sum.unacked }">
            <b class="mono">{{ sum.unacked }}</b>
          </dd>
        </div>
        <div v-if="sum.hasVehicles">
          <dt>오늘 출고</dt>
          <dd>
            <b class="mono">{{ sum.done }}</b
            >대 · 진행 중
            <span class="mono">{{ sum.inProgress }}</span>
          </dd>
        </div>
        <div v-if="sum.hasVehicles">
          <dt>재작업</dt>
          <dd>
            <b class="mono">{{ sum.reworked }}</b
            >대
          </dd>
        </div>
      </dl>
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
    <TaskHistoryTab v-else-if="current === 'tasks'" />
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
.page-head {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 12px;
}
.page-head h1 {
  margin: 0;
  font-size: var(--fs-xl);
  font-weight: 600;
}
.asof {
  color: var(--text-3);
  font-size: var(--fs-sm);
}
.sum {
  display: flex;
  flex-wrap: wrap;
  margin: 0;
}
.sum > div {
  display: flex;
  gap: 6px;
  padding: 0 12px;
  border-left: 1px solid var(--line);
  font-size: var(--fs-sm);
}
.sum dt {
  color: var(--text-2);
}
.sum dd {
  margin: 0;
}
.sum .dim {
  color: var(--text-3);
}
.sum .bad {
  color: var(--critical);
}
.hs-tabs + * {
  margin-top: -12px;
}
</style>
