<script setup>
// 가로 막대 (설비 정지 상위·반복 경보 상위 등). 길이는 최댓값 기준, 오른쪽에 값과 note.
import { computed } from 'vue'
import { fmt, rightRoundedBar } from './chartUtil'

const props = defineProps({
  rows: { type: Array, default: () => [] }, // [{label, value, valueText?, note?}]
  ariaLabel: { type: String, default: '가로 막대 차트' },
})

const W = 640
const ROW = 26
const LABEL_W = 140
const VALUE_W = 130
const BAR_H = 12

const empty = computed(() => !props.rows.length || props.rows.every((r) => !(r.value > 0)))
const height = computed(() => props.rows.length * ROW + 4)
const max = computed(() => Math.max(...props.rows.map((r) => r.value || 0), 0) || 1)
const barMax = W - LABEL_W - VALUE_W - 8
// 라벨이 길면 말줄임 (한 글자 약 7px로 어림)
const clip = (s) => {
  const str = String(s ?? '')
  const maxChars = Math.floor((LABEL_W - 8) / 7)
  return str.length > maxChars ? `${str.slice(0, maxChars - 1)}…` : str
}
const bars = computed(() =>
  props.rows.map((r, i) => {
    const y = i * ROW + (ROW - BAR_H) / 2
    const w = ((r.value || 0) / max.value) * barMax
    return {
      i,
      y,
      w,
      d: rightRoundedBar(LABEL_W, y, w, BAR_H),
      label: clip(r.label),
      full: String(r.label ?? ''),
      text: r.valueText ?? fmt(r.value || 0),
      note: r.note ?? '',
      title: `${r.label} ${r.valueText ?? fmt(r.value || 0)}${r.note ? ` · ${r.note}` : ''}`,
    }
  }),
)
</script>

<template>
  <p v-if="empty" class="muted">표시할 값이 없습니다</p>
  <figure v-else class="chart" data-test="hbar-chart">
    <svg
      :viewBox="`0 0 ${W} ${height}`"
      width="100%"
      :height="height"
      role="img"
      :aria-label="ariaLabel"
    >
      <g v-for="b in bars" :key="b.i" class="row" :data-test="`hbar-${b.i}`">
        <title>{{ b.title }}</title>
        <rect class="hit" x="0" :y="b.i * ROW" :width="W" :height="ROW" fill="transparent" />
        <text class="lb" x="0" :y="b.y + BAR_H - 2">{{ b.label }}</text>
        <rect class="track" :x="LABEL_W" :y="b.y" :width="barMax" :height="BAR_H" />
        <path :d="b.d" class="seg" :data-w="b.w" />
        <text class="val" :x="LABEL_W + barMax + 8" :y="b.y + BAR_H - 2">{{ b.text }}</text>
        <text v-if="b.note" class="note" :x="W" :y="b.y + BAR_H - 2" text-anchor="end">
          {{ b.note }}
        </text>
      </g>
    </svg>
  </figure>
</template>

<style scoped>
.chart {
  margin: 0;
}
svg {
  display: block;
}
.lb {
  font-size: var(--fs-sm);
  fill: var(--text);
}
.val {
  font-family: var(--font-mono);
  font-size: var(--fs-sm);
  fill: var(--text-2);
}
.note {
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  fill: var(--text-3);
}
.track {
  fill: var(--surface-2);
}
.seg {
  fill: var(--text-2);
  transition: opacity 0.1s;
}
.row:hover .seg {
  opacity: 0.75;
}
.muted {
  color: var(--text-3);
}
</style>
