<script setup>
// 열지도 (공정 × 시간대 평균 대기, 사양 × NG 사유). 파랑 한 가지 색의 진하기만 쓴다 → 색 외에 칸 안 숫자·범례 글자로도 읽는다.
// thresholds: 오름차순 경계값. 값 < 첫 경계 = 가장 옅은 칸. 칸 수 = thresholds.length + 1.
import { computed } from 'vue'
import { fmt } from './chartUtil'

const props = defineProps({
  cols: { type: Array, default: () => [] }, // ['08:00', ...]
  // [{label, cells: [{value: number|null, text?, title?}], extra?: (string|number)[]}]
  rows: { type: Array, default: () => [] },
  extraHeads: { type: Array, default: () => [] }, // 오른쪽 덧붙임 열 머리 (예: ['평균'])
  thresholds: { type: Array, default: () => [] },
  legend: { type: Array, default: () => [] }, // 칸 수와 같은 개수의 범례 글자
  legendTitle: { type: String, default: '' },
  legendNote: { type: String, default: '' },
  highlight: { type: Object, default: null }, // {row, col}: 가장 큰 칸에 검은 테두리
  labelWidth: { type: Number, default: 132 },
  ariaLabel: { type: String, default: '열지도' },
})

// 6단계 파랑 (옅음 → 진함). 칸이 6개보다 적으면 고르게 골라 쓴다
const PALETTE = ['#eef5fe', '#cde2fb', '#9ec5f4', '#5598e7', '#256abf', '#104281']
const levels = computed(() => props.thresholds.length + 1)
const colorOf = (bin) =>
  PALETTE[levels.value <= 1 ? 0 : Math.round((bin * (PALETTE.length - 1)) / (levels.value - 1))]
const binOf = (v) => props.thresholds.filter((t) => v >= t).length
const dark = (bin) => colorOf(bin) === PALETTE[4] || colorOf(bin) === PALETTE[5]

const empty = computed(() => !props.rows.length || !props.cols.length)
const gridStyle = computed(() => ({
  gridTemplateColumns: `${props.labelWidth}px repeat(${props.cols.length}, minmax(0, 120px))${props.extraHeads.map(() => ' auto').join('')}`,
}))
const cellStyle = (c) => {
  if (c.value == null) return {}
  const bin = binOf(c.value)
  return { background: colorOf(bin), color: dark(bin) ? '#fff' : '#1c1c1a' }
}
const isHl = (ri, ci) => props.highlight && props.highlight.row === ri && props.highlight.col === ci
</script>

<template>
  <p v-if="empty" class="muted">표시할 값이 없습니다</p>
  <figure v-else class="hm-fig" data-test="heatmap">
    <div class="hm" role="img" :aria-label="ariaLabel" :style="gridStyle">
      <span />
      <span v-for="c in cols" :key="c" class="hd">{{ c }}</span>
      <span v-for="h in extraHeads" :key="h" class="hd">{{ h }}</span>
      <template v-for="(r, ri) in rows" :key="ri">
        <span class="rl" data-test="heat-row">{{ r.label }}</span>
        <i
          v-for="(c, ci) in r.cells"
          :key="ci"
          :class="['cell', { hl: isHl(ri, ci), none: c.value == null }]"
          :style="cellStyle(c)"
          :title="c.title ?? (c.value == null ? '' : `${r.label} ${cols[ci]} ${fmt(c.value)}`)"
          data-test="heat-cell"
          >{{ c.value == null ? '' : (c.text ?? fmt(c.value)) }}</i
        >
        <span v-for="(x, xi) in r.extra || []" :key="xi" class="av" data-test="heat-extra">{{
          x
        }}</span>
      </template>
    </div>
    <div v-if="legend.length" class="lg" data-test="heat-legend">
      <span v-if="legendTitle">{{ legendTitle }}</span>
      <span v-for="(l, i) in legend" :key="i"
        ><i class="sw" :style="{ background: colorOf(i) }" />{{ l }}</span
      >
      <span v-if="legendNote">{{ legendNote }}</span>
    </div>
  </figure>
</template>

<style scoped>
.hm-fig {
  margin: 0;
}
.hm {
  display: grid;
  gap: 2px;
  font-family: var(--font-mono);
  font-size: var(--fs-sm);
}
.hd {
  color: var(--text-2);
  text-align: center;
  padding: 2px 0;
  white-space: nowrap;
}
.rl {
  display: flex;
  align-items: center;
  color: var(--text);
  font-family: var(--font-sans);
}
.cell {
  display: flex;
  align-items: center;
  justify-content: center;
  height: 30px;
  font-style: normal;
  border-radius: 2px;
}
.cell.none {
  background: var(--surface-2);
}
.cell.hl {
  outline: 2px solid var(--text);
  outline-offset: -2px;
}
.av {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  padding-left: 8px;
  font-weight: 500;
  color: var(--text);
  white-space: nowrap;
}
.lg {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 16px;
  margin-top: 10px;
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.sw {
  display: inline-block;
  width: 12px;
  height: 12px;
  border-radius: 2px;
  margin-right: 6px;
  vertical-align: -2px;
  border: 1px solid var(--line);
}
.muted {
  color: var(--text-3);
}
</style>
