<script setup>
// CSV 파일 고르기 / 끌어다 놓기. 파일 1개만. 고른 파일은 'file' 이벤트로 올린다.
import { computed, ref } from 'vue'
import { useControlLocale } from '@/domain/controlLocale'
import './plans.css'

const props = defineProps({
  disabled: { type: Boolean, default: false },
  compact: { type: Boolean, default: false }, // 한 줄 높이 (계획 시트 아래)
  label: { type: String, default: '' },
})
const emit = defineEmits(['file'])
const { t } = useControlLocale()
const displayLabel = computed(
  () =>
    props.label ||
    t(
      '투입 계획 CSV를 끌어다 놓거나 눌러서 고르세요',
      'Drop the production-plan CSV here or select a file',
      '投入計画CSVをドロップするか選択してください',
      '将投产计划CSV拖放到此处或选择文件',
    ),
)

const over = ref(false)
const input = ref(null)

function pick() {
  if (!props.disabled) input.value?.click()
}
function onChange(e) {
  const f = e.target.files?.[0]
  if (f) emit('file', f)
  e.target.value = '' // 같은 파일을 다시 골라도 change가 일어나게
}
function onDrop(e) {
  over.value = false
  if (props.disabled) return
  const f = e.dataTransfer?.files?.[0]
  if (f) emit('file', f)
}
</script>

<template>
  <div
    class="drop"
    :class="{ over, disabled, compact }"
    role="button"
    :tabindex="disabled ? -1 : 0"
    :aria-disabled="disabled"
    data-test="drop"
    @click="pick"
    @keydown.enter.prevent="pick"
    @keydown.space.prevent="pick"
    @dragover.prevent="over = !disabled"
    @dragleave="over = false"
    @drop.prevent="onDrop"
  >
    <svg
      width="22"
      height="22"
      viewBox="0 0 16 16"
      fill="none"
      stroke="currentColor"
      stroke-width="1.3"
      aria-hidden="true"
    >
      <path
        d="M8 10.5V2.5M5 5.5l3-3 3 3M2.5 10v3.5h11V10"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
    </svg>
    <span>{{ displayLabel }}</span>
    <input
      ref="input"
      type="file"
      accept=".csv,text/csv"
      hidden
      data-test="file-input"
      @change="onChange"
    />
  </div>
</template>

<style scoped>
.drop {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  min-height: 110px;
  padding: 16px;
  border: 1px dashed var(--line-strong);
  border-radius: var(--radius);
  background: var(--surface-2);
  color: var(--text-2);
  cursor: pointer;
  text-align: center;
}
.drop.compact {
  flex-direction: row;
  min-height: 44px;
  padding: 8px 16px;
}
.drop:hover,
.drop.over {
  border-color: var(--text);
  color: var(--text);
}
.drop.disabled {
  cursor: default;
  color: var(--text-3);
  border-color: var(--line);
}
.drop:focus-visible {
  outline: 2px solid var(--text);
  outline-offset: 2px;
}
</style>
