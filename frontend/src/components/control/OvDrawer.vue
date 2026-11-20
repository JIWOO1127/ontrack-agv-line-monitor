<script setup>
import { uiText } from './displayText'
// 서랍 껍데기: 화면 가장자리에서 미끄러져 나오는 패널 + 바깥 모서리에 붙은 손잡이
// 닫혀 있으면 손잡이만 보인다. 손잡이는 서랍과 한 몸이라 열고 닫을 때 같이 움직인다.
// 위치(top/bottom/left/right)는 ControlOverlay가 CSS 변수로 정한다.
import { computed } from 'vue'
import OvIcon from './OvIcon.vue'

const props = defineProps({
  side: { type: String, required: true }, // 'left' | 'right' | 'bottom'
  open: { type: Boolean, default: false },
  label: { type: String, default: '' }, // 손잡이 접근성 이름
})
const emit = defineEmits(['toggle'])

const chevron = computed(() => {
  if (props.side === 'left') return props.open ? 'chev-left' : 'chev-right'
  if (props.side === 'right') return props.open ? 'chev-right' : 'chev-left'
  return props.open ? 'chev-down' : 'chev-up'
})
</script>

<template>
  <section class="drawer" :class="[`drawer--${side}`, { 'is-open': open }]" :aria-label="label">
    <div class="drawer-body ov-panel" :inert="!open || undefined">
      <slot />
    </div>
    <button
      type="button"
      class="handle"
      :aria-expanded="open"
      :aria-label="`${label} ${open ? uiText('닫기') : uiText('열기')}`"
      @click="emit('toggle')"
    >
      <OvIcon :name="chevron" :size="14" class="handle-icon" />
      <span class="handle-text"><slot name="handle" /></span>
    </button>
  </section>
</template>

<style scoped>
.drawer {
  position: absolute;
  pointer-events: none; /* 서랍 영역 중 실제 패널·손잡이만 클릭을 받음 */
  transition:
    transform 180ms ease-out,
    top 180ms ease-out,
    bottom 180ms ease-out;
  z-index: 20;
}
.drawer-body {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  pointer-events: auto;
  box-shadow: none;
}
.drawer.is-open .drawer-body {
  box-shadow: var(--shadow);
}

/* 왼쪽: 닫힘 = 화면 밖, 열림 = 가장자리에서 12px */
.drawer--left {
  left: 0;
  top: var(--ov-top);
  bottom: var(--ov-side-bottom);
  width: var(--drawer-left-w);
  transform: translateX(-100%);
}
.drawer--left.is-open {
  transform: translateX(var(--gap));
}
.drawer--right {
  right: 0;
  top: var(--ov-top);
  bottom: var(--ov-side-bottom);
  width: var(--drawer-right-w);
  transform: translateX(100%);
}
.drawer--right.is-open {
  transform: translateX(calc(-1 * var(--gap)));
}
.drawer--bottom {
  left: var(--gap);
  right: var(--gap);
  bottom: 0;
  height: var(--drawer-bottom-h);
  transform: translateY(100%);
}
.drawer--bottom.is-open {
  transform: translateY(calc(-1 * var(--gap)));
}

/* 손잡이 */
.handle {
  position: absolute;
  pointer-events: auto;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 0;
  border: 1px solid var(--line);
  background: var(--surface);
  color: var(--text);
  box-shadow: var(--shadow);
  cursor: pointer;
  font-size: var(--fs-sm);
  white-space: nowrap;
}
.handle:hover {
  background: var(--surface-2);
}
.handle-icon {
  color: var(--text-2);
}
.handle-text {
  display: flex;
  align-items: center;
  gap: 8px;
}

/* 좌우 손잡이: 세로 탭, 서랍 바깥 모서리 세로 중앙. 글씨는 옆으로 눕힘 */
.drawer--left .handle,
.drawer--right .handle {
  top: 50%;
  width: var(--handle);
  min-height: 120px;
  padding: 12px 0;
  flex-direction: column;
  transform: translateY(-50%);
}
.drawer--left .handle {
  left: 100%;
  border-left: 0;
  border-radius: 0 var(--radius) var(--radius) 0;
}
.drawer--right .handle {
  right: 100%;
  border-right: 0;
  border-radius: var(--radius) 0 0 var(--radius);
}
.drawer--left .handle-text,
.drawer--right .handle-text {
  writing-mode: vertical-rl;
  text-orientation: sideways;
}
/* 왼쪽 탭은 아래→위로 읽히게 (일반적인 왼쪽 세로 탭 방향) */
.drawer--left .handle-text {
  transform: rotate(180deg);
}
.drawer--left .handle {
  flex-direction: column-reverse;
}

/* 아래 손잡이: 가로 탭, 서랍 위 모서리 가로 중앙 */
.drawer--bottom .handle {
  bottom: 100%;
  left: 50%;
  height: var(--handle);
  padding: 0 14px;
  transform: translateX(-50%);
  border-bottom: 0;
  border-radius: var(--radius) var(--radius) 0 0;
}
.drawer--bottom.is-open .handle {
  bottom: 100%;
}
</style>
