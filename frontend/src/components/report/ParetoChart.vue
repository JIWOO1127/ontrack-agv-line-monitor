<script setup>
// 파레토: 막대 = 항목별 비중(%), 점선 = 누적 비중(%). 같은 0~100% 눈금을 쓴다 → 막대와 선을 한 축에서 읽는다.
import { computed } from 'vue'
import { fmt } from './chartUtil'

const props = defineProps({
  // [{label, name?, count, pct, cumPct}]  이미 많은 순으로 정렬된 상위 항목. label = 아래 글자(짧게), name = 호버 설명
  rows: { type: Array, default: () => [] },
  height: { type: Number, default: 214 },
  ariaLabel: { type: String, default: '파레토 차트' },
})

const W = 640
const PAD = { l: 40, r: 12, t: 16, b: 42 }
const plotW = W - PAD.l - PAD.r
const plotH = computed(() => props.height - PAD.t - PAD.b)
const yOf = (p) => PAD.t + plotH.value - (Math.min(100, Math.max(0, p)) / 100) * plotH.value
const slot = computed(() => plotW / Math.max(1, props.rows.length))
const barW = computed(() => Math.max(8, Math.min(56, slot.value - 14)))
const empty = computed(() => !props.rows.length)
const clip = (s) => (String(s).length > 9 ? `${String(s).slice(0, 8)}…` : String(s))

const bars = computed(() =>
  props.rows.map((r, i) => {
    const cx = PAD.l + i * slot.value + slot.value / 2
    return {
      i,
      cx,
      x: cx - barW.value / 2,
      y: yOf(r.pct),
      h: yOf(0) - yOf(r.pct),
      cy: yOf(r.cumPct),
      label: clip(r.label),
      title: `${r.label}${r.name ? ` ${r.name}` : ''} ${r.count}건 · 비중 ${fmt(r.pct)}% · 누적 ${fmt(r.cumPct)}%`,
    }
  }),
)
const cumLine = computed(() =>
  bars.value.map((b) => `${b.cx.toFixed(1)},${b.cy.toFixed(1)}`).join(' '),
)
</script>

<template>
  <p v-if="empty" class="muted">표시할 값이 없습니다</p>
  <figure v-else class="pareto" data-test="pareto">
    <ul class="legend" data-test="legend">
      <li><span class="sw bar" />사유별 비중</li>
      <li><span class="sw line" />누적 비중 (점선)</li>
    </ul>
    <svg
      :viewBox="`0 0 ${W} ${height}`"
      width="100%"
      :height="height"
      role="img"
      :aria-label="ariaLabel"
      preserveAspectRatio="none"
    >
      <g class="grid">
        <g v-for="t in [0, 25, 50, 75, 100]" :key="t">
          <line :x1="PAD.l" :x2="W - PAD.r" :y1="yOf(t)" :y2="yOf(t)" />
          <text :x="PAD.l - 6" :y="yOf(t) + 3" text-anchor="end">{{ t }}%</text>
        </g>
      </g>
      <g v-for="b in bars" :key="b.i" class="col" :data-test="`pareto-${b.i}`">
        <title>{{ b.title }}</title>
        <rect
          class="hit"
          :x="b.x - 6"
          :y="PAD.t"
          :width="barW + 12"
          :height="plotH"
          fill="transparent"
        />
        <rect :x="b.x" :y="b.y" :width="barW" :height="Math.max(0, b.h)" rx="3" class="barfill" />
        <text :x="b.cx" :y="b.y - 4" text-anchor="middle" class="vl">
          {{ fmt(rows[b.i].pct) }}%
        </text>
        <text :x="b.cx" :y="height - 22" text-anchor="middle" class="xl">{{ b.label }}</text>
        <text :x="b.cx" :y="height - 8" text-anchor="middle" class="xl">
          {{ rows[b.i].count }}건
        </text>
      </g>
      <polyline :points="cumLine" fill="none" class="cum" data-test="pareto-cum" />
      <circle v-for="b in bars" :key="`c${b.i}`" :cx="b.cx" :cy="b.cy" r="3.5" class="cumdot" />
    </svg>
  </figure>
</template>

<style scoped>
.pareto {
  margin: 0;
}
svg {
  display: block;
  overflow: visible;
}
.grid line {
  stroke: var(--line);
  stroke-width: 1;
}
.grid text,
.xl {
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  fill: var(--text-3);
}
.vl {
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  fill: var(--text);
}
.barfill {
  fill: var(--rp-blue, #2a78d6);
}
.col:hover .barfill {
  opacity: 0.75;
}
.cum {
  stroke: var(--text-2);
  stroke-width: 1.5;
  stroke-dasharray: 5 4;
}
.cumdot {
  fill: #fff;
  stroke: var(--text-2);
  stroke-width: 1.5;
}
.legend {
  display: flex;
  gap: 16px;
  list-style: none;
  margin: 0 0 4px;
  padding: 0;
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.sw {
  display: inline-block;
  margin-right: 6px;
  vertical-align: middle;
}
.sw.bar {
  width: 12px;
  height: 12px;
  border-radius: 2px;
  background: var(--rp-blue, #2a78d6);
}
.sw.line {
  width: 18px;
  border-top: 2px dashed var(--text-2);
}
.muted {
  color: var(--text-3);
}
</style>
