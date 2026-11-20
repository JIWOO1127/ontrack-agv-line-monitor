<script setup>
import { localizeAlertNote, localizeAlertTitle, uiText } from './displayText'
// 검사 라인 대기 정지·재가동 권고 카드 (INSPECTION_IDLE, 화면 설계서 §3.4 · interface.md "검사 라인 대기 정지 권고")
// 다음 차가 Q1에 오기까지 오래 걸리면 Q-CV1 정지 권고(STOP), 곧 오면 재가동 권고(RESTART).
// Q-CV1을 멈추고 켜는 것은 사람이 작업자 HMI에서 한다. 이 카드는 권고와 [확인]만.
import { computed } from 'vue'
import { EQUIP_STATE_LABEL, hms, label, mss, stateClass } from './format'
import { isAcked, needsAck, recommendationStage } from './summary'
import AckRow from './AckRow.vue'
import './recommendation.css'

const props = defineProps({
  alert: { type: Object, required: true },
  canAck: { type: Boolean, default: false },
  busy: { type: Boolean, default: false },
  ackError: { type: String, default: '' }, // 확인 실패 (T3-81)
})
const emit = defineEmits(['ack', 'select-vehicle'])

const stage = computed(() => recommendationStage(props.alert))
// 안내 문단 색도 경보 단계(level)를 따른다 (위험 빨강 · 주의 주황)
const guideTone = computed(
  () => ({ critical: 'is-crit', warning: 'is-warn' })[stage.value.tone] || '',
)
</script>

<template>
  <article
    class="rc"
    :class="[`st-${stage.tone}`, { 'is-acked': isAcked(alert) }]"
    :data-stage="stage.stage"
    :aria-label="uiText('검사 라인 대기 권고')"
  >
    <header class="rc-head">
      <span class="ov-tag stage" :class="stage.cls">{{ uiText(stage.text) }}</span>
      <span class="rc-title">{{ localizeAlertTitle(alert.title, '검사 라인 대기 권고') }}</span>
      <span class="mono ov-muted rc-ts">{{ hms(alert.updatedAt ?? alert.openedAt) }}</span>
    </header>
    <div v-if="alert.target" class="rc-target ov-muted">{{ alert.target }}</div>

    <dl class="rc-list facts">
      <dt>{{ uiText('다음 차 도착') }}</dt>
      <dd>
        <b class="mono big" data-test="next-arrival">{{ mss(alert.nextArrivalSec) }}</b>
        <span class="ov-muted"> {{ uiText('뒤 Q1 도착 예상') }}</span>
      </dd>
      <dt>{{ uiText('어느 차') }}</dt>
      <dd data-test="next-body">
        <template v-if="alert.nextBodyNo">
          <span>{{
            alert.fromCell ? `${alert.fromCell} ${uiText('셀')}` : uiText('BF (셀 없는 차)')
          }}</span>
          ·
          <button
            type="button"
            class="ov-link mono"
            @click="emit('select-vehicle', alert.nextBodyNo)"
          >
            {{ alert.nextBodyNo }}
          </button>
        </template>
        <span v-else class="ov-muted">{{ uiText('들어올 차 없음') }}</span>
      </dd>
      <dt>Q-CV1</dt>
      <dd>
        <b :class="stateClass(alert.qcvState)" data-test="qcv">{{
          label(EQUIP_STATE_LABEL, alert.qcvState)
        }}</b>
        <span class="ov-muted"> {{ uiText('· 검사 라인 컨베이어') }}</span>
      </dd>
      <template v-if="alert.causes?.length">
        <dt>{{ uiText('원인') }}</dt>
        <dd>
          <ul>
            <li v-for="(c, i) in alert.causes" :key="i">
              {{ localizeAlertNote(c, alert.causeNoteCodes?.[i], alert.causeNoteParams?.[i]) }}
            </li>
          </ul>
        </dd>
      </template>
      <template v-if="alert.suggestions?.length">
        <dt>{{ uiText('할 일') }}</dt>
        <dd>
          <ul>
            <li v-for="(s, i) in alert.suggestions" :key="i">
              {{ localizeAlertNote(s, alert.actionNoteCodes?.[i], alert.actionNoteParams?.[i]) }}
            </li>
          </ul>
        </dd>
      </template>
    </dl>

    <p v-if="stage.stage === 'stop'" class="guide" :class="guideTone" data-test="guide">
      {{ uiText('확인 후 작업자 HMI에서 Q-CV1(검사 라인)을 정지하세요. 차가 오래 오지 않습니다.') }}
    </p>
    <p v-else-if="stage.stage === 'restart'" class="guide" :class="guideTone" data-test="guide">
      {{ uiText('곧 차가 도착합니다. 작업자 HMI에서 Q-CV1을 다시 가동하세요 (가속 시간 포함).') }}
    </p>
    <p v-else-if="stage.stage === 'cleared'" class="guide" data-test="guide">
      {{ uiText('권고가 해제되었습니다.') }}
    </p>

    <AckRow
      :alert="alert"
      :can-ack="canAck"
      :busy="busy"
      :need="needsAck(alert)"
      :error="ackError"
      @ack="emit('ack', alert.id)"
    />
  </article>
</template>

<style scoped>
.facts {
  margin-top: 6px;
  grid-template-columns: 72px 1fr;
}
.big {
  font-size: var(--fs-xl);
  font-weight: 600;
}
</style>
