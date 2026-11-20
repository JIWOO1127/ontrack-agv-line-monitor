<script setup>
import { uiText } from './displayText'
// 왼쪽 서랍 "AGV" 탭 (목업 FE-FLT-01): 기준정보 AGV 전부, 상태·배터리·마지막 노드·현재 작업.
// 줄을 누르면 AGV 카드(select). 계산은 summary.fleetRows.
import { computed } from 'vue'
import { AGV_KIND_LABEL } from './format'
import { AGV_STATE_TEXT, fleetRows, fleetSummary } from './summary'

const props = defineProps({
  agvs: { type: [Array, Object], default: () => [] },
  layout: { type: Object, default: null },
})
const emit = defineEmits(['select'])

const rows = computed(() => fleetRows(props.agvs, props.layout))
const sum = computed(() => fleetSummary(rows.value, props.layout))
const stateCls = (s) =>
  s === 'ERROR' ? 'is-warning' : s === 'LOST' || s === 'NONE' ? 'is-unknown' : ''
</script>

<template>
  <div class="ov-sec-title" data-test="fleet-summary">
    <span
      >{{ uiText('가용') }} <span class="mono">{{ sum.available }}/{{ sum.total }}</span></span
    >
    <span v-if="sum.master != null" class="ov-faint" style="font-weight: 400"
      >{{ uiText('기준정보') }} <span class="mono">{{ sum.master }}</span
      >{{ uiText('대') }}</span
    >
  </div>
  <div v-if="!rows.length" class="ov-empty">{{ uiText('AGV 없음') }}</div>
  <button
    v-for="r in rows"
    :key="r.agvId"
    type="button"
    class="row fleet"
    data-test="fleet-row"
    @click="emit('select', 'agv', r.agvId)"
  >
    <span class="mono body">{{ r.agvId }}</span>
    <span class="spec">{{
      uiText((AGV_KIND_LABEL[r.kind] || r.kind || '—').replace(' AGV', ''))
    }}</span>
    <span class="step">
      <b :class="stateCls(r.state)">{{ uiText(AGV_STATE_TEXT[r.state]) }}</b>
      <span v-if="r.reason" class="ov-muted"> · {{ uiText(r.reason) }}</span>
      <span v-else-if="r.taskId" class="ov-muted mono"> · {{ r.taskId }}</span>
      <span v-else-if="r.node" class="ov-faint mono"> · {{ r.node }}</span>
    </span>
    <span class="tail mono" :class="{ 'is-warning': r.batteryLow }" data-test="fleet-battery">{{
      r.battery != null ? `${Math.round(r.battery)}%` : '—'
    }}</span>
  </button>
</template>

<style scoped>
.row {
  display: grid;
  grid-template-columns: 72px 32px 1fr auto;
  align-items: center;
  gap: 8px;
  width: 100%;
  min-height: 34px;
  padding: 4px 12px;
  border: 0;
  border-bottom: 1px solid var(--line);
  background: var(--surface);
  text-align: left;
  font-size: var(--fs-sm);
  cursor: pointer;
}
.row:hover {
  background: var(--surface-2);
}
.body {
  font-weight: 600;
}
.spec {
  color: var(--text-2);
}
.step {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.is-warning {
  color: var(--warning);
}
.is-unknown {
  color: var(--unknown);
}
</style>
