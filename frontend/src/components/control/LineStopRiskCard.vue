<script setup>
import { NO_ACTION_NOTICE, localizeAlertNote, localizeAlertTitle, uiText } from './displayText'
// 메인 라인 정지 위험 카드 (LINE_STOP_RISK, 화면 글자에 '권고'를 쓰지 않음, 화면 설계서 §3.4 · interface.md "정지 권고 규칙")
// 여유 = T_full − T_clear. 여유 < 1택트 → 주의(WARNING), 여유 < 0 → 정지 위험 · 대응 필요(CRITICAL), 회복 후 10초 → 해제.
// 라인을 멈추라고 하지 않는다(11/19, T3-81): 남은 여유 안에 원인(AGV·셀)을 처리해 라인이 계속 돌게 하는 것이 목적.
// 설비 정지 여부는 작업자 HMI에서 판단한다(안전 비상정지 절차는 그대로). 이 카드는 상황과 [확인]만.
import { computed } from 'vue'
import { hms, mss, sinceText } from './format'
import { isAcked, needsAck, recommendationStage } from './summary'
import { useNow } from './useNow'
import { splitPrimaryCause } from './marginTrend'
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

// T3-101 결정 원인(calc.primaryCause): 그 원인 줄을 맨 위에 굵게, 나머지는 흐리게.
// 결정 원인이 없거나(옛 경보) 모르는 값이면 label 이 null 이고 예전과 같은 순서·모양
const causeSplit = computed(() =>
  splitPrimaryCause(props.alert.calc?.primaryCause, otherCauses.value, props.alert.causeNoteCodes),
)
const causeText = (o) =>
  localizeAlertNote(o.c, props.alert.causeNoteCodes?.[o.i], props.alert.causeNoteParams?.[o.i])
