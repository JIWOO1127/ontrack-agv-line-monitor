<script setup>
// 차량 이력 (화면 설계서 §4, docs/api/input-history-frontend.md): 작업지시서 목록 → 행을 누르면 상세 타임라인.
// 목록은 서버가 가진 차량 전부(GET /api/vehicles), 상세는 GET /api/vehicles/{body_no}. 거르기는 받은 목록 안에서만.
// 내려받기(T3-68): 목록 요약 CSV · 공정별 상세 CSV(거른 차량 × 공정 × 회차) · 상세의 차체별 이력카드 CSV
import { computed, onMounted, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { csvName, vehicleCsv } from '@/domain/historyExport'
import { cardFileName, vehicleCardCsv, vehicleStepsCsv } from '@/domain/vehicleExport'
import { downloadText } from '@/components/plans/planTemplate'
import { vehicleTag } from '@/domain/vehicleTag'
import VehicleTagDialog from './VehicleTagDialog.vue'
import { fetchTasks, fetchVehicle, fetchVehicles } from '@/api/plant'
import { fetchMasterSheets } from '@/api/masterData'
import { buildLayout } from '@/domain/master/adapter'
import { withRouteSteps } from '@/domain/plantItems'
import { usePlantStore } from '@/stores/plant'
import { SPEC_LABEL, VEHICLE_STATUS_LABEL, hms, label, mdhm } from '@/components/control/format'
import { filterVehicles, sortVehicles, vehicleReworks } from '@/domain/history'
import VehicleCard from '@/components/cards/VehicleCard.vue'
import { useControlLocale } from '@/domain/controlLocale'

const plant = usePlantStore()
const { t } = useControlLocale()
const vehicleStatus = (status) =>
  status === 'DONE'
    ? t('완료', 'Done', '完了', '完成')
    : t('진행 중', 'In progress', '進行中', '进行中')
const specLabel = (spec) => {
  const labels = {
    CARGO: ['카고', 'Cargo', 'カーゴ', '货运版'],
    PASSENGER: ['패신저', 'Passenger', '乗用', '乘用版'],
    WAV: ['WAV', 'WAV', 'WAV', 'WAV'],
    CHASSIS: ['샤시캡', 'Chassis cab', 'シャシーキャブ', '底盘驾驶室'],
  }
  return labels[spec] ? t(...labels[spec]) : label(SPEC_LABEL, spec)
}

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
    error.value = `${t('차량 이력을 불러오지 못했습니다', 'Could not load vehicle history', '車両履歴を読み込めませんでした', '无法加载车辆历史')}: ${e?.message || t('알 수 없는 오류', 'Unknown error', '不明なエラー', '未知错误')}`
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
        ? t(
            `차량 ${bodyNo}을(를) 찾을 수 없습니다. 목록을 새로 고쳐 보세요.`,
            `Vehicle ${bodyNo} was not found. Refresh the list.`,
            `車両${bodyNo}が見つかりません。一覧を更新してください。`,
            `找不到车辆${bodyNo}。请刷新列表。`,
            `Không tìm thấy xe ${bodyNo}. Hãy làm mới danh sách.`,
          )
        : `${t('차량 상세를 불러오지 못했습니다', 'Could not load vehicle details', '車両詳細を読み込めませんでした', '无法加载车辆详情')}: ${e?.message || t('알 수 없는 오류', 'Unknown error', '不明なエラー', '未知错误')}`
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

// 품질 이력 태그 (T3-102): 운반 줄은 FMS 운송 작업에서. 작업을 못 읽어도 공정 이력만으로 연다(운반 줄은 —)
const tag = ref(null)
const tagBusy = ref(false)
async function openTag() {
  if (!detail.value || tagBusy.value) return
  tagBusy.value = true
  try {
    let tasks = []
    try {
      tasks = await fetchTasks()
    } catch {
      tasks = []
    }
    tag.value = vehicleTag(detail.value, layout.value, tasks, Date.now())
  } finally {
    tagBusy.value = false
  }
}

const rows = computed(() => filterVehicles(list.value, filter.value))
const specs = computed(() => [...new Set(list.value.map((v) => v.spec).filter(Boolean))])
const card = computed(() => (detail.value ? withRouteSteps(detail.value, layout.value) : null))
const stepText = (v) =>
  v.status === 'DONE'
    ? t('출고', 'Output', '出荷', '下线')
    : v.currentZone
      ? `${v.currentZone} ${v.currentPhase ?? ''}`
      : '—'
</script>

<template>
  <div class="hs-split">
    <section
      class="pv-card"
      :aria-label="t('차량 이력', 'Vehicle history', '車両履歴', '车辆历史')"
    >
      <header class="pv-card-head">
        <h2>{{ t('차량', 'Vehicles', '車両', '车辆') }}</h2>
        <span class="sub"
          ><span class="mono">{{ rows.length }}</span
          >{{ t('대', ' vehicles', '台', '辆') }}</span
        >
        <span v-if="loadedAt" class="sub mono"
          >{{ hms(loadedAt) }} {{ t('기준', 'as of', '時点', '截至') }}</span
        >
      </header>

      <div class="hs-filters">
        <label
          >{{ t('상태', 'Status', '状態', '状态') }}
          <select v-model="filter.status" data-test="f-status">
            <option value="">{{ t('전체', 'All', 'すべて', '全部') }}</option>
            <option v-for="(_label, k) in VEHICLE_STATUS_LABEL" :key="k" :value="k">
              {{ vehicleStatus(k) }}
            </option>
          </select>
        </label>
        <label
          >{{ t('사양', 'Specification', '仕様', '规格') }}
          <select v-model="filter.spec" data-test="f-spec">
            <option value="">{{ t('전체', 'All', 'すべて', '全部') }}</option>
            <option v-for="s in specs" :key="s" :value="s">{{ specLabel(s) }}</option>
          </select>
        </label>
        <label
          >{{ t('찾기', 'Search', '検索', '搜索') }}
          <input
            v-model="filter.text"
            type="search"
            :placeholder="
              t(
                '차체 번호, 계획 ID',
                'Body number, plan ID',
                '車体番号、計画ID',
                '车身编号、计划ID',
              )
            "
            data-test="f-text"
        /></label>
        <label
          ><input v-model="filter.reworkOnly" type="checkbox" data-test="f-rework" />
          {{ t('재작업만', 'Rework only', '再作業のみ', '仅返工') }}</label
        >
        <button
          type="button"
          class="pv-btn pv-right"
          :disabled="loading"
          data-test="reload"
          @click="load"
        >
          {{
            loading
              ? t('읽는 중…', 'Loading…', '読込中…', '正在加载…')
              : t('새로 고침', 'Refresh', '更新', '刷新')
          }}
        </button>
        <button
          type="button"
          class="pv-btn"
          :disabled="!rows.length"
          data-test="csv"
          :title="
            t(
              '차량 한 대에 한 줄 (요약)',
              'One row per vehicle (summary)',
              '車両1台につき1行（概要）',
              '每辆车一行（摘要）',
            )
          "
          @click="exportCsv"
        >
          {{ t('요약 CSV', 'Summary CSV', '概要CSV', '摘要CSV') }}
        </button>
        <button
          type="button"
          class="pv-btn"
          :disabled="!rows.length"
          data-test="csv-steps"
          :title="
            t(
              '거른 차량의 공정 기록을 차체 × 공정 × 회차 한 줄씩',
              'One row per body × process × pass for filtered vehicles',
              '絞り込んだ車両の車体×工程×回次を1行ずつ',
              '筛选车辆按车身×工序×轮次每项一行',
            )
          "
          @click="exportSteps"
        >
          {{ t('공정별 CSV', 'Process CSV', '工程別CSV', '工序CSV') }}
        </button>
      </div>
      <p class="hs-scope">
        {{
          t(
            '서버가 가진 차량 전체 안에서 찾습니다. 기간 조회는 준비 중입니다.',
            'Searches all vehicles held by the server. Date-range search is being prepared.',
            'サーバーが保持する全車両を検索します。期間検索は準備中です。',
            '在服务器保存的全部车辆中搜索。时间范围查询正在准备中。',
          )
        }}
      </p>
      <p v-if="error" class="hs-err" role="alert" data-test="error">{{ error }}</p>

      <div class="hs-tbl">
        <table>
          <thead>
            <tr>
              <th>{{ t('차체 번호', 'Body number', '車体番号', '车身编号') }}</th>
              <th>{{ t('사양', 'Specification', '仕様', '规格') }}</th>
              <th>{{ t('계획', 'Plan', '計画', '计划') }}</th>
              <th>{{ t('상태', 'Status', '状態', '状态') }}</th>
              <th>{{ t('현재 공정', 'Current process', '現在工程', '当前工序') }}</th>
              <th>{{ t('재작업', 'Rework', '再作業', '返工') }}</th>
              <th>{{ t('투입', 'Input', '投入', '投入') }}</th>
              <th>{{ t('출고', 'Output', '出荷', '下线') }}</th>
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
                <span
                  v-if="v.outOfOrder"
                  class="hs-level is-warning"
                  :title="
                    t('공정 순서 이상', 'Process sequence issue', '工程順序異常', '工序顺序异常')
                  "
                  >{{ t('순서 이상', 'Out of sequence', '順序異常', '顺序异常') }}</span
                >
              </td>
              <td>{{ specLabel(v.spec) }}</td>
              <td class="mono">
                <template v-if="v.planId">{{ v.planId }} #{{ v.planSeq ?? '—' }}</template>
                <span v-else class="hs-muted">{{
                  t('계획 연결 없음', 'No linked plan', '計画リンクなし', '未关联计划')
                }}</span>
              </td>
              <td>{{ vehicleStatus(v.status) }}</td>
              <td class="mono">{{ stepText(v) }}</td>
              <td class="mono" data-test="rework">
                <template v-if="vehicleReworks(v) > 0"
                  >{{ vehicleReworks(v) }}{{ t('회', ' times', '回', '次') }}</template
                >
                <span v-else class="hs-muted">—</span>
              </td>
              <td class="mono">{{ mdhm(v.createdAt) }}</td>
              <td class="mono">{{ mdhm(v.finishedAt) }}</td>
            </tr>
            <tr v-if="!rows.length">
              <td colspan="8" class="empty">
                {{
                  loading
                    ? t('불러오는 중', 'Loading', '読込中', '正在加载')
                    : list.length
                      ? t(
                          '조건에 맞는 차량이 없습니다.',
                          'No vehicles match the filters.',
                          '条件に一致する車両はありません。',
                          '没有符合条件的车辆。',
                        )
                      : t(
                          '투입된 차량이 없습니다.',
                          'No vehicles have been input.',
                          '投入された車両はありません。',
                          '没有已投入的车辆。',
                        )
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
          :title="
            t(
              '이 차체의 공정 기록 전체 (머리 + 공정 표)',
              'All process records for this body (header + process table)',
              'この車体の全工程履歴（ヘッダー＋工程表）',
              '该车身的全部工序记录（表头＋工序表）',
            )
          "
          @click="exportCard"
        >
          {{
            t(
              '이력카드 내려받기 (CSV)',
              'Download history card (CSV)',
              '履歴カードをダウンロード（CSV）',
              '下载历史卡（CSV）',
            )
          }}
        </button>
        <button
          type="button"
          class="pv-btn small"
          :disabled="tagBusy"
          data-test="tag-open"
          :title="
            t(
              '차체에 붙이는 한 장짜리 품질 이력 태그 (바코드 포함)',
              'One-page quality history tag to attach to the body (with barcode)',
              '車体に貼る1枚の品質履歴タグ（バーコード付き）',
              '粘贴在车身上的单页质量履历标签（含条码）',
              'Nhãn lịch sử chất lượng một trang dán lên thân xe (kèm mã vạch)',
            )
          "
          @click="openTag"
        >
          {{ t('태그 출력', 'Print tag', 'タグ出力', '打印标签', 'In nhãn') }}
        </button>
      </div>
      <VehicleTagDialog v-if="tag" :tag="tag" @close="tag = null" />
      <VehicleCard v-if="card" :vehicle="card" @close="close" />
      <aside v-else class="ov-panel hs-panel">
        <header class="pv-card-head">
          <h2 class="mono">{{ selectedNo }}</h2>
          <button type="button" class="pv-btn small pv-right" @click="close">
            {{ t('닫기', 'Close', '閉じる', '关闭') }}
          </button>
        </header>
        <p v-if="detailError" class="hs-err" role="alert" data-test="detail-error">
          {{ detailError }}
        </p>
        <p v-else class="hs-ready">
          {{ detailLoading ? t('불러오는 중', 'Loading', '読込中', '正在加载') : '' }}
        </p>
      </aside>
    </div>
  </div>
</template>
