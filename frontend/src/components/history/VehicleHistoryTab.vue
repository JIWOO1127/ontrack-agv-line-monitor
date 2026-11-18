<script setup>
// 차량 이력 (화면 설계서 §4, docs/api/input-history-frontend.md): 작업지시서 목록 → 행을 누르면 상세 타임라인.
// 목록은 서버가 가진 차량 전부(GET /api/vehicles), 상세는 GET /api/vehicles/{body_no}. 거르기는 받은 목록 안에서만.
// 내려받기(T3-68): 목록 요약 CSV · 공정별 상세 CSV(거른 차량 × 공정 × 회차) · 상세의 차체별 이력카드 CSV
import { computed, onMounted, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { csvName, vehicleCsv } from '@/domain/historyExport'
import { cardFileName, vehicleCardCsv, vehicleStepsCsv } from '@/domain/vehicleExport'
import { downloadText } from '@/components/plans/planTemplate'
import { fetchVehicle, fetchVehicles } from '@/api/plant'
import { fetchMasterSheets } from '@/api/masterData'
import { buildLayout } from '@/domain/master/adapter'
import { withRouteSteps } from '@/domain/plantItems'
import { usePlantStore } from '@/stores/plant'
import { SPEC_LABEL, VEHICLE_STATUS_LABEL, hms, label, mdhm } from '@/components/control/format'
import { filterVehicles, sortVehicles, vehicleReworks } from '@/domain/history'
import VehicleCard from '@/components/cards/VehicleCard.vue'

const plant = usePlantStore()

const list = ref([])
const loading = ref(false)
const error = ref('')
const loadedAt = ref(null)
const filter = ref({ status: '', spec: '', text: '', reworkOnly: false })

const selectedNo = ref(null)
const detail = ref(null)
const detailLoading = ref(false)
const detailError = ref('')
let detailToken = 0

// 작업지시서 12단계(샤시캡 11) 틀. 관제 화면을 거쳤으면 스토어 것을, 아니면 기준정보로 만든다.
// 못 만들면 서버가 준 단계만 보인다.
const layout = shallowRef(plant.layout ?? null)
async function ensureLayout() {
  if (layout.value) return
  try {
    layout.value = buildLayout(await fetchMasterSheets())
  } catch {
    layout.value = null
  }
}

async function load() {
  loading.value = true
  try {
    list.value = sortVehicles(await fetchVehicles())
    error.value = ''
    loadedAt.value = Date.now()
  } catch (e) {
    error.value = `차량 이력을 불러오지 못했습니다: ${e?.message || '알 수 없는 오류'}`
  } finally {
    loading.value = false
  }
}
// ?body=바디번호 → 그 차 상세를 바로 연다 (관제 차량 카드 '이력에서 보기', T3-49)
const route = useRoute()
const router = useRouter()
function openFromQuery() {
  const no = route?.query?.body
  if (typeof no === 'string' && no && no !== selectedNo.value) select(no)
}
onMounted(() => {
  load()
  ensureLayout()
  openFromQuery()
})
watch(() => route?.query?.body, openFromQuery)

// 빠르게 다른 행을 눌러도 마지막으로 누른 차량의 응답만 반영한다
async function select(bodyNo) {
  if (selectedNo.value === bodyNo) return close()
  const token = ++detailToken
  selectedNo.value = bodyNo
  detail.value = null
  detailError.value = ''
  detailLoading.value = true
  try {
    const v = await fetchVehicle(bodyNo)
    if (token !== detailToken) return
    detail.value = v
  } catch (e) {
    if (token !== detailToken) return
    detailError.value =
      e?.status === 404
        ? `차량 ${bodyNo}을(를) 찾을 수 없습니다. 목록을 새로 고쳐 보세요.`
        : `차량 상세를 불러오지 못했습니다: ${e?.message || '알 수 없는 오류'}`
  } finally {
    if (token === detailToken) detailLoading.value = false
  }
}
function close() {
  detailToken++
  selectedNo.value = null
  detail.value = null
  detailError.value = ''
  detailLoading.value = false
  // 닫으면 주소의 body도 지운다 (새로 고침해도 다시 열리지 않게)
  if (route?.query?.body) {
    const rest = Object.fromEntries(Object.entries(route.query).filter(([k]) => k !== 'body'))
    router?.replace({ query: rest })
  }
}
const exportCsv = () => downloadText(csvName('차량'), vehicleCsv(rows.value))
const exportSteps = () =>
  downloadText(csvName('차량공정'), vehicleStepsCsv(rows.value, layout.value))
const exportCard = () =>
  detail.value &&
  downloadText(cardFileName(detail.value.bodyNo), vehicleCardCsv(detail.value, layout.value))

const rows = computed(() => filterVehicles(list.value, filter.value))
const specs = computed(() => [...new Set(list.value.map((v) => v.spec).filter(Boolean))])
const card = computed(() => (detail.value ? withRouteSteps(detail.value, layout.value) : null))
const stepText = (v) =>
  v.status === 'DONE' ? '출고' : v.currentZone ? `${v.currentZone} ${v.currentPhase ?? ''}` : '—'
</script>

<template>
  <div class="hs-split">
    <section class="pv-card" aria-label="차량 이력">
      <header class="pv-card-head">
        <h2>차량</h2>
        <span class="sub"
          ><span class="mono">{{ rows.length }}</span
          >대</span
        >
        <span v-if="loadedAt" class="sub pv-right mono">{{ hms(loadedAt) }} 기준</span>
        <button
          type="button"
          class="pv-btn"
          :class="{ 'pv-right': !loadedAt }"
          :disabled="loading"
          data-test="reload"
          @click="load"
        >
          {{ loading ? '읽는 중…' : '새로 고침' }}
        </button>
        <button
          type="button"
          class="pv-btn"
          :disabled="!rows.length"
          data-test="csv"
          title="차량 한 대에 한 줄 (요약)"
          @click="exportCsv"
        >
          요약 CSV
        </button>
        <button
          type="button"
          class="pv-btn"
          :disabled="!rows.length"
          data-test="csv-steps"
          title="거른 차량의 공정 기록을 차체 × 공정 × 회차 한 줄씩"
          @click="exportSteps"
        >
          공정별 CSV
        </button>
      </header>

      <div class="hs-filters">
        <label
          >상태
          <select v-model="filter.status" data-test="f-status">
            <option value="">전체</option>
            <option v-for="(t, k) in VEHICLE_STATUS_LABEL" :key="k" :value="k">{{ t }}</option>
          </select>
        </label>
        <label
          >사양
          <select v-model="filter.spec" data-test="f-spec">
            <option value="">전체</option>
            <option v-for="s in specs" :key="s" :value="s">{{ label(SPEC_LABEL, s) }}</option>
          </select>
        </label>
        <label
          >찾기
          <input
            v-model="filter.text"
            type="search"
            placeholder="차체 번호, 계획 ID"
            data-test="f-text"
        /></label>
        <label
          ><input v-model="filter.reworkOnly" type="checkbox" data-test="f-rework" />
          재작업만</label
        >
      </div>
      <p class="hs-scope">서버가 가진 차량 전체 안에서 찾습니다. 기간 조회는 준비 중입니다.</p>
      <p v-if="error" class="hs-err" role="alert" data-test="error">{{ error }}</p>

      <div class="hs-tbl">
        <table>
          <thead>
            <tr>
              <th>차체 번호</th>
              <th>사양</th>
              <th>계획</th>
              <th>상태</th>
              <th>현재 공정</th>
              <th>재작업</th>
              <th>투입</th>
              <th>출고</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="v in rows"
              :key="v.bodyNo"
              class="hs-row"
              :class="{ 'is-selected': v.bodyNo === selectedNo }"
              tabindex="0"
              data-test="vehicle-row"
              @click="select(v.bodyNo)"
              @keydown.enter="select(v.bodyNo)"
            >
              <td class="mono">
                <b>{{ v.bodyNo }}</b>
                <span v-if="v.outOfOrder" class="hs-level is-warning" title="공정 순서 이상"
                  >순서 이상</span
                >
              </td>
              <td>{{ label(SPEC_LABEL, v.spec) }}</td>
              <td class="mono">
                <template v-if="v.planId">{{ v.planId }} #{{ v.planSeq ?? '—' }}</template>
                <span v-else class="hs-muted">계획 연결 없음</span>
              </td>
              <td>{{ label(VEHICLE_STATUS_LABEL, v.status) }}</td>
              <td class="mono">{{ stepText(v) }}</td>
              <td class="mono" data-test="rework">
                <template v-if="vehicleReworks(v) > 0">{{ vehicleReworks(v) }}회</template>
                <span v-else class="hs-muted">—</span>
              </td>
              <td class="mono">{{ mdhm(v.createdAt) }}</td>
              <td class="mono">{{ mdhm(v.finishedAt) }}</td>
            </tr>
            <tr v-if="!rows.length">
              <td colspan="8" class="empty">
                {{
                  loading
                    ? '불러오는 중'
                    : list.length
                      ? '조건에 맞는 차량이 없습니다.'
                      : '투입된 차량이 없습니다.'
                }}
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <div v-if="selectedNo" class="hs-detail" data-test="vehicle-detail">
      <div v-if="card" class="hs-detail-bar">
        <button
          type="button"
          class="pv-btn small"
          data-test="card-csv"
          title="이 차체의 공정 기록 전체 (머리 + 공정 표)"
          @click="exportCard"
        >
          이력카드 내려받기 (CSV)
        </button>
      </div>
      <VehicleCard v-if="card" :vehicle="card" @close="close" />
      <aside v-else class="ov-panel hs-panel">
        <header class="pv-card-head">
          <h2 class="mono">{{ selectedNo }}</h2>
          <button type="button" class="pv-btn small pv-right" @click="close">닫기</button>
        </header>
        <p v-if="detailError" class="hs-err" role="alert" data-test="detail-error">
          {{ detailError }}
        </p>
        <p v-else class="hs-ready">{{ detailLoading ? '불러오는 중' : '' }}</p>
      </aside>
    </div>
  </div>
</template>
