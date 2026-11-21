<script setup>
// 선그래프 (대기열 추이, 누적 완료 vs 계획). 의존성 없는 SVG. 파랑 = 보는 지표, 회색 점선 = 목표·맥락.
//  series   [{name, color, dashed?, width?, points: [{x, y|null, title?}]}]  y가 null이면 선을 끊는다
//  band     {upper, lower} 두 계열 사이를 회색으로 칠한다 (계획과 실적의 차이). 두 계열의 점 수가 같아야 한다
//  emphasis {series, above, color?} 그 계열에서 y가 above를 넘는 구간을 굵게 (한계를 넘은 구간)
//  refLines [{y, label}] 가로 기준선, markers [{x, y, label?, title?}] 강조점, notes [{x, y, text, anchor?, dy?}] 글자(dy = 세로로 띄울 px)
import { computed } from 'vue'
import { fmt, niceTicks } from './chartUtil'

const props = defineProps({
  series: { type: Array, default: () => [] },
  xTicks: { type: Array, default: () => [] }, // [{x, label}]
  xMin: { type: Number, default: null },
  xMax: { type: Number, default: null },
  yMax: { type: Number, default: null },
  intY: { type: Boolean, default: false }, // 건수처럼 정수 눈금만
  unit: { type: String, default: '' },
  band: { type: Object, default: null },
  emphasis: { type: Object, default: null },
  refLines: { type: Array, default: () => [] },
  markers: { type: Array, default: () => [] },
  notes: { type: Array, default: () => [] },
  height: { type: Number, default: 200 },
  ariaLabel: { type: String, default: '선그래프' },
})

const W = 640
const PAD = { l: 36, r: 12, t: 16, b: 24 }
const plotW = W - PAD.l - PAD.r
const plotH = computed(() => props.height - PAD.t - PAD.b)

const pts = computed(() => props.series.flatMap((s) => s.points || []))
const hasData = computed(() => pts.value.some((p) => p.y != null && Number.isFinite(p.y)))
const x0 = computed(() => props.xMin ?? Math.min(...pts.value.map((p) => p.x)))
const x1 = computed(() => {
  const m = props.xMax ?? Math.max(...pts.value.map((p) => p.x))
  return m > x0.value ? m : x0.value + 1
})
const ticks = computed(() =>
  niceTicks(
    Math.max(
      props.yMax ?? 0,
      ...pts.value.map((p) => (Number.isFinite(p.y) ? p.y : 0)),
      ...props.refLines.map((r) => r.y),
    ),
    4,
    props.intY ? 1 : 0,
  ),
)
const top = computed(() => ticks.value.at(-1) || 1)
const xOf = (x) => PAD.l + ((x - x0.value) / (x1.value - x0.value)) * plotW
const yOf = (y) => PAD.t + plotH.value - (y / top.value) * plotH.value

// y가 있는 연속 구간마다 한 줄 (null에서 끊는다)
function runs(points) {
  const out = []
  let cur = []
  for (const p of points || []) {
    if (p.y == null || !Number.isFinite(p.y)) {
      if (cur.length) out.push(cur)
      cur = []
    } else cur.push(p)
  }
  if (cur.length) out.push(cur)
  return out
}
const toPoints = (list) =>
  list.map((p) => `${xOf(p.x).toFixed(1)},${yOf(p.y).toFixed(1)}`).join(' ')
const lines = computed(() =>
  props.series.map((s, si) => ({
    si,
    color: s.color || 'var(--text-2)',
    dashed: Boolean(s.dashed),
    width: s.width ?? (s.dashed ? 2 : 2.5),
    runs: runs(s.points).map(toPoints),
    dots: (s.points || []).filter((p) => p.title && p.y != null),
  })),
)
const bandPoints = computed(() => {
  const b = props.band
  const up = props.series[b?.upper]?.points
  const lo = props.series[b?.lower]?.points
  if (!up || !lo || up.length !== lo.length || !up.length) return ''
  const fwd = up.filter((p) => p.y != null)
  const back = lo.filter((p) => p.y != null).reverse()
  return toPoints([...fwd, ...back])
})
// 굵게 그릴 구간: 연속한 두 점이 모두 한계를 넘은 곳
const strong = computed(() => {
  const e = props.emphasis
  const pts2 = props.series[e?.series]?.points
  if (!pts2) return []
  const out = []
  for (let i = 1; i < pts2.length; i++) {
    const a = pts2[i - 1]
    const c = pts2[i]
    if (a.y != null && c.y != null && a.y > e.above && c.y > e.above) out.push(toPoints([a, c]))
  }
  return out
})
</script>

