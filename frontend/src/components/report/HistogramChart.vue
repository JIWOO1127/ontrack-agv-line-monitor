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
const PAD = { l: 36, r: 12, b: 22 }
const GAP = 2
const MARK_ROW = 14 // 기준선 라벨 한 줄 높이
const MARK_PAD = 4 // 같은 줄에서 라벨 사이 최소 간격

// 라벨 폭 어림: 한글은 넓게, 영문·숫자는 좁게. 화면 폭에 따라 글자가 늘고 줄어도 겹치지 않게 넉넉히 잡는다
const labelW = (s) => [...String(s)].reduce((w, c) => w + (c.charCodeAt(0) > 127 ? 12 : 7), 0)

const empty = computed(() => !props.bins.length || props.bins.every((b) => !(b.count > 0)))
const lo = computed(() => props.bins[0]?.from ?? 0)
const hi = computed(() => props.bins.at(-1)?.to ?? 1)
const ticks = computed(() => niceTicks(Math.max(0, ...props.bins.map((b) => b.count || 0))))
const top = computed(() => ticks.value.at(-1) || 1)
const plotW = W - PAD.l - PAD.r
const xOf = (v) => PAD.l + ((v - lo.value) / (hi.value - lo.value || 1)) * plotW

const bars = computed(() =>
  props.bins.map((b, i) => {
    const x = xOf(b.from) + GAP / 2
    const w = Math.max(1, xOf(b.to) - xOf(b.from) - GAP)
    const y = yOf(b.count || 0)
    return {
      i,
      x,
      w,
      d: topRoundedBar(x, y, w, padT.value + plotH.value - y),
      title: `${fmt(b.from)}~${fmt(b.to)}${props.unit} ${b.count}건`,
    }
  }),
)
const edges = computed(() => {
  const all = [lo.value, ...props.bins.map((b) => b.to)]
  const every = Math.max(1, Math.ceil(all.length / 12))
  return all.filter((_, i) => i % every === 0 || i === all.length - 1)
})
// 기준선 라벨: 왼쪽부터 놓되, 앞 라벨과 가로로 겹치면 겹치지 않는 가장 위 줄로 내린다(줄 수는 필요한 만큼)
const marks = computed(() => {
  const sorted = props.markers
    .filter((m) => Number.isFinite(m.value))
    .map((m) => ({ ...m, x: Math.min(W - PAD.r, Math.max(PAD.l, xOf(m.value))) }))
    .sort((a, b) => a.x - b.x)
  const rowEnd = [] // 줄마다 마지막 라벨의 오른쪽 끝
  return sorted.map((m) => {
    const w = labelW(m.label)
    let row = rowEnd.findIndex((end) => m.x - w / 2 >= end + MARK_PAD)
    if (row < 0) row = rowEnd.length
    rowEnd[row] = m.x + w / 2
    return { ...m, row, ly: 10 + row * MARK_ROW }
  })
})
const markRows = computed(() => Math.max(2, ...marks.value.map((m) => m.row + 1)))
// 위쪽 여백: 라벨 줄이 늘면 막대 칸이 아래로 밀린다(두 줄까지는 예전과 같은 30)
const padT = computed(() => Math.max(30, 6 + markRows.value * MARK_ROW))
const plotH = computed(() => props.height - padT.value - PAD.b)
const yOf = (v) => padT.value + plotH.value - (v / top.value) * plotH.value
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
        <rect class="hit" :x="b.x" :y="padT" :width="b.w" :height="plotH" fill="transparent" />
        <path :d="b.d" class="seg" />
      </g>
      <g v-for="m in marks" :key="m.label" class="mark" data-test="marker">
        <line :x1="m.x" :x2="m.x" :y1="padT - 4" :y2="padT + plotH" />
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
