<script setup>
// 히스토그램 (리드타임 분포 등). 기준선(markers: 중앙값·p90·이상치 울타리)은 세로 점선 + 라벨.
import { computed } from 'vue'
import { fmt, niceTicks, topRoundedBar } from './chartUtil'

const props = defineProps({
  bins: { type: Array, default: () => [] }, // [{from, to, count}]
  markers: { type: Array, default: () => [] }, // [{value, label}]
  unit: { type: String, default: '' },
  height: { type: Number, default: 180 },
  ariaLabel: { type: String, default: '분포 차트' },
})

const W = 640
const PAD = { l: 36, r: 12, t: 30, b: 22 }
const GAP = 2

const empty = computed(() => !props.bins.length || props.bins.every((b) => !(b.count > 0)))
const lo = computed(() => props.bins[0]?.from ?? 0)
const hi = computed(() => props.bins.at(-1)?.to ?? 1)
const ticks = computed(() => niceTicks(Math.max(0, ...props.bins.map((b) => b.count || 0))))
const top = computed(() => ticks.value.at(-1) || 1)
const plotH = computed(() => props.height - PAD.t - PAD.b)
const plotW = W - PAD.l - PAD.r
const xOf = (v) => PAD.l + ((v - lo.value) / (hi.value - lo.value || 1)) * plotW
const yOf = (v) => PAD.t + plotH.value - (v / top.value) * plotH.value

const bars = computed(() =>
  props.bins.map((b, i) => {
    const x = xOf(b.from) + GAP / 2
    const w = Math.max(1, xOf(b.to) - xOf(b.from) - GAP)
    const y = yOf(b.count || 0)
    return {
      i,
      x,
      w,
      d: topRoundedBar(x, y, w, PAD.t + plotH.value - y),
      title: `${fmt(b.from)}~${fmt(b.to)}${props.unit} ${b.count}건`,
    }
  }),
)
const edges = computed(() => {
  const all = [lo.value, ...props.bins.map((b) => b.to)]
  const every = Math.max(1, Math.ceil(all.length / 12))
  return all.filter((_, i) => i % every === 0 || i === all.length - 1)
})
// 기준선 라벨: 가까우면(60px 안) 위아래로 엇갈리게
const marks = computed(() => {
  const sorted = props.markers
    .filter((m) => Number.isFinite(m.value))
    .map((m) => ({ ...m, x: Math.min(W - PAD.r, Math.max(PAD.l, xOf(m.value))) }))
    .sort((a, b) => a.x - b.x)
  let lastX = -Infinity
  let row = 0
  return sorted.map((m) => {
    row = m.x - lastX < 60 ? 1 - row : 0
    lastX = m.x
    return { ...m, ly: row ? 22 : 10 }
  })
})
</script>

<template>
  <p v-if="empty" class="muted">표시할 값이 없습니다</p>
  <figure v-else class="chart" data-test="histogram">
    <svg
      :viewBox="`0 0 ${W} ${height}`"
      width="100%"
      :height="height"
      role="img"
      :aria-label="ariaLabel"
      preserveAspectRatio="none"
    >
      <g class="grid">
        <g v-for="t in ticks" :key="t">
          <line :x1="PAD.l" :x2="W - PAD.r" :y1="yOf(t)" :y2="yOf(t)" />
          <text :x="PAD.l - 6" :y="yOf(t) + 3" text-anchor="end">{{ fmt(t) }}</text>
        </g>
        <text
          v-for="e in edges"
          :key="`e${e}`"
          class="xl"
          :x="xOf(e)"
          :y="height - 6"
          text-anchor="middle"
        >
          {{ e === edges.at(-1) ? `${fmt(e)}${unit}` : fmt(e) }}
        </text>
      </g>
      <g v-for="b in bars" :key="b.i" class="bin" :data-test="`bin-${b.i}`">
        <title>{{ b.title }}</title>
        <rect class="hit" :x="b.x" :y="PAD.t" :width="b.w" :height="plotH" fill="transparent" />
        <path :d="b.d" class="seg" />
      </g>
      <g v-for="m in marks" :key="m.label" class="mark" data-test="marker">
        <line :x1="m.x" :x2="m.x" :y1="PAD.t - 4" :y2="PAD.t + plotH" />
        <text :x="m.x" :y="m.ly" text-anchor="middle">{{ m.label }}</text>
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
  overflow: visible;
}
.grid line {
  stroke: var(--line);
}
.grid text,
.xl {
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  fill: var(--text-3);
}
.seg {
  fill: var(--text-2);
  transition: opacity 0.1s;
}
.bin:hover .seg {
  opacity: 0.75;
}
.mark line {
  stroke: var(--text);
  stroke-dasharray: 3 3;
  stroke-width: 1;
}
.mark text {
  font-size: var(--fs-xs);
  fill: var(--text);
  font-family: var(--font-mono);
}
.muted {
  color: var(--text-3);
}
</style>
