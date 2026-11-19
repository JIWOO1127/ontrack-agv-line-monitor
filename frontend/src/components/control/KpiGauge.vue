<script setup>
// KPI 반원 게이지 (T3-67, 시간당 생산): 0~max, 바늘 = 값, 눈금 = 목표. 목표 미달이면 채움을 주의 색으로.
import { computed } from 'vue'

const props = defineProps({
  value: { type: Number, default: null },
  target: { type: Number, default: null },
  max: { type: Number, default: 60 },
  unit: { type: String, default: '' },
  warn: { type: Boolean, default: false },
})

const CX = 60
const CY = 66 // 위쪽 목표 숫자가 잘리지 않게 여유
const R = 44
const W = 11
const angle = (v) => Math.PI + (Math.min(Math.max(v, 0), props.max) / props.max) * Math.PI
const pt = (a, r) => [CX + r * Math.cos(a), CY + r * Math.sin(a)]
function arcPath(from, to) {
  const [x1, y1] = pt(angle(from), R)
  const [x2, y2] = pt(angle(to), R)
  return `M${x1} ${y1} A${R} ${R} 0 0 1 ${x2} ${y2}`
}
const track = computed(() => arcPath(0, props.max))
const fill = computed(() => (props.value > 0 ? arcPath(0, props.value) : ''))
const needle = computed(() => {
  if (props.value == null) return null
  const [x, y] = pt(angle(props.value), R - 2)
  return { x, y }
})
const goal = computed(() => {
  if (props.target == null) return null
  const a = angle(props.target)
  const [x1, y1] = pt(a, R - W / 2 - 3)
  const [x2, y2] = pt(a, R + W / 2 + 4)
  const [lx, ly] = pt(a, R + W / 2 + 12)
  return { x1, y1, x2, y2, lx, ly }
})
const [zx] = pt(Math.PI, R)
const [mx] = pt(0, R)
</script>

<template>
  <svg
    width="120"
    height="88"
    viewBox="0 0 120 88"
    role="img"
    :aria-label="`${value ?? '—'}${unit}, 목표 ${target ?? '없음'}`"
    class="gauge"
  >
    <path :d="track" fill="none" class="track" :stroke-width="W" />
    <path
      v-if="fill"
      :d="fill"
      fill="none"
      :class="warn ? 'fill warn' : 'fill'"
      :stroke-width="W"
      data-test="gauge-fill"
    />
    <template v-if="goal">
      <line
        :x1="goal.x1"
        :y1="goal.y1"
        :x2="goal.x2"
        :y2="goal.y2"
        class="tick"
        stroke-width="2.4"
        stroke-linecap="round"
      />
      <text :x="goal.lx" :y="goal.ly + 3" text-anchor="middle" class="t-goal">{{ target }}</text>
    </template>
    <template v-if="needle">
      <line :x1="CX" :y1="CY" :x2="needle.x" :y2="needle.y" class="tick" stroke-width="2" />
      <circle :cx="CX" :cy="CY" r="3.5" class="hub" />
    </template>
    <text :x="CX" :y="CY + 16" text-anchor="middle" class="t-main">
      {{ value ?? '—' }}
      <tspan class="t-unit">{{ unit }}</tspan>
    </text>
    <text :x="zx" :y="CY + 12" text-anchor="middle" class="t-axis">0</text>
    <text :x="mx" :y="CY + 12" text-anchor="middle" class="t-axis">{{ max }}</text>
  </svg>
</template>

<style scoped>
.gauge {
  flex: none;
}
.track {
  stroke: var(--surface-3);
}
.fill {
  stroke: var(--text-2);
}
.fill.warn {
  stroke: var(--warning);
}
.tick {
  stroke: var(--text);
}
.hub {
  fill: var(--text);
}
.t-main {
  fill: var(--text);
  font-family: var(--font-mono);
  font-size: 15px;
  font-weight: 700;
}
.t-unit {
  fill: var(--text-3);
  font-size: 9px;
  font-weight: 400;
}
.t-goal,
.t-axis {
  fill: var(--text-3);
  font-family: var(--font-mono);
  font-size: 9px;
}
</style>
