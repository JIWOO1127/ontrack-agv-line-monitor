<script setup>
// 요약 칸 안의 작은 차트 (T3-72). 축 없이 모양만 보여 주고, 값은 마크마다 title(마우스 올리면)로.
//   kind 'bars'  : items [{label, value}] 세로 미니 막대, highlight index는 진하게
//   kind 'box'   : box {min, q1, median, q3, max} 가로 미니 상자 그림 (null이면 '표본 부족')
//   kind 'stack' : items [{label, value, color}] 비율 띠 (합이 0이면 '없음')
import { computed } from 'vue'

const props = defineProps({
  kind: { type: String, required: true },
  items: { type: Array, default: () => [] },
  box: { type: Object, default: null },
  unit: { type: String, default: '' },
  highlight: { type: Number, default: null },
})

const W = 160
const H = 32
const total = computed(() => props.items.reduce((n, it) => n + (Number(it.value) || 0), 0))

const bars = computed(() => {
  const n = props.items.length
  const max = Math.max(0, ...props.items.map((it) => Number(it.value) || 0))
  if (!n || !max) return []
  const gap = 2
  const w = Math.max(1, (W - gap * (n - 1)) / n)
  return props.items.map((it, i) => {
    const v = Number(it.value) || 0
    const h = v ? Math.max(2, (v / max) * (H - 2)) : 0
    return {
      x: i * (w + gap),
      y: H - h,
      w,
      h,
      title: `${it.label} ${v}${props.unit}`,
      on: i === props.highlight,
    }
  })
})

const boxMarks = computed(() => {
  const b = props.box
  if (!b || !(b.max > 0)) return null
  const x = (v) => 4 + (v / b.max) * (W - 8)
  return {
    min: x(b.min),
    q1: x(b.q1),
    med: x(b.median),
    q3: x(b.q3),
    max: x(b.max),
    title: `최소 ${b.min} · Q1 ${b.q1} · 중앙값 ${b.median} · Q3 ${b.q3} · 최대 ${b.max}${props.unit}`,
  }
})

const stack = computed(() => {
  if (!total.value) return []
  let x = 0
  return props.items
    .filter((it) => Number(it.value) > 0)
    .map((it) => {
      const w = (Number(it.value) / total.value) * W
      const seg = {
        x,
        w: Math.max(0, w - 2),
        color: it.color,
        title: `${it.label} ${it.value}${props.unit}`,
      }
      x += w
      return seg
    })
})
</script>

<template>
  <svg
    v-if="kind === 'bars' && bars.length"
    class="mini"
    :viewBox="`0 0 ${W} ${H}`"
    role="img"
    aria-label="미니 막대"
    data-test="mini-bars"
  >
    <rect
      v-for="(b, i) in bars"
      :key="i"
      :x="b.x"
      :y="b.y"
      :width="b.w"
      :height="b.h"
      rx="1.5"
      :class="['mb', { on: b.on }]"
    >
      <title>{{ b.title }}</title>
    </rect>
  </svg>
  <svg
    v-else-if="kind === 'box' && boxMarks"
    class="mini"
    :viewBox="`0 0 ${W} ${H}`"
    role="img"
    :aria-label="boxMarks.title"
    data-test="mini-box"
  >
    <title>{{ boxMarks.title }}</title>
    <line :x1="boxMarks.min" :x2="boxMarks.max" :y1="H / 2" :y2="H / 2" class="whisker" />
    <rect
      :x="boxMarks.q1"
      :y="H / 2 - 7"
      :width="Math.max(1, boxMarks.q3 - boxMarks.q1)"
      height="14"
      class="box"
    />
    <line :x1="boxMarks.med" :x2="boxMarks.med" :y1="H / 2 - 9" :y2="H / 2 + 9" class="med" />
  </svg>
  <svg
    v-else-if="kind === 'stack' && stack.length"
    class="mini"
    :viewBox="`0 0 ${W} 12`"
    role="img"
    aria-label="비율 띠"
    data-test="mini-stack"
  >
    <rect
      v-for="(seg, i) in stack"
      :key="i"
      :x="seg.x"
      y="0"
      :width="seg.w"
      height="12"
      rx="2"
      :style="{ fill: seg.color }"
    >
      <title>{{ seg.title }}</title>
    </rect>
  </svg>
  <span v-else class="mini-empty" data-test="mini-empty">{{
    kind === 'box' ? '표본 부족' : '없음'
  }}</span>
</template>

<style scoped>
.mini {
  display: block;
  width: 100%;
  height: 32px;
  margin-top: 4px;
}
.mb {
  fill: var(--text-3);
}
.mb.on {
  fill: var(--text);
}
.mb:hover {
  fill: var(--text-2);
}
.whisker {
  stroke: var(--text-3);
  stroke-width: 1.5;
}
.box {
  fill: var(--surface-3);
  stroke: var(--text-2);
  stroke-width: 1;
}
.med {
  stroke: var(--text);
  stroke-width: 2.5;
}
.mini-empty {
  display: block;
  height: 32px;
  margin-top: 4px;
  font-size: var(--fs-xs);
  color: var(--text-3);
  line-height: 32px;
}
</style>
