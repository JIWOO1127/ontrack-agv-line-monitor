<script setup>
import { uiText } from '../control/displayText'
// 구역 카드: 메인 라인·BF 구역 상태와 버퍼 점유, 그 구역 설비 목록(누르면 설비 카드), 셀이면 키트 재고
import { computed } from 'vue'
import { EQUIP_STATE_LABEL, ZONE_STATE_LABEL, hms, label, stateClass } from '../control/format'
import OvIcon from '../control/OvIcon.vue'
import KitStockList from '../control/KitStockList.vue'
import '../control/overlay.css'

const props = defineProps({
  zoneId: { type: String, required: true },
  zone: { type: Object, default: null }, // Zone | null (라인 상태 신호가 없는 구역)
  equipments: { type: Array, default: () => [] }, // 이 구역 설비
  kits: { type: Array, default: () => [] }, // 셀이면 키트 재고 (cellKitRows 중 이 구역)
})
const emit = defineEmits(['close', 'select', 'camera'])

const full = computed(() => {
  const z = props.zone
  return z?.bufferCapacity != null && z.bufferUsed != null && z.bufferUsed >= z.bufferCapacity
})
</script>

<template>
  <aside class="ov-card ov-panel" :aria-label="`${uiText('구역')} ${zoneId} ${uiText('상세')}`">
    <div class="ov-card-head">
      <span class="mono ov-card-id">{{ zoneId }}</span>
      <button
        type="button"
        class="ov-btn icon ov-close"
        :aria-label="uiText('닫기')"
        :title="uiText('닫기 (Esc)')"
        @click="emit('close')"
      >
        <OvIcon name="close" :size="14" />
      </button>
    </div>
    <dl class="ov-props">
      <dt>{{ uiText('구역 상태') }}</dt>
      <dd>
        <template v-if="zone">
          <b :class="stateClass(zone.state)">{{ label(ZONE_STATE_LABEL, zone.state) }}</b>
          <span class="ov-muted">
            · <span class="mono">{{ hms(zone.updatedAt) }}</span></span
          >
        </template>
        <span v-else class="ov-muted">{{ uiText('라인 상태 신호 없음') }}</span>
      </dd>
      <template v-if="zone?.bufferCapacity != null">
        <dt>{{ uiText('버퍼') }}</dt>
        <dd>
          <span class="mono" :class="{ 'is-warning': full }"
            >{{ zone.bufferUsed ?? '—' }}/{{ zone.bufferCapacity }}</span
          >{{ uiText('칸') }}
          <span v-if="full" class="is-warning"> {{ uiText('· 만차 (M5 막힘 위험)') }}</span>
        </dd>
      </template>
    </dl>
    <div class="ov-sec-title">
      <span
        >{{ uiText('설비') }} <span class="mono">{{ equipments.length }}</span></span
      >
    </div>
    <div v-if="!equipments.length" class="ov-empty">{{ uiText('이 구역 설비 정보 없음') }}</div>
    <button
      v-for="e in equipments"
      :key="e.equipId"
      type="button"
      class="eq"
      @click="emit('select', 'equipment', e.equipId)"
    >
      <span class="mono">{{ e.equipId }}</span>
      <b :class="stateClass(e.state)">{{ label(EQUIP_STATE_LABEL, e.state) }}</b>
    </button>
    <template v-if="kits.length">
      <div class="ov-sec-title">
        <span>{{ uiText('키트 재고') }}</span>
      </div>
      <KitStockList :rows="kits" compact />
    </template>
    <div class="ov-card-foot">
      <button
        type="button"
        class="ov-btn primary"
        data-test="act-focus"
        @click="emit('camera', 'focus')"
      >
        <OvIcon name="focus" :size="13" /> {{ uiText('3D에서 보기') }}
      </button>
    </div>
  </aside>
</template>

<style scoped>
.eq {
  display: flex;
  justify-content: space-between;
  width: 100%;
  padding: 7px 12px;
  border: 0;
  border-bottom: 1px solid var(--line);
  background: var(--surface);
  cursor: pointer;
  text-align: left;
}
.eq:hover {
  background: var(--surface-2);
}
</style>
