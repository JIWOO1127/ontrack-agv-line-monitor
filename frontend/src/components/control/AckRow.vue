<script setup>
import { uiText } from './displayText'
// 권고·경보 아래 [확인] 줄. 확인 권한(can('ack'))이 있을 때만 버튼을 보인다.
// 이미 확인했으면 누가·언제 확인했는지 보인다.
import { hms } from './format'

defineProps({
  alert: { type: Object, required: true },
  canAck: { type: Boolean, default: false },
  need: { type: Boolean, default: false }, // 아직 확인 전인가 (summary.needsAck)
  busy: { type: Boolean, default: false }, // 확인 요청을 보내는 중
})
const emit = defineEmits(['ack'])
</script>

<template>
  <div v-if="need && canAck" class="ack">
    <span v-if="alert.level === 'CRITICAL' && alert.state === 'OPEN'" class="is-critical need">{{
      uiText('확인 필요')
    }}</span>
    <button
      type="button"
      class="ov-btn primary"
      data-test="ack"
      :disabled="busy"
      @click.stop="emit('ack')"
    >
      {{ busy ? uiText('보내는 중…') : uiText('확인') }}
    </button>
  </div>
  <div
    v-else-if="!need && (alert.ackedBy || alert.ackedAt)"
    class="ack done ov-muted"
    data-test="acked"
  >
    {{ uiText('확인함') }}<template v-if="alert.ackedBy"> · {{ alert.ackedBy }}</template>
    <template v-if="alert.ackedAt">
      · <span class="mono">{{ hms(alert.ackedAt) }}</span></template
    >
  </div>
</template>

<style scoped>
.ack {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 8px;
  padding: 0 12px;
  font-size: var(--fs-sm);
}
.ack.done {
  justify-content: flex-start;
}
.need {
  font-weight: 600;
}
.ack .ov-btn {
  min-width: 64px;
}
</style>
