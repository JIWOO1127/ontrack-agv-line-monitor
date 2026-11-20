<script setup>
import { uiText } from './displayText'
// 권고·경보 아래 [확인] 줄. 확인 권한(can('ack'))이 있을 때만 버튼을 보인다.
// 이미 확인했으면 누가·언제 확인했는지 보인다.
// T3-81: 확인 직후 JUST_ACKED_MS 동안은 "방금 확인함"을 진하게(눌러도 반응 없어 보이지 않게),
//        확인 요청이 실패하면 이 줄에 오류를 보이고 버튼은 다시 누를 수 있게 둔다.
import { computed } from 'vue'
import { hms } from './format'
import { JUST_ACKED_MS } from './summary'
import { useNow } from './useNow'

const props = defineProps({
  alert: { type: Object, required: true },
  canAck: { type: Boolean, default: false },
  need: { type: Boolean, default: false }, // 아직 확인 전인가 (summary.needsAck)
  busy: { type: Boolean, default: false }, // 확인 요청을 보내는 중
  error: { type: String, default: '' }, // 확인 요청 실패 글자 (ControlOverlay)
})
const emit = defineEmits(['ack'])

const now = useNow()
const just = computed(() => {
  const at = props.alert.ackedAt
  return at != null && now.value - at < JUST_ACKED_MS
})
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
      {{ busy ? uiText('보내는 중…') : uiText(error ? '다시 확인' : '확인') }}
    </button>
  </div>
  <div
    v-else-if="!need && (alert.ackedBy || alert.ackedAt)"
    class="ack done"
    :class="just ? 'just' : 'ov-muted'"
    data-test="acked"
  >
    {{ uiText(just ? '방금 확인함' : '확인함')
    }}<template v-if="alert.ackedBy"> · {{ alert.ackedBy }}</template>
    <template v-if="alert.ackedAt">
      · <span class="mono">{{ hms(alert.ackedAt) }}</span></template
    >
  </div>
  <p v-if="error && need" class="ack-err is-critical" role="alert" data-test="ack-error">
    {{ error }}
  </p>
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
.ack.just {
  font-weight: 600;
  color: var(--text);
}
.need {
  font-weight: 600;
}
.ack .ov-btn {
  min-width: 64px;
}
.ack-err {
  margin: 4px 0 0;
  padding: 0 12px;
  font-size: var(--fs-sm);
  text-align: right;
}
</style>
