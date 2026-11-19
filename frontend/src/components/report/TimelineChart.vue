<script setup>
// 설비 고장 구간 타임라인(간트). 의존성 없는 SVG. 행 = 설비, 막대 = 고장 구간(기간 안으로 자름).
import { computed } from 'vue'

const props = defineProps({
  /** [{label, sub?, intervals: [{from, to}]}] — 시각은 ms */
  rows: { type: Array, default: () => [] },
  from: { type: Number, required: true },
  to: { type: Number, required: true },
  color: { type: String, default: 'var(--critical)' },
  /** ms → 눈금 글자 (예 'HH:mm') */
  formatTick: { type: Function, default: (ms) => String(ms) },
  tickMs: { type: Number, default: 3600000 },
})

const W = 640
const PL = 148 // 플롯 왼쪽
const PR = 632 // 플롯 오른쪽
const PW = PR - PL
const TOP = 18 // 눈금 줄
const ROW = 24
const BAR = 12
const MAX_TICKS = 12
const MIN_W = 2

const span = computed(() => Math.max(1, props.to - props.from))
const height = computed(() => TOP + props.rows.length * ROW + 4)
const xOf = (t) =>
  PL + ((Math.min(Math.max(t, props.from), props.to) - props.from) / span.value) * PW

const ticks = computed(() => {
  const step = props.tickMs > 0 ? props.tickMs : 3600000
  const all = []
  for (let t = Math.ceil(props.from / step) * step; t <= props.to; t += step) all.push(t)
  const skip = Math.max(1, Math.ceil(all.length / MAX_TICKS))
  return all
    .filter((_, i) => i % skip === 0)
    .map((t) => ({ t, x: xOf(t), text: props.formatTick(t) }))
})

const round1 = (n) => Math.round(n * 10) / 10

const bars = computed(() =>
  props.rows.map((r, i) => {
    const y = TOP + i * ROW
    const segs = (r.intervals || [])
      .map((iv) => ({ a: Math.max(iv.from, props.from), b: Math.min(iv.to, props.to), iv }))
      .filter((s) => s.b > s.a)
      .map((s) => {
        const x = xOf(s.a)
        const w = Math.max(MIN_W, xOf(s.b) - x)
        const min = round1((s.b - s.a) / 60000)
        return {
          x,
          w,
          title: `${r.label} ${props.formatTick(s.a)}~${props.formatTick(s.b)} (${min}분)`,
        }
      })
    return { label: r.label, sub: r.sub, y, segs }
  }),
)

const aria = computed(() => `설비 고장 구간 타임라인, ${props.rows.length}대`)
</script>

<template>
  <p v-if="!rows.length" class="muted">표시할 값이 없습니다</p>
  <svg
    v-else
    class="tl"
    data-test="timeline"
    role="img"
    :aria-label="aria"
    :viewBox="`0 0 ${W} ${height}`"
    width="100%"
    preserveAspectRatio="xMinYMin meet"
  >
    <g class="ticks">
      <g v-for="tk in ticks" :key="tk.t" data-test="tick">
        <line :x1="tk.x" :x2="tk.x" :y1="TOP - 4" :y2="height - 4" class="grid" />
        <text :x="tk.x" :y="TOP - 7" text-anchor="middle" class="tick">{{ tk.text }}</text>
      </g>
    </g>
    <g v-for="b in bars" :key="b.label + b.y" class="row" data-test="row">
      <text :x="0" :y="b.y + ROW / 2 + 4" class="lbl">
        {{ b.label }}
        <tspan v-if="b.sub" class="sub" dx="4">{{ b.sub }}</tspan>
      </text>
      <rect :x="PL" :y="b.y + (ROW - BAR) / 2" :width="PW" :height="BAR" class="band" />
      <rect
        v-for="(sg, j) in b.segs"
        :key="j"
        data-test="seg"
        class="seg"
        :x="sg.x"
        :y="b.y + (ROW - BAR) / 2"
        :width="sg.w"
        :height="BAR"
        rx="2"
        :fill="color"
      >
        <title>{{ sg.title }}</title>
      </rect>
    </g>
  </svg>
</template>

<style scoped>
.tl {
  display: block;
  width: 100%;
  height: auto;
}
.grid {
  stroke: var(--line);
  stroke-width: 1;
}
.tick {
  font-size: var(--fs-xs);
  fill: var(--text-3);
  font-family: var(--font-mono);
}
.lbl {
  font-size: var(--fs-sm);
  fill: var(--text);
}
.sub {
  font-size: var(--fs-xs);
  fill: var(--text-3);
}
.band {
  fill: var(--surface-2);
}
.seg {
  opacity: 0.85;
}
.seg:hover {
  opacity: 1;
  stroke: var(--text);
  stroke-width: 1;
}
.muted {
  color: var(--text-3);
}
</style>
