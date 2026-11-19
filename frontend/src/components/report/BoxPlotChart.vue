<script setup>
// 가로 상자 그림. 의존성 없는 SVG. 모든 행이 x축 하나(0 ~ 보기 좋은 최댓값)를 같이 쓴다.
import { computed } from 'vue'

const props = defineProps({
  /** [{label, box: {min, q1, median, q3, max} | null, n}] — box가 null이면 표본 부족 */
  rows: { type: Array, default: () => [] },
  unit: { type: String, default: '' },
})

const W = 640
const PL = 128 // 플롯 왼쪽 (라벨 120)
const PR = 576 // 플롯 오른쪽 (n= 칸)
const PW = PR - PL
const ROW = 28
const BOX = 12
const AXIS = 22

const NICE = [1, 2, 2.5, 5, 10]
/** 눈금 간격: max/5 이상인 1·2·2.5·5×10^k 중 가장 작은 것 */
function niceStep(raw) {
  if (!(raw > 0)) return 1
  const p = 10 ** Math.floor(Math.log10(raw))
  return NICE.map((m) => m * p).find((s) => s >= raw - 1e-9) ?? 10 * p
}

const axis = computed(() => {
  const maxes = props.rows.map((r) => r.box?.max).filter((v) => Number.isFinite(v))
  const m = maxes.length ? Math.max(...maxes) : 0
  const step = niceStep(m / 5)
  const max = Math.max(step, Math.ceil(m / step) * step)
  const ticks = []
  for (let v = 0; v <= max + 1e-9; v += step) ticks.push(Math.round(v * 1000) / 1000)
  return { max, ticks }
})
const height = computed(() => props.rows.length * ROW + AXIS)
const xOf = (v) => PL + (Math.min(Math.max(v, 0), axis.value.max) / axis.value.max) * PW
const r1 = (v) => Math.round(v * 10) / 10

const items = computed(() =>
  props.rows.map((r, i) => {
    const y = i * ROW + ROW / 2
    const b = r.box
    if (!b) return { label: r.label, n: r.n, y, box: null }
    return {
      label: r.label,
      n: r.n,
      y,
      box: {
        xMin: xOf(b.min),
        xQ1: xOf(b.q1),
        xMed: xOf(b.median),
        xQ3: xOf(b.q3),
        xMax: xOf(b.max),
      },
      title: `${r.label} 중앙값 ${r1(b.median)}${props.unit} · Q1 ${r1(b.q1)} · Q3 ${r1(b.q3)} · 최소 ${r1(b.min)} · 최대 ${r1(b.max)} (n=${r.n})`,
    }
  }),
)
const aria = computed(
  () => `상자 그림, ${props.rows.length}개 항목${props.unit ? `, 단위 ${props.unit}` : ''}`,
)
</script>

<template>
  <p v-if="!rows.length" class="muted">표시할 값이 없습니다</p>
  <svg
    v-else
    class="bp"
    data-test="boxplot"
    role="img"
    :aria-label="aria"
    :viewBox="`0 0 ${W} ${height}`"
    width="100%"
    preserveAspectRatio="xMinYMin meet"
  >
    <g class="axis">
      <g v-for="t in axis.ticks" :key="t" data-test="tick">
        <line :x1="xOf(t)" :x2="xOf(t)" :y1="0" :y2="height - AXIS" class="grid" />
        <text :x="xOf(t)" :y="height - 6" text-anchor="middle" class="tick">{{ t }}</text>
      </g>
      <text :x="PR" :y="height - 6" text-anchor="start" dx="6" class="tick">{{ unit }}</text>
    </g>
    <g v-for="it in items" :key="it.label" class="row" data-test="row">
      <text :x="0" :y="it.y + 4" class="lbl">{{ it.label }}</text>
      <template v-if="it.box">
        <g class="mark">
          <title>{{ it.title }}</title>
          <line :x1="it.box.xMin" :x2="it.box.xMax" :y1="it.y" :y2="it.y" class="whisker" />
          <line :x1="it.box.xMin" :x2="it.box.xMin" :y1="it.y - 4" :y2="it.y + 4" class="whisker" />
          <line :x1="it.box.xMax" :x2="it.box.xMax" :y1="it.y - 4" :y2="it.y + 4" class="whisker" />
          <rect
            :x="it.box.xQ1"
            :y="it.y - BOX / 2"
            :width="Math.max(1, it.box.xQ3 - it.box.xQ1)"
            :height="BOX"
            rx="2"
            class="box"
          />
          <line
            data-test="median"
            :x1="it.box.xMed"
            :x2="it.box.xMed"
            :y1="it.y - BOX / 2"
            :y2="it.y + BOX / 2"
            class="median"
          />
        </g>
      </template>
      <text v-else :x="PL" :y="it.y + 4" class="insufficient" data-test="insufficient">
        표본 부족
      </text>
      <text :x="PR + 8" :y="it.y + 4" class="n">n={{ it.n }}</text>
    </g>
  </svg>
</template>

<style scoped>
.bp {
  display: block;
  width: 100%;
  height: auto;
}
.grid {
  stroke: var(--line);
  stroke-width: 1;
}
.tick,
.n {
  font-size: var(--fs-xs);
  fill: var(--text-3);
  font-family: var(--font-mono);
}
.lbl {
  font-size: var(--fs-sm);
  fill: var(--text);
}
.insufficient {
  font-size: var(--fs-xs);
  fill: var(--text-3);
}
.whisker {
  stroke: var(--text-2);
  stroke-width: 1;
}
.box {
  fill: var(--surface-3);
  stroke: var(--text-2);
  stroke-width: 1;
}
.median {
  stroke: var(--text);
  stroke-width: 2.5;
}
.mark:hover .box {
  fill: var(--surface-2);
  stroke: var(--text);
}
.muted {
  color: var(--text-3);
}
</style>
