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
import { useControlLocale } from '@/domain/controlLocale'

const { t } = useControlLocale()
const eventLabel = (type) =>
  ({
    RUN: t('가동', 'Running', '稼働', '运行'),
    IDLE: t('대기', 'Idle', '待機', '待机'),
    STOP: t('정지', 'Stopped', '停止', '停止'),
    FAULT: t('고장', 'Fault', '故障', '故障'),
    DOWN: t('고장', 'Fault', '故障', '故障'),
    COMM_LOST: t('통신 끊김', 'Communication lost', '通信切断', '通信中断'),
    RECOVER: t('복구', 'Recovered', '復旧', '恢复'),
    STATE: t('상태 변경', 'State changed', '状態変更', '状态变更'),
    JUDGMENT: t('판정', 'Judgment', '判定', '判定'),
    KIT_CONSUMED: t('키트 사용', 'Kit consumed', 'キット使用', '套件使用'),
  })[type] || label(EQUIP_EVENT_LABEL, type || null)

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
    error.value = `${t('설비 이력을 불러오지 못했습니다', 'Could not load equipment history', '設備履歴を読み込めませんでした', '无法加载设备历史')}: ${e?.message || t('알 수 없는 오류', 'Unknown error', '不明なエラー', '未知错误')}`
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
    <section
      class="pv-card"
      :aria-label="t('설비 이력', 'Equipment history', '設備履歴', '设备历史')"
    >
      <header class="pv-card-head">
        <h2>{{ t('설비', 'Equipment', '設備', '设备') }}</h2>
        <span class="sub"
          ><span class="mono">{{ rows.length }}</span
          >{{ t('건', ' total', '件', '条') }}</span
        >
        <span v-if="loadedAt" class="sub pv-right mono"
          >{{ hms(loadedAt) }} {{ t('기준', 'as of', '時点', '截至') }}</span
        >
        <button
          type="button"
          class="pv-btn"
          :class="{ 'pv-right': !loadedAt }"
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
          @click="exportCsv"
        >
          {{ t('CSV 내보내기', 'Export CSV', 'CSV出力', '导出CSV') }}
        </button>
      </header>

      <div class="hs-filters">
        <label
          >{{ t('구역', 'Zone', 'ゾーン', '区域') }}
          <select v-model="filter.zoneId" data-test="f-zone">
            <option value="">{{ t('전체', 'All', 'すべて', '全部') }}</option>
            <option v-for="z in zoneIds" :key="z" :value="z">{{ z }}</option>
          </select>
        </label>
        <label
          >{{ t('설비', 'Equipment', '設備', '设备') }}
          <select v-model="filter.equipId" data-test="f-equip">
            <option value="">{{ t('전체', 'All', 'すべて', '全部') }}</option>
            <option v-for="id in equipIds" :key="id" :value="id">{{ id }}</option>
          </select>
        </label>
        <label
          ><input v-model="filter.faultOnly" type="checkbox" data-test="f-fault" />
          {{
            t(
              '고장·통신 끊김만',
              'Faults and communication loss only',
              '故障・通信切断のみ',
              '仅故障和通信中断',
            )
          }}</label
        >
      </div>
      <p class="hs-scope">
        {{
          t(
            '설비마다 최근 20개 상태 변화입니다. 판정·키트 사용 기록과 기간 조회는 준비 중입니다.',
            'Shows the 20 most recent state changes per equipment. Decision, kit-usage, and date-range history are being prepared.',
            '設備ごとの直近20件の状態変化です。判定・キット使用履歴と期間検索は準備中です。',
            '显示每台设备最近20次状态变化。判定、套件使用记录及时间范围查询正在准备中。',
          )
        }}
      </p>
      <p v-if="error" class="hs-err" role="alert" data-test="error">{{ error }}</p>

      <div class="hs-tbl">
        <table>
          <thead>
            <tr>
              <th>{{ t('시각', 'Time', '時刻', '时间') }}</th>
              <th>{{ t('설비', 'Equipment', '設備', '设备') }}</th>
              <th>{{ t('구역', 'Zone', 'ゾーン', '区域') }}</th>
              <th>{{ t('내용', 'Event', '内容', '内容') }}</th>
              <th>
                {{
                  t(
                    '상세(고장 코드)',
                    'Detail (fault code)',
                    '詳細（故障コード）',
                    '详情（故障代码）',
                  )
                }}
              </th>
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
                {{ eventLabel(r.type) }}
              </td>
              <td class="wrap">{{ r.detail || '—' }}</td>
            </tr>
            <tr v-if="!rows.length">
              <td colspan="5" class="empty">
                {{
                  loading
                    ? t('불러오는 중', 'Loading', '読込中', '正在加载')
                    : allRows.length
                      ? t(
                          '조건에 맞는 기록이 없습니다.',
                          'No records match the filters.',
                          '条件に一致する履歴はありません。',
                          '没有符合条件的记录。',
                        )
                      : t(
                          '설비 상태 기록이 없습니다.',
                          'No equipment state history.',
                          '設備状態の履歴はありません。',
                          '没有设备状态记录。',
                        )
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
