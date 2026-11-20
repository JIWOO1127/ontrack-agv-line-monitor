<script setup>
// 화면 안 확인 대화상자 (브라우저 confirm 대신). Esc = 취소, 열리면 [취소]에 초점.
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { useControlLocale } from '@/domain/controlLocale'
import './plans.css'

const props = defineProps({
  open: { type: Boolean, default: false },
  title: { type: String, required: true },
  confirmText: { type: String, default: '확인' },
  busy: { type: Boolean, default: false },
})
const emit = defineEmits(['confirm', 'cancel'])
const { t } = useControlLocale()
const displayConfirmText = computed(() =>
  props.confirmText === '확인' ? t('확인', 'Confirm', '確認', '确认') : props.confirmText,
)

const cancelBtn = ref(null)
function onKey(e) {
  if (e.key === 'Escape' && !props.busy) emit('cancel')
}
watch(
  () => props.open,
  async (v) => {
    if (v) {
      window.addEventListener('keydown', onKey)
      await nextTick()
      cancelBtn.value?.focus()
    } else {
      window.removeEventListener('keydown', onKey)
    }
  },
  { immediate: true },
)
onBeforeUnmount(() => window.removeEventListener('keydown', onKey))
</script>

<template>
  <div v-if="open" class="dlg-back" @click.self="!busy && emit('cancel')">
    <div
      class="dlg pv-card"
      role="dialog"
      aria-modal="true"
      :aria-label="title"
      data-test="confirm-dialog"
    >
      <header class="pv-card-head">
        <h2>{{ title }}</h2>
      </header>
      <div class="pv-card-body body"><slot /></div>
      <footer class="foot">
        <button
          ref="cancelBtn"
          type="button"
          class="pv-btn"
          data-test="confirm-cancel"
          :disabled="busy"
          @click="emit('cancel')"
        >
          {{ t('취소', 'Cancel', 'キャンセル', '取消') }}
        </button>
        <button
          type="button"
          class="pv-btn primary"
          data-test="confirm-ok"
          :disabled="busy"
          @click="emit('confirm')"
        >
          {{ busy ? t('보내는 중…', 'Sending…', '送信中…', '正在发送…') : displayConfirmText }}
        </button>
      </footer>
    </div>
  </div>
</template>

<style scoped>
.dlg-back {
  position: fixed;
  inset: 0;
  z-index: 100;
  display: flex;
  align-items: center;
  justify-content: center;
  background: rgba(28, 28, 26, 0.32);
}
.dlg {
  width: min(440px, calc(100vw - 32px));
  box-shadow: var(--shadow);
}
.body {
  line-height: 1.55;
}
.foot {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  padding: 10px 14px 14px;
}
</style>
