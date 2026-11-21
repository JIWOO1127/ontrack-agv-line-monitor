<script setup>
// 요약 지표 칸 (보고서 종류 공통). 값이 없으면 '-', 조회 실패면 '조회 실패'. 스타일은 report.css(.tiles .tile).
defineProps({
  // [{key, label, value, sub?, warn?}]
  items: { type: Array, default: () => [] },
})
</script>

<template>
  <div class="tiles" data-test="kpi-tiles">
    <div
      v-for="t in items"
      :key="t.key"
      :class="['tile', { warn: t.warn }]"
      :data-test="`tile-${t.key}`"
    >
      <span class="tl">{{ t.label }}</span>
      <strong class="tv">{{ t.value }}</strong>
      <span class="ts">{{ t.sub }}</span>
    </div>
  </div>
</template>
