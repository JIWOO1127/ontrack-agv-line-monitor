<script setup>
// 미터 목록 (공정 부하율, AGV 배터리, 키트 재고, 판정 공정별 NG율). 막대 길이 = value / max.
// mark = 기준 눈금(검은 선: 부족 기준·처리 한계). faint = 표본이 적어 연하게. chip = 상태 글자(색과 함께 글자로도 알린다).
// color = 이 행만 다른 색(맥락 값은 회색). 없으면 파랑.
import { computed } from 'vue'
import { fmt } from './chartUtil'

const props = defineProps({
  // [{label, value, valueText?, mark?, markTitle?, chip?, tone?: 'warn'|'bad'|'ok', faint?, note?, title?}]
  rows: { type: Array, default: () => [] },
  max: { type: Number, default: 100 },
  labelWidth: { type: Number, default: 56 },
  valueWidth: { type: Number, default: 64 },
  chipWidth: { type: Number, default: 64 },
  ariaLabel: { type: String, default: '미터 목록' },
})

const empty = computed(() => !props.rows.length)
const pct = (v) => `${Math.min(100, Math.max(0, ((Number(v) || 0) / props.max) * 100))}%`
const gridStyle = computed(() => ({
  gridTemplateColumns: `${props.labelWidth}px 1fr ${props.valueWidth}px ${props.chipWidth}px`,
}))
</script>

<template>
  <p v-if="empty" class="muted">표시할 값이 없습니다</p>
  <div v-else class="ml-list" role="img" :aria-label="ariaLabel" data-test="meter-list">
    <div
      v-for="(r, i) in rows"
      :key="i"
      class="ml"
      :style="gridStyle"
      :title="r.title ?? `${r.label} ${r.valueText ?? fmt(r.value)}${r.note ? ` · ${r.note}` : ''}`"
      data-test="meter-row"
    >
      <b class="mono">{{ r.label }}</b>
      <div class="mt">
        <i
          :class="{ faint: r.faint }"
          :style="{ width: pct(r.value), background: r.color }"
          data-test="meter-fill"
        />
        <u
          v-if="r.mark != null"
          :style="{ left: pct(r.mark) }"
          :title="r.markTitle"
          data-test="meter-mark"
        />
      </div>
      <span class="mono val">{{ r.valueText ?? fmt(r.value) }}</span>
      <span v-if="r.chip" :class="['chip', r.tone || 'warn']" data-test="meter-chip">{{
        r.chip
      }}</span>
      <span v-else />
    </div>
  </div>
</template>

<style scoped>
.ml {
  display: grid;
  gap: 8px;
  align-items: center;
  margin: 7px 0;
}
.mono {
  font-family: var(--font-mono);
  font-size: var(--fs-sm);
}
.val {
  text-align: right;
}
.mt {
  position: relative;
  height: 12px;
  background: var(--surface-3);
  border-radius: 4px;
}
.mt i {
  position: absolute;
  left: 0;
  top: 0;
  height: 100%;
  background: var(--rp-blue, #2a78d6);
  border-radius: 4px;
}
.mt i.faint {
  background: #9ec5f4;
}
.mt u {
  position: absolute;
  top: -3px;
  bottom: -3px;
  width: 2px;
  margin-left: -1px;
  background: var(--text);
  text-decoration: none;
}
.chip {
  display: inline-block;
  border-radius: var(--radius);
  padding: 0 7px;
  font-size: var(--fs-xs);
  text-align: center;
  color: var(--text);
}
.chip.warn {
  background: var(--warning-bg);
  border: 1px solid var(--warning);
}
.chip.bad {
  background: var(--critical-bg);
  border: 1px solid var(--critical);
}
.chip.ok {
  background: var(--surface-2);
  border: 1px solid var(--line-strong);
}
.muted {
  color: var(--text-3);
}
</style>
