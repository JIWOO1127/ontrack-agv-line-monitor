<script setup>
import { uiText } from './displayText'
// 관제 화면 오버레이: 3D 위에 떠 있는 서랍·배너·선택 카드의 배치와 열림 상태.
// - 루트는 화면 전체를 덮지만 pointer-events:none → 3D 조작(회전·클릭)을 막지 않는다. 실제 패널·손잡이만 클릭을 받는다.
// - 서랍은 기본 닫힘(손잡이에 핵심 숫자). 열림 상태는 localStorage에 저장(실패해도 동작).
// - 데이터: usePlantStore(B), 권한: useSessionStore().can(A), 계획 진행률: api/plans fetchPlans(A).
// 배치(목업과 같음): 아래 서랍은 전체 폭, 좌우 서랍은 아래 서랍 위까지. 배너는 위 가운데, 선택 카드는 오른쪽 위.
import './overlay.css'
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { usePlantStore } from '@/stores/plant'
import { useSessionStore } from '@/stores/session'
import { fetchPlans } from '@/api/plans'
import { fetchVehicle } from '@/api/plant'
import { lsGet, lsSet } from './format'
import {
  RECOMMENDATION_KINDS,
  bannerItems,
  doneText,
  kpis,
  levelTone,
  needsAck,
  stalledByAgv,
  taskBoard,
  worstLevel,
} from './summary'
import { kpiTargets } from './kpiTargets'
import { agvBannerItems, agvIssues, shownLevel } from './agvIssues'
import OvDrawer from './OvDrawer.vue'
import OvIcon from './OvIcon.vue'
import AlertBanner from './AlertBanner.vue'
import AlertPanel from './AlertPanel.vue'
import WorkPanel from './WorkPanel.vue'
import KpiPanel from './KpiPanel.vue'
import MapLegend from './MapLegend.vue'
import SelectedCard from '../cards/SelectedCard.vue'

const PLAN_POLL_MS = 30000 // 계획 진행률은 실시간 토픽이 없어 30초마다 다시 읽는다

const plant = usePlantStore()
const router = useRouter()
const session = useSessionStore()

// 서랍 열림 상태
const LS_KEY = 'ontrack.control.drawers'
const ui = reactive({
  legend: true, // 범례는 처음에 펼침
  ...lsGet(LS_KEY, { left: false, right: false, bottom: false }),
})
watch(ui, () => lsSet(LS_KEY, { ...ui }), { deep: true })

// ---- 권고·경보 ----
// 권고 2종은 해제된 것도 보인다(카드에 '해제' 단계). 그 밖의 경보는 해제되지 않은 것만.
const panelAlerts = computed(() => [
  ...(plant.recommendations || []),
  ...(plant.openAlerts || []).filter((a) => !RECOMMENDATION_KINDS.includes(a.kind)),
])
const unackCount = computed(() => panelAlerts.value.filter(needsAck).length)
// AGV 이상 (T3-76): 서랍 손잡이 "AGV 위험 N"과 배너가 같이 쓴다
const issues = computed(() => agvIssues(panelAlerts.value, plant.agvs, plant.tasks))
const agvCritical = computed(() => issues.value.filter((i) => i.severity === 'CRITICAL').length)
// 배너: AGV 위험이 항상 먼저(사용자 11/19 — 바로 손댈 대상이 AGV), 그다음 메인 라인 정지·라인 막힘
// 메인 라인 정지 위험은 3D 지도의 BF 위험 카드(scene/bfCard.js)가 같은 내용을 보이니 배너에서 뺀다(위가 겹쳐 정신없던 것, 11/20)
const banner = computed(() => [
  ...agvBannerItems(issues.value),
  ...bannerItems(plant.alerts).filter((i) => i.kind !== 'LINE_STOP_RISK'),
])
const activeRecList = computed(() =>
  (plant.recommendations || []).filter((a) => a.state !== 'CLEARED'),
)
const activeRecs = computed(() => activeRecList.value.length)
// 손잡이 숫자는 가장 심각한 것의 색을 따른다: 위험 빨강 · 주의 주황 · 그 밖 무채색 (카드·배너와 같은 기준)
const recsTone = computed(() => levelTone(worstLevel(activeRecList.value)))
const unackTone = computed(() =>
  levelTone(worstLevel(panelAlerts.value.filter(needsAck), (a) => shownLevel(a, issues.value))),
)
const canAck = computed(() => session.can('ack'))

