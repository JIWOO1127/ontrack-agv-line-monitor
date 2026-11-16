<script setup>
// 단순 인라인 SVG 아이콘 (1.5px 선, currentColor). 이모지·아이콘 폰트 대신 사용. 목업에서 이식
defineProps({
  name: { type: String, required: true },
  size: { type: Number, default: 16 },
})
</script>

<template>
  <svg
    class="ov-icon"
    :width="size"
    :height="size"
    viewBox="0 0 16 16"
    fill="none"
    stroke="currentColor"
    stroke-width="1.5"
    stroke-linecap="round"
    stroke-linejoin="round"
    aria-hidden="true"
  >
    <path v-if="name === 'chev-left'" d="M10 3.5 5.5 8 10 12.5" />
    <path v-else-if="name === 'chev-right'" d="M6 3.5 10.5 8 6 12.5" />
    <path v-else-if="name === 'chev-up'" d="M3.5 10 8 5.5 12.5 10" />
    <path v-else-if="name === 'chev-down'" d="M3.5 6 8 10.5 12.5 6" />
    <path v-else-if="name === 'close'" d="M4 4l8 8M12 4l-8 8" />
    <path v-else-if="name === 'check'" d="M3.5 8.5 6.5 11.5 12.5 4.5" />
    <path v-else-if="name === 'play'" d="M5 3.5v9l7-4.5z" />
    <path v-else-if="name === 'pause'" d="M5.5 3.5v9M10.5 3.5v9" />
    <g v-else-if="name === 'restart'">
      <path d="M3 8a5 5 0 1 0 1.5-3.6" />
      <path d="M3 2.5v2.5h2.5" />
    </g>
    <!-- 전체 보기: 비스듬한 상자 -->
    <g v-else-if="name === 'overview'">
      <path d="M2.5 5.5 8 2.5l5.5 3v5L8 13.5l-5.5-3z" />
      <path d="M2.5 5.5 8 8.5l5.5-3M8 8.5v5" />
    </g>
    <!-- 위에서 보기: 사각 평면 -->
    <g v-else-if="name === 'top'">
      <rect x="2.5" y="2.5" width="11" height="11" />
      <path d="M2.5 8h11M8 2.5v11" />
    </g>
    <!-- 따라가기: 조준 표시 -->
    <g v-else-if="name === 'follow'">
      <circle cx="8" cy="8" r="4.5" />
      <path d="M8 1.5v3M8 11.5v3M1.5 8h3M11.5 8h3" />
    </g>
    <!-- 검색: 돋보기 -->
    <g v-else-if="name === 'search'">
      <circle cx="7" cy="7" r="4.5" />
      <path d="M10.5 10.5 14 14" />
    </g>
    <!-- 이력: 목록 -->
    <path
      v-else-if="name === 'history'"
      d="M5.5 4h8M5.5 8h8M5.5 12h8M2.5 4h.5M2.5 8h.5M2.5 12h.5"
    />
    <!-- 위치로 이동: 모서리 4개 -->
    <path
      v-else-if="name === 'focus'"
      d="M2.5 6V2.5H6M10 2.5h3.5V6M13.5 10v3.5H10M6 13.5H2.5V10M8 6.5v3M6.5 8h3"
    />
  </svg>
</template>

<style scoped>
.ov-icon {
  display: block;
  flex: none;
}
</style>
