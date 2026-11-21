<script setup>
// 가로 누적 막대 (공정에서 보낸 시간 = 기다림 + 작업). 길이는 가장 긴 합계 기준. 파랑 = 보는 지표(대기), 회색 = 맥락(작업).
import { computed } from 'vue'
import { fmt } from './chartUtil'

const props = defineProps({
  // [{label, parts: number[]|null[], text?: string, title?: string}]  parts는 series와 같은 순서
  rows: { type: Array, default: () => [] },
  series: { type: Array, default: () => [] }, // [{name, color}]
  unit: { type: String, default: '' },
  labelWidth: { type: Number, default: 40 },
  note: { type: String, default: '' }, // 범례 끝에 덧붙일 글자
  ariaLabel: { type: String, default: '누적 막대 차트' },
})

const sum = (r) => (r.parts || []).reduce((s, v) => s + (Number(v) > 0 ? Number(v) : 0), 0)
const max = computed(() => Math.max(0, ...props.rows.map(sum)))
const empty = computed(() => !props.rows.length || max.value <= 0)
const widthOf = (v) => (Number(v) > 0 ? `${(Number(v) / max.value) * 100}%` : '0')
const textOf = (r) => r.text ?? (r.parts || []).map((v) => fmt(Number(v) || 0)).join(' + ')
const titleOf = (r) =>
  r.title ??
  `${r.label} ${(r.parts || []).map((v, i) => `${props.series[i]?.name ?? ''} ${fmt(Number(v) || 0)}${props.unit}`).join(' · ')}`
const gridStyle = computed(() => ({ gridTemplateColumns: `${props.labelWidth}px 1fr 110px` }))
</script>

<template>
  <p v-if="empty" class="muted">표시할 값이 없습니다</p>
  <figure v-else class="sb-fig" data-test="stacked-hbar">
    <div role="img" :aria-label="ariaLabel">
      <div
        v-for="(r, i) in rows"
        :key="i"
        class="sb"
        :style="gridStyle"
        :title="titleOf(r)"
        data-test="sbar-row"
      >
        <b class="mono">{{ r.label }}</b>
        <div class="tr">
          <i
            v-for="(v, si) in r.parts"
            :key="si"
            :style="{ width: widthOf(v), background: series[si]?.color || 'var(--text-2)' }"
            data-test="sbar-seg"
          />
        </div>
        <span class="mono">{{ textOf(r) }}</span>
      </div>
    </div>
    <div class="lg" data-test="sbar-legend">
      <span v-for="s in series" :key="s.name"
        ><i class="sw" :style="{ background: s.color }" />{{ s.name }}</span
      >
      <span v-if="note">{{ note }}</span>
    </div>
  </figure>
</template>

<style scoped>
.sb-fig {
  margin: 0;
}
.sb {
  display: grid;
  gap: 8px;
  align-items: center;
  margin: 6px 0;
}
.tr {
  display: flex;
  gap: 2px;
  height: 16px;
}
.tr i {
  display: block;
  height: 100%;
  border-radius: 2px;
}
.mono {
  font-family: var(--font-mono);
  font-size: var(--fs-sm);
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
}
.muted {
  color: var(--text-3);
}
</style>