const busyIds = ref([])
// 확인 실패 { 경보 id: 글자 } — 서랍 맨 위가 아니라 누른 카드에 보인다(T3-81). 다시 누르면 지운다
const ackErrors = ref({})
async function onAck(id) {
  if (!canAck.value || busyIds.value.includes(id)) return // 두 번 눌러도 요청은 한 번
  busyIds.value = [...busyIds.value, id]
  if (ackErrors.value[id]) {
    const rest = { ...ackErrors.value }
    delete rest[id]
    ackErrors.value = rest
  }
  try {
    await plant.ackAlert(id)
  } catch (e) {
    ackErrors.value = {
      ...ackErrors.value,
      [id]: `${uiText('확인을 보내지 못했습니다')}: ${e?.message || uiText('알 수 없는 오류')}`,
    }
  } finally {
    busyIds.value = busyIds.value.filter((x) => x !== id)
  }
}
// 3D BF 카드를 누르면 스토어가 경보 보기 신호를 보낸다: 오른쪽 서랍을 연다(그 경보 카드로 가는 건 AlertPanel)
watch(
  () => plant.alertFocus?.seq,
  (seq) => {
    if (seq) ui.right = true
  },
)
function onBannerView(item) {
  ui.right = true
  if (item?.agvId) onLocate(item.agvId) // AGV 위험이면 그 AGV를 고르고 3D로 옮긴다
}
// 진행 없음 AGV (T3-76): AGV ID → 열린 AGV_STALLED 경보. AGV 카드·작업 목록이 같이 쓴다
const stalled = computed(() => stalledByAgv(plant.alerts))
// 경보 카드의 '어디': 그 AGV를 고르고 3D 카메라를 그 위치로 한 번 옮긴다
function onLocate(agvId) {
  if (!agvId) return
  plant.select('agv', agvId)
  if (typeof plant.camera === 'function') plant.camera('focus')
}

// ---- 차량·작업·계획 ----
const plans = ref(null)
const planError = ref('')
let planTimer = null
async function loadPlans() {
  try {
    plans.value = await fetchPlans()
    planError.value = ''
  } catch {
    planError.value = '계획 진행률을 불러오지 못함'
  }
}
// 손잡이 숫자 (목업: 진행 · 대기 · 지연 위험 → 여기서는 막힘)
const taskGroups = computed(() => taskBoard(plant.tasks))
// 시간당 생산(최근 60분)은 시간이 흐르면 값이 바뀐다 → 30초마다 기준 시각을 옮긴다
const KPI_TICK_MS = 30_000
const kpiNow = ref(Date.now())
let kpiTimer = null
const kpi = computed(() =>
  kpis({
    vehicles: plant.vehicles,
    equipments: plant.equipments,
    agvs: plant.agvs,
    plans: plans.value,
    zones: plant.zones,
    now: kpiNow.value,
  }),
)
const kpiT = computed(() => kpiTargets(kpi.value, plant.layout?.SETTINGS))

// ---- 선택 카드 ----
// 차량이 목록에 없으면 한 번 따로 조회한다 (출고한 차 등)
const extraVehicle = ref(null)
const vehicleLoading = ref(false)
watch(
  () => plant.selected,
  async (sel) => {
    if (
      sel?.kind !== 'vehicle' ||
      plant.vehicles?.[sel.id] ||
      extraVehicle.value?.bodyNo === sel.id
    )
      return
    vehicleLoading.value = true
    try {
      const v = await fetchVehicle(sel.id)
      if (plant.selected?.id === sel.id) extraVehicle.value = v || null
    } catch {
      extraVehicle.value = null
    } finally {
      vehicleLoading.value = false
    }
  },
)
function onSelect(kind, id) {
  plant.select(kind, id)
}
// 카드 아래 버튼: 카메라(3D에서 보기·따라가기·전체 보기), 이력 화면(있을 때만)
function onCardCamera(name) {
  if (typeof plant.camera === 'function') plant.camera(name)
}
const canHistory = computed(() => router?.hasRoute?.('history') ?? false)
function onCardHistory(bodyNo) {
  router.push({ name: 'history', query: { tab: 'vehicles', body: bodyNo } })
}

// ---- 카메라 (스토어에 camera가 있을 때만 버튼을 보인다) ----
const hasCamera = computed(() => typeof plant.camera === 'function')
const cameraBtns = [
  { name: 'overview', label: '전체' },
  { name: 'top', label: '위에서' },
  { name: 'follow', label: '따라가기' },
]
// 따라가기는 AGV나 차량을 골랐을 때만 (씬이 그 둘만 따라간다)
const agvSelected = computed(() => ['agv', 'vehicle'].includes(plant.selected?.kind))

