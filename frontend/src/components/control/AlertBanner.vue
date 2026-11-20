<script setup>
import { localizeAlertTitle, uiText } from './displayText'
// 경보 배너: 미확인 CRITICAL 경보가 있을 때만 헤더 아래 가운데에 크게 뜬다.
// 가장 최근 1건 + "외 N건". [자세히]를 누르면 오른쪽 서랍(권고·경보)을 연다.
import { hms } from './format'

defineProps({
  // [{ id, kindLabel, title, target, ts }] — 첫 항목을 크게 보인다 (summary.bannerItems)
  items: { type: Array, required: true },
})
const emit = defineEmits(['view'])
</script>

<template>
  <div v-if="items.length" class="banner ov-panel" role="alert">
    <div class="lv">
      <svg
        width="22"
        height="22"
        viewBox="0 0 16 16"
        fill="none"
        stroke="currentColor"
        stroke-width="1.5"
        aria-hidden="true"
      >
        <path d="M8 2 14.5 13.5h-13z" stroke-linejoin="round" />
        <path d="M8 6.5v3.5M8 11.6v.4" stroke-linecap="round" />
      </svg>
      <span class="kind">{{ uiText(items[0].kindLabel) }}</span>
    </div>
    <div class="body">
      <div class="title">{{ localizeAlertTitle(items[0].title, items[0].kindLabel) }}</div>
      <div class="meta">
        <span v-if="items[0].target">{{ items[0].target }}</span>
        <span v-if="items[0].ts" class="mono">{{ hms(items[0].ts) }}</span>
        <span v-if="items.length > 1" class="more"
          >{{ uiText('외') }} <span class="mono">{{ items.length - 1 }}</span
          >{{ uiText('건') }}</span
        >
      </div>
    </div>
    <button type="button" class="ov-btn view" @click="emit('view', items[0])">
      {{ uiText('자세히') }}
    </button>
  </div>
</template>

<style scoped>
.banner {
  position: relative;
  display: flex;
  align-items: center;
  gap: 16px;
  width: 100%;
  max-width: 960px;
  height: var(--banner-h);
  padding: 0 14px 0 20px;
  overflow: hidden;
  white-space: nowrap;
  border-color: var(--critical);
  background: var(--critical-bg);
}
/* 왼쪽 6px 빨간 띠 */
.banner::before {
  content: '';
  position: absolute;
  left: 0;
  top: 0;
  bottom: 0;
  width: 6px;
  background: var(--critical);
}
.lv {
  flex: none;
  display: flex;
  align-items: center;
  gap: 8px;
  color: var(--critical);
  font-weight: 700;
  font-size: 16px;
}
.body {
  flex: 1;
  min-width: 0;
}
.title {
  font-size: 18px;
  font-weight: 700;
  overflow: hidden;
  text-overflow: ellipsis;
}
.meta {
  display: flex;
  gap: 14px;
  margin-top: 3px;
  font-size: var(--fs-md);
  color: var(--text-2);
  overflow: hidden;
}
.view {
  flex: none;
  height: 34px;
  padding: 0 16px;
  font-size: var(--fs-md);
  border-color: var(--critical);
}

/* 위험 경보는 배경과 아이콘을 천천히 깜빡여 눈에 띄게 한다.
   1.2초에 한 번(약 0.8Hz)이라 초당 3회 미만이다. 움직임 줄이기 설정이면 끈다. */
.banner {
  animation: banner-blink 1.2s ease-in-out infinite;
}
.lv svg {
  animation: banner-icon-blink 1.2s ease-in-out infinite;
}
@keyframes banner-blink {
  0%,
  100% {
    background: var(--critical-bg);
    box-shadow: 0 0 0 0 rgb(210 60 60 / 0%);
  }
  50% {
    background: #f6bcbc;
    box-shadow: 0 0 0 4px rgb(210 60 60 / 35%);
  }
}
@keyframes banner-icon-blink {
  0%,
  100% {
    opacity: 1;
  }
  50% {
    opacity: 0.35;
  }
}
@media (prefers-reduced-motion: reduce) {
  .banner,
  .lv svg {
    animation: none;
  }
}
</style>