// 가장 위험했던 순간(calc.worst): 여유 null = 비움 불가. 없으면 줄을 그리지 않는다
const worstText = computed(() => {
  const w = props.alert.calc?.worst
  if (!w) return null
  const m =
    w.marginS == null
      ? uiText('비움 불가')
      : `${uiText('여유')} ${w.marginS < 0 ? '−' : ''}${Math.abs(w.marginS)}${uiText('초')}`
  return `${uiText('가장 위험했던 순간')}: ${m}${w.at != null ? ` (${hms(w.at)})` : ''}`
})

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
  if (ms === 'CANNOT_CLEAR' || ms === 'NO_RISK' || ms === 'UNKNOWN') return ms
  return props.alert.calc != null && props.alert.calc.tFullS == null ? 'NO_RISK' : 'CANNOT_CLEAR'
})
const neverFull = computed(() => nullKind.value === 'NO_RISK')
const noClear = computed(() => nullKind.value === 'CANNOT_CLEAR')
// 판단 불가(#128): 서버가 모름을 알렸다. '비움 불가'로 보이면 안 된다. 위험이던 경보는 단계가 CRITICAL 로 유지되고
// '확인 필요 · 직전 판정 유지', 처음부터 판단 불가(주의)는 '관리자 확인 필요'
const unknownMargin = computed(() => nullKind.value === 'UNKNOWN')
const heldUnknown = computed(() => unknownMargin.value && props.alert.level === 'CRITICAL')
const marginWord = computed(() =>
  noClear.value
    ? uiText('비움 불가')
    : unknownMargin.value
      ? uiText(heldUnknown.value ? '확인 필요 · 직전 판정 유지' : '관리자 확인 필요')
      : null,
)
// 열린 위험·주의인데 조치가 비었으면 안내(대응 불필요·정상으로 읽히지 않게)
const showNoAction = computed(
  () =>
    !cleared.value &&
    (props.alert.level === 'WARNING' || props.alert.level === 'CRITICAL') &&
    !props.alert.suggestions?.length,
)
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
  // t_full_s 는 BF 가 차는 시점이 아니라 다음 차체를 못 받는 시점이다 (T3-87). 꽉 차는 시점은 t_bf_full_s 가 있을 때만
  if (c.tBfFullS !== undefined) rows.push({ k: 'BF 꽉 참 예상', v: sec(c.tBfFullS) })
  rows.push({ k: '입고 차단 예상', v: sec(c.tFullS) })
  rows.push({ k: 'BF 비움 예상', v: sec(c.tClearS) })
  rows.push({ k: '· AGV 도착', v: sec(c.etaAgvS) })
  rows.push({ k: '· 셀 비움', v: sec(c.etaCellS) })
  return rows
})
const marginCls = computed(() => {
  const m = props.alert.marginSec
  if (noClear.value) return props.alert.level === 'CRITICAL' ? 'is-critical' : 'is-warning'
  if (unknownMargin.value) return props.alert.level === 'CRITICAL' ? 'is-critical' : ''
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
    :aria-label="uiText('메인 라인 정지 위험')"
  >
    <header class="rc-head">
      <span class="ov-tag stage" :class="stage.cls">{{ uiText(stage.text) }}</span>
      <span class="rc-title">{{ localizeAlertTitle(alert.title, '메인 라인 정지 위험') }}</span>
      <span class="mono ov-muted rc-ts">{{ hms(alert.updatedAt ?? alert.openedAt) }}</span>
    </header>
    <div v-if="alert.target" class="rc-target ov-muted">{{ alert.target }}</div>

    <div class="margin">
      <span class="ov-label">{{ uiText('남은 여유') }}</span>
      <b
        class="mono margin-num"
        :class="[marginCls, { 'is-word': unknownMargin }]"
        data-test="margin"
        >{{ marginWord ?? (neverFull ? '∞' : mss(alert.marginSec)) }}</b
      >
      <span class="ov-faint">{{
        noClear
          ? uiText('BF를 비울 AGV·셀이 없음')
          : unknownMargin
            ? uiText('현재 자료로 판단할 수 없음')
            : neverFull
              ? uiText('위험 없음 · 라인에 차가 없어 BF가 차지 않음')
              : uiText('입고 차단 예상 − BF 비움 예상')
      }}</span>
    </div>

    <p v-if="worstText" class="rc-worst" data-test="worst">{{ worstText }}</p>

    <dl v-if="calcRows.length" class="rc-calc" data-test="calc" :aria-label="uiText('계산 근거')">
      <template v-for="r in calcRows" :key="r.k">
        <dt>{{ uiText(r.k) }}</dt>
        <dd class="mono">{{ r.v }}</dd>
      </template>
    </dl>

    <!-- 진행 없음 AGV 는 위험(빨강): 배너·3D 이름표·AGV 칸과 같은 색. 이 권고가 주의여도 원인 칸은 자기 심각도를 따른다 -->
    <div
      v-for="s in stalled"
      :key="s.alert.id"
      class="stalled-cause st-critical"
      :data-alert-id="s.alert.id"
      data-test="stalled-cause"
    >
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
        · <b class="is-critical">{{ sinceText(s.since, now) || '—' }}</b>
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
      <template v-if="otherCauses.length || causeSplit.label">
        <dt>{{ uiText('원인') }}</dt>
        <dd>
          <ul>
            <!-- 결정 원인: 이름(AGV 쪽은 멈춤·끊김·부족 구분) + 그 원인 줄을 굵게 맨 위에 -->
            <li v-if="causeSplit.label" class="primary-cause" data-test="primary-cause">
              <span class="ov-tag pc-tag">{{ uiText('결정 원인') }}</span>
              <b>{{ uiText(causeSplit.label) }}</b>
              <b v-if="causeSplit.primary" class="pc-line">{{ causeText(causeSplit.primary) }}</b>
            </li>
            <li v-for="o in causeSplit.rest" :key="o.i" :class="{ 'is-dim': causeSplit.label }">
              {{ causeText(o) }}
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

    <p v-if="showNoAction" class="rc-no-action ov-faint" data-test="no-action">
      <span class="ov-label">{{ uiText('할 일') }}</span> {{ uiText(NO_ACTION_NOTICE) }}
    </p>

    <p v-if="stage.stage === 'critical'" class="guide is-crit" data-test="guide">
      {{ uiText('정지 위험입니다. 원인을 확인하고 지금 할 수 있는 대응을 먼저 하세요.') }}
    </p>
    <!-- 실제 안전 이상은 별개 안내: 대응 안내가 '정지하라'로 읽히지 않게 따로 둔다 (승재님 11/20) -->
    <p v-if="stage.stage === 'critical'" class="guide" data-test="guide-safety">
      {{
        uiText(
          '실제 안전 이상이면 현장 절차를 따르세요. 설비 정지 여부는 작업자 HMI에서 판단하며, OnTrack은 설비를 직접 멈추지 않습니다.',
        )
      }}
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
.margin-num.is-word {
  font-size: var(--fs-lg);
}
.rc-no-action .ov-label {
  margin-right: 6px;
}
.rc-no-action {
  margin: 4px 12px 0;
  font-size: var(--fs-md);
  line-height: 1.4;
}
.stalled-cause {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 8px;
  margin: 4px 12px 2px;
  padding: 6px 8px;
  border: 1px solid var(--critical);
  border-radius: var(--radius);
  background: var(--critical-bg);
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
.rc-worst {
  margin: 0 12px 4px;
  font-size: var(--fs-sm);
}
.primary-cause .pc-tag {
  margin-right: 6px;
}
.primary-cause .pc-line {
  display: block;
  margin-top: 2px;
}
.rc-list li.is-dim {
  opacity: 0.6;
}
.margin .ov-faint {
  margin-left: auto;
  font-size: var(--fs-xs);
}
</style>
