<script setup>
// KPI 도넛 (T3-67): parts를 한 바퀴에 나눠 그린다. 가운데 큰 글자·작은 글자, 목표 눈금(0~1).
// 색은 부모가 CSS 변수 이름으로 넘긴다(무채색 + 주의·위험만 색).
import { computed } from 'vue'

const props = defineProps({
  parts: { type: Array, default: () => [] }, // [{ value, color }]
  center: { type: String, default: '—' },
  sub: { type: String, default: '' },
  goal: { type: Number, default: null }, // 0~1, 링 위 눈금
  size: { type: Number, default: 92 },
  label: { type: String, default: '' }, // 화면 낭독용
})

const R = 38
const W = 11
const C = 2 * Math.PI * R
const GAP = 1.2 // 조각 사이 틈

const arcs = computed(() => {
  const total = props.parts.reduce((s, p) => s + (p.value > 0 ? p.value : 0), 0)
  if (!total) return []
  let off = 0
  const out = []
  for (const p of props.parts) {
    if (!(p.value > 0)) continue
    const len = (p.value / total) * C
    const gap = out.length || len < C ? GAP : 0
    out.push({ color: p.color, dash: `${Math.max(0, len - gap)} ${C}`, offset: -off })
    off += len
  }
  return out
})
const tick = computed(() => {
  if (props.goal == null || !Number.isFinite(props.goal)) return null
  const a = props.goal * 2 * Math.PI - Math.PI / 2
  const r1 = R - W / 2 - 3
  const r2 = R + W / 2 + 3
  return {
    x1: 50 + r1 * Math.cos(a),
    y1: 50 + r1 * Math.sin(a),
    x2: 50 + r2 * Math.cos(a),
    y2: 50 + r2 * Math.sin(a),
  }
})
</script>

<template>
  <svg
    :width="size"
    :height="size"
    viewBox="0 0 100 100"
    role="img"
    :aria-label="label || center"
    class="donut"
  >
    <circle :r="R" cx="50" cy="50" fill="none" class="track" :stroke-width="W" />
    <circle
      v-for="(a, i) in arcs"
      :key="i"
      :r="R"
      cx="50"
      cy="50"
      fill="none"
      :stroke="a.color"
      :stroke-width="W"
      :stroke-dasharray="a.dash"
      :stroke-dashoffset="a.offset"
      transform="rotate(-90 50 50)"
      data-test="donut-arc"
    />
    <line
      v-if="tick"
      :x1="tick.x1"
      :y1="tick.y1"
      :x2="tick.x2"
      :y2="tick.y2"
      class="tick"
      stroke-width="2.4"
      stroke-linecap="round"
      data-test="donut-goal"
    />
    <text x="50" :y="sub ? 50 : 56" text-anchor="middle" class="c-main">{{ center }}</text>
    <text v-if="sub" x="50" y="65" text-anchor="middle" class="c-sub">{{ sub }}</text>
  </svg>
</template>

<style scoped>
.donut {
  flex: none;
}
.track {
  stroke: var(--surface-3);
}
.tick {
  stroke: var(--text);
}
.c-main {
  fill: var(--text);
  font-family: var(--font-mono);
  font-size: 17px;
  font-weight: 700;
}
.c-sub {
  fill: var(--text-3);
  font-size: 10px;
}
</style>
