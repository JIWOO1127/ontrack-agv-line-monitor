<script setup>
// 설비 이력 (화면 설계서 §4): 상태가 바뀐 기록과 고장 코드.
// GET /api/equipments 목록에 설비마다 최근 20개(recent_events)가 들어 있어 한 번에 받는다(docs/api/tracking.md).
// 판정·키트 사용(equip/event)과 기간 조회는 서버 API가 생기면 붙인다.
import { computed, onMounted, ref } from 'vue'
import { fetchEquipments } from '@/api/plant'
import { fetchMasterSheets } from '@/api/masterData'
import { hms, label, mdhms } from '@/components/control/format'
import {
  EQUIP_EVENT_LABEL,
  equipZoneMap,
  filterEquipEvents,
  flattenEquipEvents,
  isFaultEvent,
} from '@/domain/history'
import EquipmentCard from '@/components/cards/EquipmentCard.vue'
import { csvName, equipEventCsv } from '@/domain/historyExport'
import { downloadText } from '@/components/plans/planTemplate'

const exportCsv = () => downloadText(csvName('설비'), equipEventCsv(rows.value))

const equipments = ref([])
const loading = ref(false)
const error = ref('')
const loadedAt = ref(null)
const filter = ref({ equipId: '', zoneId: '', faultOnly: false })
const selectedId = ref(null)
const zoneOf = ref({}) // 기준정보 설비 시트의 구역. 못 받으면 구역 칸은 '—'

async function loadZones() {
  try {
    zoneOf.value = equipZoneMap(await fetchMasterSheets())
  } catch {
    zoneOf.value = {}
  }
}

async function load() {
  loading.value = true
  try {
    equipments.value = (await fetchEquipments()) || []
    error.value = ''
    loadedAt.value = Date.now()
  } catch (e) {
    error.value = `설비 이력을 불러오지 못했습니다: ${e?.message || '알 수 없는 오류'}`
  } finally {
    loading.value = false
  }
}
onMounted(() => {
  load()
  loadZones()
})

const allRows = computed(() => flattenEquipEvents(equipments.value, zoneOf.value))
const rows = computed(() => filterEquipEvents(allRows.value, filter.value))
const equipIds = computed(() => equipments.value.map((e) => e.equipId).sort())
const zoneIds = computed(() => [...new Set(allRows.value.map((r) => r.zoneId).filter(Boolean))])
const selected = computed(
  () => equipments.value.find((e) => e.equipId === selectedId.value) || null,
)

function toggle(equipId) {
  selectedId.value = selectedId.value === equipId ? null : equipId
}
</script>

<template>
  <div class="hs-split">
    <section class="pv-card" aria-label="설비 이력">
      <header class="pv-card-head">
        <h2>설비</h2>
        <span class="sub"
          ><span class="mono">{{ rows.length }}</span
          >건</span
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
          @click="exportCsv"
        >
          CSV 내보내기
        </button>
      </header>

      <div class="hs-filters">
        <label
          >구역
          <select v-model="filter.zoneId" data-test="f-zone">
            <option value="">전체</option>
            <option v-for="z in zoneIds" :key="z" :value="z">{{ z }}</option>
          </select>
        </label>
        <label
          >설비
          <select v-model="filter.equipId" data-test="f-equip">
            <option value="">전체</option>
            <option v-for="id in equipIds" :key="id" :value="id">{{ id }}</option>
          </select>
        </label>
        <label
          ><input v-model="filter.faultOnly" type="checkbox" data-test="f-fault" /> 고장·통신
          끊김만</label
        >
      </div>
      <p class="hs-scope">
        설비마다 최근 20개 상태 변화입니다. 판정·키트 사용 기록과 기간 조회는 준비 중입니다.
      </p>
      <p v-if="error" class="hs-err" role="alert" data-test="error">{{ error }}</p>

      <div class="hs-tbl">
        <table>
          <thead>
            <tr>
              <th>시각</th>
              <th>설비</th>
              <th>구역</th>
              <th>내용</th>
              <th>상세(고장 코드)</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="r in rows"
              :key="r.key"
              class="hs-row"
              :class="{ 'is-selected': r.equipId === selectedId }"
              tabindex="0"
              data-test="equip-row"
              @click="toggle(r.equipId)"
              @keydown.enter="toggle(r.equipId)"
            >
              <td class="mono">{{ mdhms(r.ts) }}</td>
              <td class="mono">{{ r.equipId }}</td>
              <td class="mono">{{ r.zoneId ?? '—' }}</td>
              <td :class="{ 'hs-bad': isFaultEvent(r) }">
                {{ label(EQUIP_EVENT_LABEL, r.type || null) }}
              </td>
              <td class="wrap">{{ r.detail || '—' }}</td>
            </tr>
            <tr v-if="!rows.length">
              <td colspan="5" class="empty">
                {{
                  loading
                    ? '불러오는 중'
                    : allRows.length
                      ? '조건에 맞는 기록이 없습니다.'
                      : '설비 상태 기록이 없습니다.'
                }}
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <div v-if="selected" class="hs-detail" data-test="equip-detail">
      <EquipmentCard :equipment="selected" @close="selectedId = null" />
    </div>
  </div>
</template>
