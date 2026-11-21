<script setup>
// 세로 누적 막대 (시간대별 발생 등). 계열이 2개 이상이면 범례. 막대마다 <title>로 값.
import { computed } from 'vue'
import { fmt, niceTicks, topRoundedBar } from './chartUtil'

const props = defineProps({
  buckets: { type: Array, default: () => [] }, // [{label, values: number[]}]
  series: { type: Array, default: () => [] }, // [{name, color}]
  unit: { type: String, default: '' },
  height: { type: Number, default: 180 },
  highlight: { type: Number, default: null },
  // 기준선 {value, label}: 시간당 계획처럼 막대와 비교할 값 (눈금 끝도 이 값까지 늘린다)
  refLine: { type: Object, default: null },
  intY: { type: Boolean, default: false }, // 건수처럼 정수 눈금만
  ariaLabel: { type: String, default: '막대 차트' },
})

const W = 640
const PAD = { l: 36, r: 8, t: 10, b: 22 }
const GAP = 2

const totals = computed(() =>
  props.buckets.map((b) => (b.values || []).reduce((s, v) => s + (Number(v) || 0), 0)),
)
const empty = computed(() => !props.buckets.length || totals.value.every((t) => t <= 0))
const ticks = computed(() =>
  niceTicks(Math.max(0, props.refLine?.value || 0, ...totals.value), 4, props.intY ? 1 : 0),
)
const top = computed(() => ticks.value.at(-1) || 1)
const plotH = computed(() => props.height - PAD.t - PAD.b)
const plotW = W - PAD.l - PAD.r
const slot = computed(() => plotW / Math.max(1, props.buckets.length))
const barW = computed(() => Math.max(1, Math.min(28, slot.value - GAP)))
const yOf = (v) => PAD.t + plotH.value - (v / top.value) * plotH.value
const colorOf = (i) => props.series[i]?.color || 'var(--text-2)'

// 최대 12개만 x 라벨
const labelEvery = computed(() => Math.max(1, Math.ceil(props.buckets.length / 12)))

const bars = computed(() =>
  props.buckets.map((b, i) => {
    const x = PAD.l + i * slot.value + (slot.value - barW.value) / 2
    let acc = 0
    const vals = b.values || []
    const segs = []
    vals.forEach((raw, si) => {
      const v = Number(raw) || 0
      if (v <= 0) return
      const y0 = yOf(acc)
      acc += v
      const y1 = yOf(acc)
      segs.push({ si, v, y: y1, h: Math.max(0, y0 - y1) })
    })
    // 맨 위 조각만 둥글게. 위에 쌓인 조각은 아래쪽 2px를 비워 간격을 둔다
    const shapes = segs.map((s, k) => {
      const isTop = k === segs.length - 1
      const h = k > 0 ? Math.max(0, s.h - GAP) : s.h
      const d = isTop
        ? topRoundedBar(x, s.y, barW.value, h)
        : `M${x},${s.y}h${barW.value}v${h}h${-barW.value}Z`
      return { ...s, h, d }
    })
    const parts =
      props.series.length > 1
        ? vals
            .map((v, si) => `${props.series[si]?.name ?? ''} ${fmt(Number(v) || 0)}${props.unit}`)
            .join(' · ')
        : `${fmt(totals.value[i])}${props.unit}`
    return { i, x, label: b.label, shapes, title: `${b.label} ${parts}`, total: totals.value[i] }
  }),
)
</script>

<template>
  <p v-if="empty" class="muted">표시할 값이 없습니다</p>
  <figure v-else class="chart" data-test="column-chart">
    <ul v-if="series.length > 1" class="legend" data-test="legend">
      <li v-for="s in series" :key="s.name">
        <span class="sw" :style="{ background: s.color }" />{{ s.name }}
      </li>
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
        <g v-for="t in ticks" :key="t">
          <line :x1="PAD.l" :x2="W - PAD.r" :y1="yOf(t)" :y2="yOf(t)" />
          <text :x="PAD.l - 6" :y="yOf(t) + 3" text-anchor="end">{{ fmt(t) }}</text>
        </g>
      </g>
      <g v-if="refLine && refLine.value > 0" class="ref" data-test="ref-line">
        <title>{{ refLine.label }} {{ fmt(refLine.value) }}{{ unit }}</title>
        <line :x1="PAD.l" :x2="W - PAD.r" :y1="yOf(refLine.value)" :y2="yOf(refLine.value)" />
        <text :x="PAD.l + 4" :y="yOf(refLine.value) - 5">
          {{ refLine.label }} {{ fmt(refLine.value) }}
        </text>
      </g>
      <g
        v-for="b in bars"
        :key="b.i"
        :class="['col', { hl: highlight === b.i }]"
        :data-test="`col-${b.i}`"
      >
        <title>{{ b.title }}</title>
        <rect
          class="hit"
          :x="b.x - 2"
          :y="PAD.t"
          :width="barW + 4"
          :height="plotH"
          fill="transparent"
        />
        <path v-for="sh in b.shapes" :key="sh.si" :d="sh.d" :fill="colorOf(sh.si)" class="seg" />
        <text
          v-if="b.i % labelEvery === 0 || highlight === b.i"
          class="xl"
          :x="b.x + barW / 2"
          :y="height - 6"
          text-anchor="middle"
        >
          {{ b.label }}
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
.col .seg {
  transition: opacity 0.1s;
}
.col:hover .seg {
  opacity: 0.75;
}
.col.hl .xl {
  fill: var(--text);
  font-weight: 600;
}
.col.hl .seg {
  stroke: var(--text);
  stroke-width: 1;
}
.legend {
  display: flex;
  gap: 12px;
  list-style: none;
  margin: 0 0 4px;
  padding: 0;
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.sw {
  display: inline-block;
  width: 10px;
  height: 10px;
  border-radius: 2px;
  margin-right: 4px;
  vertical-align: -1px;
}
.muted {
  color: var(--text-3);
}
.ref line {
  stroke: var(--text-2);
  stroke-width: 1.5;
  stroke-dasharray: 5 4;
}
.ref text {
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  fill: var(--text);
}
</style>
