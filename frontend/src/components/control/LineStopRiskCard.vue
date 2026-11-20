<script setup>
import { localizeAlertNote, localizeAlertTitle, uiText } from './displayText'
// 메인 라인 정지 권고 카드 (LINE_STOP_RISK, 화면 설계서 §3.4 · interface.md "정지 권고 규칙")
// 여유 = T_full − T_clear. 여유 < 1택트 → 주의(WARNING), 여유 < 0 → 정지 권고(CRITICAL), 회복 후 10초 → 해제.
// 설비를 멈추는 것은 사람이 작업자 HMI에서 한다. 이 카드는 권고와 [확인]만.
import { computed } from 'vue'
import { hms, mss } from './format'
import { needsAck, recommendationStage } from './summary'
import AckRow from './AckRow.vue'
import './recommendation.css'

const props = defineProps({
  alert: { type: Object, required: true },
  canAck: { type: Boolean, default: false },
  busy: { type: Boolean, default: false },
})
const emit = defineEmits(['ack'])

const stage = computed(() => recommendationStage(props.alert))
const cleared = computed(() => stage.value.stage === 'cleared')
// 여유 null(열린 권고) = 서버가 무한대로 계산함. margin_state로 나눈다 (alerts.md):
//  - CANNOT_CLEAR: 쉬는 차체 AGV 없음·목적 셀 고장 → 비움 불가(위험)
//  - NO_RISK: 메인 라인에 차가 없어 BF가 차지 않음 → 위험 없음
// margin_state가 없는 응답(예전 서버)은 calc.t_full_s가 null이면 NO_RISK, 아니면 CANNOT_CLEAR로 본다
const marginOpen = computed(
  () => !cleared.value && props.alert.marginSec == null && props.alert.state !== 'CLEARED',
)
const nullKind = computed(() => {
  if (!marginOpen.value) return null
  const ms = props.alert.marginState
  if (ms === 'CANNOT_CLEAR' || ms === 'NO_RISK') return ms
  return props.alert.calc != null && props.alert.calc.tFullS == null ? 'NO_RISK' : 'CANNOT_CLEAR'
})
const neverFull = computed(() => nullKind.value === 'NO_RISK')
const noClear = computed(() => nullKind.value === 'CANNOT_CLEAR')
// 서버 계산 근거(alerts.md calc, 초). 무한대인 값은 null → '∞'
const sec = (v) => (v == null ? '∞' : mss(v))
const calcRows = computed(() => {
  const c = props.alert.calc
  if (!c) return []
  const rows = []
  if (c.bfOccupied != null && c.bfCapacity != null)
    rows.push({ k: 'BF 점유', v: `${c.bfOccupied}/${c.bfCapacity}${uiText('칸')}` })
  if (c.taktS != null) rows.push({ k: '택트', v: mss(c.taktS) })
  rows.push({ k: '다음 차 도착', v: sec(c.tNextS) })
  rows.push({ k: 'BF 만차 예상', v: sec(c.tFullS) })
  rows.push({ k: 'BF 비움 예상', v: sec(c.tClearS) })
  rows.push({ k: '· AGV 도착', v: sec(c.etaAgvS) })
  rows.push({ k: '· 셀 비움', v: sec(c.etaCellS) })
  return rows
})
const marginCls = computed(() => {
  const m = props.alert.marginSec
  if (noClear.value) return props.alert.level === 'CRITICAL' ? 'is-critical' : 'is-warning'
  if (cleared.value || m == null) return ''
  if (m < 0) return 'is-critical'
  return props.alert.level === 'WARNING' || props.alert.level === 'CRITICAL' ? 'is-warning' : ''
})
</script>

<template>
  <article
    class="rc"
    :class="[`st-${stage.stage}`]"
    :data-stage="stage.stage"
    :aria-label="uiText('메인 라인 정지 권고')"
  >
    <header class="rc-head">
      <span class="ov-tag stage" :class="stage.cls">{{ uiText(stage.text) }}</span>
      <span class="rc-title">{{ localizeAlertTitle(alert.title, '메인 라인 정지 권고') }}</span>
      <span class="mono ov-muted rc-ts">{{ hms(alert.updatedAt ?? alert.openedAt) }}</span>
    </header>
    <div v-if="alert.target" class="rc-target ov-muted">{{ alert.target }}</div>

    <div class="margin">
      <span class="ov-label">{{ uiText('남은 여유') }}</span>
      <b class="mono margin-num" :class="marginCls" data-test="margin">{{
        noClear ? uiText('비움 불가') : neverFull ? '∞' : mss(alert.marginSec)
      }}</b>
      <span class="ov-faint">{{
        noClear
          ? uiText('BF를 비울 AGV·셀이 없음')
          : neverFull
            ? uiText('위험 없음 · 라인에 차가 없어 BF가 차지 않음')
            : uiText('BF 만차 예상 − BF 비움 예상')
      }}</span>
    </div>

    <dl v-if="calcRows.length" class="rc-calc" data-test="calc" :aria-label="uiText('계산 근거')">
      <template v-for="r in calcRows" :key="r.k">
        <dt>{{ uiText(r.k) }}</dt>
        <dd class="mono">{{ r.v }}</dd>
      </template>
    </dl>

    <dl class="rc-list">
      <template v-if="alert.causes?.length">
        <dt>{{ uiText('원인 후보') }}</dt>
        <dd>
          <ul>
            <li v-for="(c, i) in alert.causes" :key="i">
              {{ localizeAlertNote(c, alert.causeNoteCodes?.[i], alert.causeNoteParams?.[i]) }}
            </li>
          </ul>
        </dd>
      </template>
      <template v-if="alert.suggestions?.length">
        <dt>{{ uiText('조치 제안') }}</dt>
        <dd>
          <ul>
            <li v-for="(s, i) in alert.suggestions" :key="i">
              {{ localizeAlertNote(s, alert.actionNoteCodes?.[i], alert.actionNoteParams?.[i]) }}
            </li>
          </ul>
        </dd>
      </template>
    </dl>

    <p v-if="stage.stage === 'critical'" class="guide is-crit" data-test="guide">
      {{
        uiText(
          '확인 후 작업자 HMI에서 메인 라인을 정지하세요. OnTrack은 설비를 직접 멈추지 않습니다.',
        )
      }}
    </p>
    <p v-else-if="stage.stage === 'warning'" class="guide" data-test="guide">
      {{ uiText('아직 정지할 단계는 아닙니다. 원인 후보를 살펴 주세요.') }}
    </p>
    <p v-else-if="cleared" class="guide" data-test="guide">
      {{ uiText('여유가 회복되어 권고가 해제되었습니다.') }}
    </p>

    <AckRow
      :alert="alert"
      :can-ack="canAck"
      :busy="busy"
      :need="needsAck(alert)"
      @ack="emit('ack', alert.id)"
    />
  </article>
</template>

<style scoped>
.margin {
  display: flex;
  align-items: baseline;
  gap: 8px;
  padding: 6px 12px 4px;
}
.margin-num {
  font-size: var(--fs-num);
  font-weight: 600;
  line-height: 1.1;
}
.margin .ov-faint {
  margin-left: auto;
  font-size: var(--fs-xs);
}
</style>