// ---- 위치 계산용 CSS 변수 ----
const G = 'var(--gap)'
const layoutVars = computed(() => ({
  // 오버레이는 헤더 아래 영역(.app-main) 안에 있으므로 헤더 높이를 더하지 않는다
  '--ov-top': G,
  '--ov-side-bottom': ui.bottom
    ? `calc(var(--drawer-bottom-h) + var(--handle) + ${G} * 2)`
    : `calc(var(--handle) + ${G})`,
  '--ov-left-occ-h': ui.left
    ? `calc(var(--drawer-left-w) + var(--handle) + ${G} * 2)`
    : `calc(var(--handle) + ${G})`,
  '--ov-right-occ-h': ui.right
    ? `calc(var(--drawer-right-w) + var(--handle) + ${G} * 2)`
    : `calc(var(--handle) + ${G})`,
  '--ov-card-top': banner.value.length ? `calc(${G} + var(--banner-h) + 8px)` : G,
}))

// Esc → 선택 해제 (입력창에서는 무시)
function onKey(e) {
  if (e.key !== 'Escape') return
  const tag = e.target?.tagName
  if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') return
  plant.clearSelection()
}
onMounted(() => {
  window.addEventListener('keydown', onKey)
  loadPlans()
  planTimer = setInterval(loadPlans, PLAN_POLL_MS)
  kpiTimer = setInterval(() => (kpiNow.value = Date.now()), KPI_TICK_MS)
})
onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKey)
  if (planTimer) clearInterval(planTimer)
  if (kpiTimer) clearInterval(kpiTimer)
})
</script>

<template>
  <div class="ov-root" :style="layoutVars">
    <!-- 경보 배너 (위 가운데): 미확인 CRITICAL만 -->
    <div v-if="banner.length" class="slot slot-banner">
      <AlertBanner :items="banner" @view="onBannerView" />
    </div>

    <!-- 범례 (왼쪽 위, 왼쪽 서랍 오른쪽) -->
    <div class="slot slot-legend">
      <MapLegend :layout="plant.layout" :open="ui.legend" @toggle="ui.legend = !ui.legend" />
    </div>

    <!-- 선택 카드 (오른쪽 위): 하나만 -->
    <div v-if="plant.selected" class="slot slot-card">
      <SelectedCard
        :selected="plant.selected"
        :agvs="plant.agvs"
        :equipments="plant.equipments"
        :zones="plant.zones"
        :vehicles="plant.vehicles"
        :tasks="plant.tasks"
        :stations="plant.layout?.STATIONS"
        :extra-vehicle="extraVehicle"
        :loading="vehicleLoading"
        :can-history="canHistory"
        :layout="plant.layout"
        :kit-stocks="plant.kitStocks"
        :stalled="stalled"
        @close="plant.clearSelection()"
        @select="onSelect"
        @camera="onCardCamera"
        @history="onCardHistory"
      />
    </div>

    <!-- 왼쪽 서랍: 작업 · 설비 (목업 FE-FLT-01) -->
    <OvDrawer
      side="left"
      :open="ui.left"
      :label="uiText('작업 · 설비')"
      @toggle="ui.left = !ui.left"
    >
      <WorkPanel
        :vehicles="plant.vehicles"
        :tasks="plant.tasks"
        :plans="plans"
        :plan-error="uiText(planError)"
        :agvs="plant.agvs"
        :equipments="plant.equipments"
        :kit-stocks="plant.kitStocks"
        :layout="plant.layout"
        :stalled="stalled"
        @select="onSelect"
      />
      <template #handle>
        <b>{{ uiText('작업 · 설비') }}</b>
        <span class="h-num"
          >{{ uiText('진행') }} <span class="mono">{{ taskGroups.active.length }}</span></span
        >
        <span class="h-num"
          >{{ uiText('대기') }} <span class="mono">{{ taskGroups.waiting.length }}</span></span
        >
        <span v-if="taskGroups.blocked" class="h-num is-warning" data-test="handle-blocked"
          >{{ uiText('막힘') }} <span class="mono">{{ taskGroups.blocked }}</span></span
        >
      </template>
    </OvDrawer>

    <!-- 오른쪽 서랍: 권고 · 경보 -->
    <OvDrawer
      side="right"
      :open="ui.right"
      :label="uiText('권고 · 경보')"
      @toggle="ui.right = !ui.right"
    >
      <AlertPanel
        :alerts="panelAlerts"
        :focus="plant.alertFocus"
        :can-ack="canAck"
        :busy-ids="busyIds"
        :ack-errors="ackErrors"
        :agvs="plant.agvs"
        :tasks="plant.tasks"
        @ack="onAck"
        @select-vehicle="onSelect('vehicle', $event)"
        @locate="onLocate"
      />
      <template #handle>
        <b>{{ uiText('권고 · 경보') }}</b>
        <span class="h-num" :class="recsTone" data-test="handle-recs"
          >{{ uiText('권고') }} <span class="mono">{{ activeRecs }}</span></span
        >
        <span v-if="unackCount" class="h-num" :class="unackTone" data-test="handle-unack"
          >{{ uiText('미확인') }} <span class="mono">{{ unackCount }}</span></span
        >
        <span v-if="agvCritical" class="h-num is-critical" data-test="handle-agv-critical"
          >AGV 위험 <span class="mono">{{ agvCritical }}</span></span
        >
      </template>
    </OvDrawer>

    <!-- 아래 서랍: 생산 현황 -->
    <OvDrawer
      side="bottom"
      :open="ui.bottom"
      :label="uiText('생산 현황')"
      @toggle="ui.bottom = !ui.bottom"
    >
      <KpiPanel :kpi="kpi" :settings="plant.layout?.SETTINGS" />
      <template #handle>
        <b>{{ uiText('생산 현황') }}</b>
        <span class="h-num"
          >{{ uiText('완료') }}
          <span class="mono" data-test="handle-done">{{ doneText(kpi) }}</span></span
        >
        <span class="h-num" :class="{ 'is-warning': kpiT.uph.tone === 'warning' }"
          >{{ uiText('시간당') }}
          <span class="mono" data-test="handle-uph">{{ kpi.uph ?? '—' }}</span
          >{{ uiText('대') }}</span
        >
        <span class="h-num" :class="{ 'is-warning': kpiT.fpy.tone === 'warning' }"
          >{{ uiText('직행률') }}
          <span class="mono" data-test="handle-fpy">{{
            kpi.fpyPct == null ? '—' : `${kpi.fpyPct}%`
          }}</span></span
        >
      </template>
    </OvDrawer>

    <!-- 카메라 버튼 (오른쪽 아래) -->
    <div
      v-if="hasCamera"
      class="slot slot-camera ov-panel"
      role="group"
      :aria-label="uiText('카메라')"
    >
      <button
        v-for="c in cameraBtns"
        :key="c.name"
        type="button"
        class="cam"
        :disabled="c.name === 'follow' && !agvSelected"
        :title="
          c.name === 'follow' && !agvSelected
            ? uiText('AGV나 차량을 먼저 선택하세요')
            : uiText(c.label)
        "
        :aria-label="uiText(c.label)"
        @click="plant.camera(c.name)"
      >
        <OvIcon :name="c.name" :size="16" />
        <span class="ov-sr">{{ uiText(c.label) }}</span>
      </button>
    </div>
  </div>