<template>
  <p v-if="!hasData" class="muted">표시할 값이 없습니다</p>
  <figure v-else class="line-fig" data-test="line-chart">
    <ul v-if="series.length > 1" class="legend" data-test="legend">
      <li v-for="s in series" :key="s.name">
        <span class="sw" :class="{ dashed: s.dashed }" :style="{ '--c': s.color }" />{{ s.name }}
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
      <g class="xt">
        <text v-for="t in xTicks" :key="t.x" :x="xOf(t.x)" :y="height - 6" text-anchor="middle">
          {{ t.label }}
        </text>
      </g>
      <polygon v-if="bandPoints" class="band" :points="bandPoints" data-test="line-band" />
      <g v-for="r in refLines" :key="r.label" class="ref" data-test="line-ref">
        <title>{{ r.label }}</title>
        <line :x1="PAD.l" :x2="W - PAD.r" :y1="yOf(r.y)" :y2="yOf(r.y)" />
        <text :x="PAD.l + 4" :y="yOf(r.y) - 5">{{ r.label }}</text>
      </g>
      <g v-for="l in lines" :key="l.si" :data-test="`line-${l.si}`">
        <polyline
          v-for="(r, ri) in l.runs"
          :key="ri"
          :points="r"
          fill="none"
          :stroke="l.color"
          :stroke-width="l.width"
          :stroke-dasharray="l.dashed ? '5 4' : null"
          stroke-linejoin="round"
          stroke-linecap="round"
        />
        <circle
          v-for="(p, pi) in l.dots"
          :key="pi"
          :cx="xOf(p.x)"
          :cy="yOf(p.y)"
          r="3"
          :fill="l.color"
          class="dot"
        >
          <title>{{ p.title }}</title>
        </circle>
      </g>
      <polyline
        v-for="(s, i) in strong"
        :key="`s${i}`"
        :points="s"
        fill="none"
        :stroke="emphasis.color || 'var(--rp-blue-dark, #104281)'"
        stroke-width="4"
        stroke-linecap="round"
        data-test="line-strong"
      />
      <g v-for="(m, i) in markers" :key="`m${i}`" data-test="line-marker">
        <circle :cx="xOf(m.x)" :cy="yOf(m.y)" r="4.5" class="mk">
          <title>{{ m.title ?? m.label }}</title>
        </circle>
        <text
          v-if="m.label"
          :x="xOf(m.x)"
          :y="yOf(m.y) - 9"
          :text-anchor="xOf(m.x) > W - 70 ? 'end' : 'middle'"
          class="em"
        >
          {{ m.label }}
        </text>
      </g>
      <text
        v-for="(n, i) in notes"
        :key="`n${i}`"
        :x="xOf(n.x)"
        :y="yOf(n.y) + (n.dy ?? -6)"
        :text-anchor="n.anchor || 'start'"
        class="em"
      >
        {{ n.text }}
      </text>
    </svg>
  </figure>
</template>

<style scoped>
.line-fig {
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
.xt text {
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  fill: var(--text-3);
}
.band {
  fill: var(--surface-3);
}
.ref line {
  stroke: var(--line-strong);
  stroke-width: 1.5;
  stroke-dasharray: 5 4;
}
.ref text,
.em {
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  fill: var(--text);
}
.mk {
  fill: var(--rp-blue-dark, #104281);
  stroke: #fff;
  stroke-width: 2;
}
.dot {
  stroke: #fff;
  stroke-width: 1.5;
}
.legend {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 16px;
  list-style: none;
  margin: 0 0 4px;
  padding: 0;
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.sw {
  display: inline-block;
  width: 18px;
  height: 0;
  border-top: 3px solid var(--c);
  margin-right: 6px;
  vertical-align: 3px;
}
.sw.dashed {
  border-top-style: dashed;
}
.muted {
  color: var(--text-3);
}
</style>
