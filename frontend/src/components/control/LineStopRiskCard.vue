<script setup>
import { localizeAlertNote, localizeAlertTitle, uiText } from './displayText'
// 메인 라인 정지 카드 (LINE_STOP_RISK, 11/19부터 화면 글자에 '권고'를 쓰지 않음, 화면 설계서 §3.4 · interface.md "정지 권고 규칙")
// 여유 = T_full − T_clear. 여유 < 1택트 → 주의(WARNING), 여유 < 0 → 정지 권고(CRITICAL), 회복 후 10초 → 해제.
// 라인을 멈추라고 하지 않는다(11/19): 남은 여유 안에 원인(AGV·셀)을 처리해 라인이 계속 돌게 하는 것이 목적. 이 카드는 상황과 [확인]만.
import { computed } from 'vue'
import { hms, mss, sinceText } from './format'
import { isAcked, needsAck, recommendationStage } from './summary'
import { useNow } from './useNow'
import AckRow from './AckRow.vue'
import './recommendation.css'

const props = defineProps({
  alert: { type: Object, required: true },
  canAck: { type: Boolean, default: false },
  busy: { type: Boolean, default: false },
  // 이 권고의 원인인 진행 없음 AGV (T3-76): [{ alert, agvId, node, since }] (summary.stalledCauseOf + stalledInfo)
  // 카드를 따로 띄우지 않고 이 카드 안 '원인' 줄로 보인다
  stalled: { type: Array, default: () => [] },
  busyIds: { type: Array, default: () => [] },
  ackError: { type: String, default: '' }, // 이 권고 확인 실패 (T3-81)
  ackErrors: { type: Object, default: () => ({}) }, // 원인 줄(진행 없음) 확인 실패 { 경보 id: 글자 }
})
const emit = defineEmits(['ack', 'locate'])

const now = useNow()
// 원인 글자 중 진행 없음 AGV를 말하는 것은 위 '원인' 줄(진행 없음)과 겹치므로 뺀다
// 번역에 쓰는 causeNoteCodes·causeNoteParams와 짝을 맞추려고 원래 순서(i)를 같이 둔다
const otherCauses = computed(() =>
  (props.alert.causes || [])
    .map((c, i) => ({ c, i }))
    .filter(({ c }) => !props.stalled.some((s) => s.agvId && c.includes(s.agvId))),
)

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
    :class="[`st-${stage.stage}`, { 'is-acked': isAcked(alert) }]"
    :data-stage="stage.stage"
    :aria-label="uiText('메인 라인 정지')"
  >
    <header class="rc-head">
      <span class="ov-tag stage" :class="stage.cls">{{ uiText(stage.text) }}</span>
      <span class="rc-title">{{ localizeAlertTitle(alert.title, '메인 라인 정지') }}</span>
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

    <div v-for="s in stalled" :key="s.alert.id" class="stalled-cause" data-test="stalled-cause">
      <span class="ov-label">{{ uiText('원인') }}</span>
      <button
        type="button"
        class="ov-link"
        :title="uiText('3D에서 이 AGV 보기')"
        @click="emit('locate', s.agvId)"
      >
        <b class="mono">{{ s.agvId }}</b> {{ uiText('진행 없음')
        }}<template v-if="s.node">
          · <span class="mono">{{ s.node }}</span></template
        >
        · <b class="is-warning">{{ sinceText(s.since, now) || '—' }}</b>
      </button>
      <button
        v-if="canAck && needsAck(s.alert)"
        type="button"
        class="ov-btn"
        data-test="stalled-cause-ack"
        :disabled="busyIds.includes(s.alert.id)"
        @click.stop="emit('ack', s.alert.id)"
      >
        {{ uiText('진행 없음 확인') }}
      </button>
      <p
        v-if="ackErrors[s.alert.id] && needsAck(s.alert)"
        class="stalled-err is-critical"
        role="alert"
        data-test="ack-error"
      >
        {{ ackErrors[s.alert.id] }}
      </p>
    </div>

    <dl class="rc-list">
      <template v-if="otherCauses.length">
        <dt>{{ uiText('원인') }}</dt>
        <dd>
          <ul>
            <li v-for="o in otherCauses" :key="o.i">
              {{
                localizeAlertNote(o.c, alert.causeNoteCodes?.[o.i], alert.causeNoteParams?.[o.i])
              }}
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

    <p v-if="stage.stage === 'critical'" class="guide is-crit" data-test="guide">
      {{ uiText('여유가 없습니다. 원인을 바로 처리해 메인 라인이 멈추지 않게 하세요.') }}
    </p>
    <p v-else-if="stage.stage === 'warning'" class="guide" data-test="guide">
      {{ uiText('아직 여유가 있습니다. 원인을 미리 살펴 주세요.') }}
    </p>
    <p v-else-if="cleared" class="guide" data-test="guide">
      {{ uiText('여유가 회복되어 해제되었습니다.') }}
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
.stalled-cause {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 8px;
  margin: 4px 12px 2px;
  padding: 6px 8px;
  border: 1px solid var(--warning);
  border-radius: var(--radius);
  background: var(--warning-bg);
  font-size: var(--fs-md);
}
.stalled-cause .ov-link {
  text-underline-offset: 4px; /* 노드 이름의 '_'가 밑줄에 가리지 않게 */
}
.stalled-cause .ov-btn {
  margin-left: auto;
}
.stalled-err {
  flex-basis: 100%;
  margin: 0;
  font-size: var(--fs-sm);
}
.margin .ov-faint {
  margin-left: auto;
  font-size: var(--fs-xs);
}
</style>