</template>

<style scoped>
.ov-root {
  position: absolute;
  inset: 0;
  pointer-events: none; /* 3D 조작을 막지 않음 */
  overflow: hidden;
  font-size: var(--fs-md);
}
.slot {
  position: absolute;
  transition:
    left 180ms ease-out,
    right 180ms ease-out,
    top 180ms ease-out,
    bottom 180ms ease-out;
}
.slot > * {
  pointer-events: auto;
}
.slot-banner {
  top: var(--ov-top);
  left: var(--ov-left-occ-h);
  right: var(--ov-right-occ-h);
  display: flex;
  justify-content: center;
  z-index: 30;
}
.slot-legend {
  top: var(--ov-top);
  left: var(--ov-left-occ-h);
  z-index: 14;
}
.slot-card {
  top: var(--ov-card-top);
  right: var(--ov-right-occ-h);
  bottom: calc(var(--ov-side-bottom) + 104px + var(--gap));
  display: flex;
  align-items: flex-start;
  pointer-events: none;
  z-index: 25;
}
.slot-camera {
  bottom: var(--ov-side-bottom);
  right: var(--ov-right-occ-h);
  display: flex;
  flex-direction: column;
  width: 32px;
  pointer-events: auto;
  z-index: 15;
  overflow: hidden;
}
.cam {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: center;
  height: 34px;
  padding: 0;
  border: 0;
  border-top: 1px solid var(--line);
  background: var(--surface);
  color: var(--text);
  cursor: pointer;
}
.cam:first-child {
  border-top: 0;
}
.cam:hover:not(:disabled) {
  background: var(--surface-2);
}
.cam:disabled {
  color: var(--text-3);
  cursor: default;
}
.h-num {
  color: var(--text-2);
}
.h-num.is-critical {
  color: var(--critical);
  font-weight: 600;
}
.h-num.is-warning {
  color: var(--warning);
  font-weight: 600;
}
</style>
