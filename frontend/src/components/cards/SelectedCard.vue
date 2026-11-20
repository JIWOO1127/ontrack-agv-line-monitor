<script setup>
import { uiText } from '../control/displayText'
// 선택 카드 자리: plant.selected({ kind, id }) 하나만 보인다. AGV | 설비 | 구역 | 차량 | 충전소
// 찾는 대상이 아직 없으면(수신 전·보관 기간 지남) 빈 카드에 안내를 보인다.
import { computed } from 'vue'
import { toList } from '../control/summary'
import AgvCard from './AgvCard.vue'
import ChargerCard from './ChargerCard.vue'
import EquipmentCard from './EquipmentCard.vue'
import VehicleCard from './VehicleCard.vue'
import { entryWait } from '@/domain/entryWait'
import { agvBatteryLow } from '@/domain/master/adapter'
import { chargerInfo } from '@/domain/chargers'
import { cellKitRows } from '@/domain/kitStock'
import ZoneCard from './ZoneCard.vue'
import OvIcon from '../control/OvIcon.vue'
import '../control/overlay.css'

const props = defineProps({
  selected: { type: Object, default: null }, // { kind, id } | null
  agvs: { type: Object, default: () => ({}) },
  equipments: { type: Object, default: () => ({}) },
  zones: { type: Object, default: () => ({}) },
  vehicles: { type: Object, default: () => ({}) },
  tasks: { type: Object, default: () => ({}) },
  stations: { type: Object, default: () => ({}) }, // layout.STATIONS (입구 대기 판단)
  extraVehicle: { type: Object, default: null }, // 목록에 없어 따로 조회한 차량
  loading: { type: Boolean, default: false },
  canHistory: { type: Boolean, default: false }, // 이력 화면이 있으면 차량 카드에 '이력에서 보기'
  layout: { type: Object, default: null }, // buildLayout 결과 (차량 카드의 셀 이름)
  kitStocks: { type: Object, default: () => ({}) }, // 셀 키트 재고 (구역 카드)
  stalled: { type: Object, default: () => ({}) }, // AGV ID → 진행 없음 경보 (summary.stalledByAgv)
})
const emit = defineEmits(['close', 'select', 'camera', 'history'])

const kind = computed(() => props.selected?.kind || null)
const id = computed(() => props.selected?.id ?? null)
const agv = computed(() => (kind.value === 'agv' ? props.agvs?.[id.value] || null : null))
const agvTask = computed(() => (agv.value?.taskId ? props.tasks?.[agv.value.taskId] || null : null))
const equipment = computed(() =>
  kind.value === 'equipment' ? props.equipments?.[id.value] || null : null,
)
const vehicle = computed(() => {
  if (kind.value !== 'vehicle') return null
  const v = props.vehicles?.[id.value]
  if (v) return v
  return props.extraVehicle?.bodyNo === id.value ? props.extraVehicle : null
})
// 사양 → 셀 (기준정보 SPEC_CELL + 구역 이름)
const vehicleCell = computed(() => {
  const id = vehicle.value ? props.layout?.SPEC_CELL?.[vehicle.value.spec] : null
  return id ? { id, name: props.layout?.zoneById?.[id]?.name || '' } : null
})
const vehicleWait = computed(() => entryWait(vehicle.value, props.tasks, props.stations))
const zoneEquip = computed(() =>
  kind.value === 'zone'
    ? toList(props.equipments)
        .filter((e) => e.zoneId === id.value)
        .sort((a, b) => (a.equipId < b.equipId ? -1 : 1))
    : [],
)
const charger = computed(() =>
  kind.value === 'charger' ? chargerInfo(props.layout, id.value, props.agvs, props.tasks) : null,
)
const zoneKits = computed(() =>
  kind.value === 'zone'
    ? cellKitRows(props.layout, props.kitStocks).filter((r) => r.zoneId === id.value)
    : [],
)
const KIND_LABEL = {
  agv: 'AGV',
  equipment: '설비',
  vehicle: '차량',
  zone: '구역',
  charger: '충전소',
}
const missing = computed(() => {
  if (!kind.value || kind.value === 'zone') return false
  return !(agv.value || equipment.value || vehicle.value || charger.value)
})
const relay = (k, v) => emit('select', k, v)
</script>

<template>
  <AgvCard
    v-if="agv"
    :key="`a-${id}`"
    :agv="agv"
    :task="agvTask"
    :battery-low="agvBatteryLow(layout, id)"
    :stalled="stalled?.[id] || null"
    @close="emit('close')"
    @select="relay"
    @camera="emit('camera', $event)"
  />
  <EquipmentCard
    v-else-if="equipment"
    :key="`e-${id}`"
    :equipment="equipment"
    @close="emit('close')"
    @select="relay"
    @camera="emit('camera', $event)"
  />
  <VehicleCard
    v-else-if="vehicle"
    :key="`v-${id}`"
    :vehicle="vehicle"
    :wait="vehicleWait"
    :tasks="tasks"
    :stations="stations"
    :can-history="canHistory"
    :cell="vehicleCell"
    @camera="emit('camera', $event)"
    @history="emit('history', $event)"
    @close="emit('close')"
    @select="relay"
  />
  <ZoneCard
    v-else-if="kind === 'zone'"
    :key="`z-${id}`"
    :zone-id="String(id)"
    :zone="zones?.[id] || null"
    :equipments="zoneEquip"
    :kits="zoneKits"
    @close="emit('close')"
    @select="relay"
    @camera="emit('camera', $event)"
  />
  <ChargerCard
    v-else-if="charger"
    :key="`c-${id}`"
    :info="charger"
    @close="emit('close')"
    @select="relay"
    @camera="emit('camera', $event)"
  />
  <aside v-else-if="missing" class="ov-card ov-panel" data-test="missing">
    <div class="ov-card-head">
      <span class="mono ov-card-id">{{ id }}</span>
      <button
        type="button"
        class="ov-btn icon ov-close"
        :aria-label="uiText('닫기')"
        @click="emit('close')"
      >
        <OvIcon name="close" :size="14" />
      </button>
    </div>
    <div class="ov-empty">
      {{
        loading
          ? `${uiText(KIND_LABEL[kind] || '')} ${uiText('정보를 불러오는 중')}`
          : `${uiText(KIND_LABEL[kind] || '')} ${uiText('정보 없음 (아직 수신 전이거나 보관 기간이 지남)')}`
      }}
    </div>
  </aside>
</template>
