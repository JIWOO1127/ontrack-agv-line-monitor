<script setup>
import { uiText } from './displayText'
// 왼쪽 서랍 "설비" 탭 (목업 FE-EQP-01): 메인 라인 / 셀 / 검사·출고로 나눠 구역별 설비 상태와 지금 있는 차량.
// 구역 이름을 누르면 구역 카드, 설비를 누르면 설비 카드. 계산은 summary.equipmentGroups.
// 셀 묶음 맨 위에 셀 키트 재고(KitStockList, 계산은 domain/kitStock.js).
import { computed } from 'vue'
import { EQUIP_STATE_LABEL, hms, label, stateClass } from './format'
import { equipmentGroups } from './summary'
import { cellKitRows } from '@/domain/kitStock'
import KitStockList from './KitStockList.vue'

const props = defineProps({
  equipments: { type: [Array, Object], default: () => [] },
  vehicles: { type: [Array, Object], default: () => [] },
  kitStocks: { type: Object, default: () => ({}) },
  layout: { type: Object, default: null },
})
const emit = defineEmits(['select'])

const groups = computed(() => equipmentGroups(props.equipments, props.vehicles, props.layout))
const kits = computed(() => cellKitRows(props.layout, props.kitStocks))
const unitText = (u) => {
  if (u.state === 'UNKNOWN' && u.comm === 'LOST') return uiText('통신 끊김')
  if (u.state === 'UNKNOWN' && u.comm === 'NOT_MONITORED') return uiText('통신 감시 제외')
  if (u.state === 'UNKNOWN' && u.comm === 'NONE') return '—'
  return label(EQUIP_STATE_LABEL, u.state)
}
</script>

<template>
  <div v-if="!groups.length" class="ov-empty">{{ uiText('기준정보에 설비가 없습니다') }}</div>
  <template v-for="g in groups" :key="g.key">
    <div class="ov-sec-title">
      <span>{{ uiText(g.label) }}</span>
    </div>
    <template v-if="g.key === 'CELL' && kits.length">
      <div class="ov-sec-title kit-title">
        <span>{{ uiText('셀 키트 재고') }}</span>
      </div>
      <KitStockList :rows="kits" @select="(k, id) => emit('select', k, id)" />
    </template>
    <button
      v-for="d in g.devices || []"
      :key="d.id"
      type="button"
      class="unit device"
      data-test="device-row"
      @click="emit('select', 'equipment', d.id)"
    >
      <span class="mono">{{ d.id }}</span>
      <span class="ov-muted uname">{{ d.name }}</span>
      <span class="mono ov-faint rx" :title="uiText('마지막 수신')">{{
        d.updatedAt != null && !['NONE', 'NOT_MONITORED'].includes(d.comm) ? hms(d.updatedAt) : ''
      }}</span>
      <b :class="stateClass(d.state)">{{ unitText(d) }}</b>
    </button>
    <div v-for="z in g.zones" :key="z.zoneId" class="zone" data-test="equip-zone">
      <button type="button" class="zone-head" @click="emit('select', 'zone', z.zoneId)">
        <b class="mono">{{ z.zoneId }}</b>
        <span class="ov-muted name">{{ z.name }}</span>
        <span class="cars mono" :class="{ 'ov-faint': !z.vehicles.length }">{{
          z.vehicles.length ? z.vehicles.map((n) => n.slice(-4)).join(' · ') : uiText('차량 없음')
        }}</span>
      </button>
      <button
        v-for="u in z.units"
        :key="u.id"
        type="button"
        class="unit"
        data-test="equip-unit"
        @click="emit('select', 'equipment', u.id)"
      >
        <span class="mono">{{ u.id }}</span>
        <span class="ov-muted uname">{{ u.name }}</span>
        <b :class="stateClass(u.state)" data-test="equip-state">{{ unitText(u) }}</b>
      </button>
    </div>
  </template>
</template>

<style scoped>
.zone {
  border-bottom: 1px solid var(--line);
}
.zone-head,
.unit {
  display: grid;
  align-items: center;
  gap: 8px;
  width: 100%;
  border: 0;
  background: var(--surface);
  text-align: left;
  font-size: var(--fs-sm);
  cursor: pointer;
}
.zone-head {
  grid-template-columns: 40px 1fr auto;
  min-height: 30px;
  padding: 4px 12px;
}
.unit {
  grid-template-columns: 72px 1fr auto;
  min-height: 26px;
  padding: 2px 12px 2px 28px;
}
.device {
  grid-template-columns: 72px 1fr auto auto;
  padding-left: 12px;
  border-bottom: 1px solid var(--line);
}
.zone-head:hover,
.unit:hover {
  background: var(--surface-2);
}
.name,
.uname,
.cars {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.is-critical {
  color: var(--critical);
}
.is-warning {
  color: var(--warning);
}
.is-unknown {
  color: var(--unknown);
}
</style>
