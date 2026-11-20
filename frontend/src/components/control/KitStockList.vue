<script setup>
import { uiText } from './displayText'
// 셀 키트 재고 (설비 탭·구역 카드). 셀·키트마다 한 줄 (S4는 세 종류). 칸 막대 = 최대 재고, 진하게 = 지금 재고, 점선 = 재주문점.
// 서버가 재고를 아직 보내지 않으면 '서버 데이터 없음' (서버 T3-64). 음수(시뮬레이터 결품 허용)는 '결품 · 부족 n'
import { computed } from 'vue'
import { KIT_LEVEL_CLASS } from '@/domain/kitStock'
import { hms } from './format'

const props = defineProps({
  rows: { type: Array, default: () => [] }, // cellKitRows() 결과
  compact: { type: Boolean, default: false }, // 구역 카드 안 (셀 이름 생략)
})
const emit = defineEmits(['select'])
const anyLive = computed(() => props.rows.some((r) => r.qty != null))
const LEVEL_TEXT = { empty: '결품', low: '보충 필요' }
const pct = (v, max) => (max > 0 ? Math.max(0, Math.min(100, (v / max) * 100)) : 0)
</script>

<template>
  <div v-if="!rows.length" class="ov-empty">{{ uiText('기준정보에 재고 기준이 없습니다') }}</div>
  <template v-else>
    <div v-if="!anyLive" class="ov-empty" data-test="kit-no-data">
      {{ uiText('서버 데이터 없음 — 재고 기준(최대·재주문점)만 보입니다') }}
    </div>
    <component
      :is="compact ? 'div' : 'button'"
      v-for="(r, i) in rows"
      :key="`${r.zoneId}|${r.kitCode}`"
      :type="compact ? undefined : 'button'"
      class="kit"
      :class="{ compact }"
      data-test="kit-row"
      @click="!compact && emit('select', 'zone', r.zoneId)"
    >
      <span v-if="!compact" class="mono id">{{
        i && rows[i - 1].zoneId === r.zoneId ? '' : r.zoneId
      }}</span>
      <span class="mono ov-muted code" :title="r.kitName">{{ r.kitCode }}</span>
      <span class="bar" :title="`${uiText('재주문점')} ${r.reorderPoint}`">
        <i
          class="fill"
          :class="KIT_LEVEL_CLASS[r.level]"
          :style="{ width: `${pct(r.qty ?? 0, r.maxQty)}%` }"
        />
        <i
          v-if="r.inboundQty"
          class="inbound"
          :style="{
            left: `${pct(r.qty ?? 0, r.maxQty)}%`,
            width: `${pct(r.inboundQty, r.maxQty)}%`,
          }"
        />
        <i class="rop" :style="{ left: `${pct(r.reorderPoint, r.maxQty)}%` }" />
      </span>
      <span class="mono qty" :class="KIT_LEVEL_CLASS[r.level]" data-test="kit-qty"
        >{{ r.qty ?? '—' }}/{{ r.maxQty }}</span
      >
      <span class="note" :class="KIT_LEVEL_CLASS[r.level]">
        <template v-if="LEVEL_TEXT[r.level]">{{ uiText(LEVEL_TEXT[r.level]) }}</template>
        <template v-if="r.qty < 0"> · {{ uiText('부족') }} {{ -r.qty }}</template>
        <template v-if="r.inboundQty">
          <span class="ov-muted"> {{ uiText('공급 중') }} +{{ r.inboundQty }}</span></template
        >
        <span v-if="compact && r.updatedAt" class="mono ov-faint"> {{ hms(r.updatedAt) }}</span>
      </span>
    </component>
  </template>
</template>

<style scoped>
.kit {
  display: grid;
  grid-template-columns: 30px 56px 1fr 40px 76px;
  align-items: center;
  gap: 8px;
  width: 100%;
  padding: 6px 12px;
  border: 0;
  border-bottom: 1px solid var(--line);
  background: var(--surface);
  text-align: left;
  cursor: pointer;
}
.kit.compact {
  grid-template-columns: 56px 1fr 40px auto;
  cursor: default;
}
button.kit:hover {
  background: var(--surface-2);
}
.bar {
  position: relative;
  height: 8px;
  border-radius: 2px;
  background: var(--surface-2);
  overflow: hidden;
}
.bar i {
  position: absolute;
  top: 0;
  bottom: 0;
}
.fill {
  left: 0;
  background: var(--text-2);
}
.fill.is-warning {
  background: var(--warning);
}
.fill.is-critical {
  background: var(--critical);
}
.inbound {
  background: repeating-linear-gradient(90deg, var(--line-strong) 0 3px, transparent 3px 5px);
}
.rop {
  width: 0;
  border-left: 1px dashed var(--text-3);
}
.qty {
  text-align: right;
}
.note {
  font-size: 11px;
  white-space: nowrap;
}
</style>
