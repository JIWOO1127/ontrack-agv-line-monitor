<script setup>
// BF 위험 카드 (T3-81): 3D 지도의 BF 위에 늘 떠 있는 카드(scene/bfCard.js 가 BF 이름표에 올린다).
// 서랍을 열지 않아도 한눈에 읽는다: 상태 → BF 점유(칸 그림) → 여유시간(크게) → 원인·픽업 담당 AGV → 대응.
// 값은 bfRiskSummary()(bfRisk.js)가 만든 summary 하나로 받는다. 없는 값은 '—'로 보이고 임의 숫자를 만들지 않는다.
// ACK(확인함)은 위험을 알아봤다는 표시일 뿐 해소가 아니다: 단계 색은 유지하고 '위험 지속'을 글자로 남긴다.
// 해소 뒤에 남는 여유시간은 해제 때의 옛 값이라 흐리게 보인다(is-stale).
import { computed } from 'vue'
import { NO_ACTION_NOTICE, localizeAlertNote, needsCheckText, uiText } from './displayText'
import { mss } from './format'
import './overlay.css'

const props = defineProps({
  // bfRiskSummary() 결과. null이면 아무것도 그리지 않는다
  summary: { type: Object, default: null },
})

// ACK는 인지이지 해소가 아니라는 설명(상태 글자의 title과 스크린리더용)
const ACK_NOTE = '확인(ACK)은 위험을 알아봤다는 표시이며, 해소된 것은 아닙니다.'

// state → 글자(색만으로 전달하지 않는다) · 색 클래스
const STATES = {
  normal: { text: '정상', cls: '' },
  warning: { text: '주의', cls: 'is-warning' },
  critical: { text: '정지 위험 · 대응 필요', cls: 'is-critical' },
  acked: { text: '확인함 · 위험 지속', cls: '' }, // 색은 원래 단계(level)를 따른다
  unknown: { text: '확인 필요', cls: 'is-unknown' },
  cleared: { text: '해소', cls: '' },
}

const s = computed(() => props.summary)
const stateKey = computed(() => (s.value && STATES[s.value.state] ? s.value.state : 'unknown'))
const levelCls = computed(() =>
  s.value?.level === 'CRITICAL' ? 'is-critical' : s.value?.level === 'WARNING' ? 'is-warning' : '',
)
// 직전 판정 유지(#128): 위험이던 경보가 판단 불가가 된 것. 서버가 단계를 CRITICAL 로 유지하니 위험 색을 유지한다
const held = computed(() => stateKey.value === 'unknown' && !!s.value?.held)
// 확인함·직전 판정 유지는 단계 색을 유지한다(위험 지속). 나머지는 표의 색
const tone = computed(() =>
  stateKey.value === 'acked' || held.value ? levelCls.value : STATES[stateKey.value].cls,
)
const stateText = computed(() =>
  held.value
    ? uiText('확인 필요 · 직전 판정 유지')
    : stateKey.value === 'unknown'
      ? needsCheckText()
      : uiText(STATES[stateKey.value].text),
)

const isNum = (v) => typeof v === 'number' && Number.isFinite(v)
const occupancy = computed(() => {
  const o = s.value?.occupied
  const c = s.value?.capacity
  return isNum(o) && isNum(c) ? `${o}/${c}${uiText('칸')}` : '—'
})
// 칸 그림: 전체 칸 수만큼, 찬 칸만 채운다. 칸 수를 모르면 그림을 만들지 않는다(점유가 칸 수보다 많아도 칸 수까지만)
const slots = computed(() => {
  const o = s.value?.occupied
  const c = s.value?.capacity
  if (!isNum(o) || !isNum(c) || c <= 0) return []
  return Array.from({ length: Math.min(c, 12) }, (_, i) => i < o)
})

const marginKind = computed(() => s.value?.margin?.kind ?? 'UNKNOWN')
const marginText = computed(() => {
  const m = s.value?.margin
  if (m?.kind === 'NUMBER') return isNum(m.sec) ? mss(m.sec) : '—'
  if (m?.kind === 'CANNOT_CLEAR') return uiText('비움 불가')
  if (m?.kind === 'NO_RISK') return uiText('위험 없음')
  // 경보가 없는 정상·해소 상태는 서버가 평소 여유를 안 주는 것이지 계산이 안 되는 게 아니다 → 값 없음 표시
  if (stateKey.value === 'normal' || stateKey.value === 'cleared') return '—'
  return uiText('계산 불가')
})
// 여유 숫자 색: 음수·비움 불가는 위험, 그 밖에 위험 단계면 단계 색
const marginCls = computed(() => {
  const m = s.value?.margin
  if (!m) return ''
  if (m.kind === 'NUMBER' && isNum(m.sec) && m.sec < 0) return 'is-critical'
  if (m.kind === 'CANNOT_CLEAR') return levelCls.value || 'is-critical'
  if (m.kind === 'NO_RISK' || m.kind === 'UNKNOWN') return ''
  return stateKey.value === 'warning' || stateKey.value === 'critical' || stateKey.value === 'acked'
    ? levelCls.value
    : ''
})

const noteText = (n) => (n ? localizeAlertNote(n.text, n.code, n.params) : '')
const causeText = computed(() => noteText(s.value?.cause))
const actionText = computed(() => noteText(s.value?.action))
// 픽업 담당 AGV: BF 출발 픽업이 진행 중인 task 의 AGV(여러 대면 목록 + 대수). 근거가 없으면 한 대를 고르지 않고 '확인 필요'
const agvIds = computed(() => s.value?.agvIds ?? [])
const agvText = computed(() => {
  if (!agvIds.value.length) return uiText('근거 없음 · 확인 필요')
  const list = agvIds.value.join(', ')
  return agvIds.value.length > 1 ? `${list} (${agvIds.value.length}${uiText('대')})` : list
})
// 원인 문구가 '가장 가까운 쉬는 AGV'면 후보다: 실제 픽업 담당(위)과 다를 수 있다
const causeIsCandidate = computed(() => {
  const c = s.value?.cause
  return (
    !!c && (/NEAREST/.test(c.code ?? '') || (c.text ?? '').startsWith('가장 가까운 쉬는 차체 AGV'))
  )
})
// 정상·해소는 원인·대응 줄을 보이지 않는다(보여 줄 위험이 없다). 값이 없으면 그 줄을 접는다
const showDetail = computed(() => stateKey.value !== 'normal' && stateKey.value !== 'cleared')
const showCause = computed(() => showDetail.value && causeText.value)
// 조치가 비었을 때도 대응 줄을 접지 않고 안내를 보인다(대응 불필요·정상으로 읽히지 않게)
const showAction = computed(() => showDetail.value)
</script>

<template>
  <section
    v-if="s"
    class="bf ov-panel"
    :class="[`st-${stateKey}`, tone]"
    role="status"
    :aria-label="uiText('BF 정지 위험 요약')"
    :data-state="stateKey"
    data-test="bf-risk"
  >
    <div class="bf-head">
      <b class="bf-name" data-test="bf-name">BF</b>
      <span
        class="ov-tag stage"
        :class="tone"
        :title="stateKey === 'acked' ? uiText(ACK_NOTE) : undefined"
        data-test="bf-state"
        >{{ stateText }}</span
      >
      <span v-if="stateKey === 'acked'" class="ov-sr" data-test="bf-ack-note">{{
        uiText(ACK_NOTE)
      }}</span>
      <span v-if="s.blocked" class="ov-tag is-critical" data-test="bf-blocked">{{
        uiText('라인 막힘')
      }}</span>
    </div>
    <div class="bf-metrics">
      <span class="bf-metric">
        <span class="ov-label">{{ uiText('BF 점유') }}</span>
        <span class="bf-occ">
          <span v-if="slots.length" class="bf-slots" aria-hidden="true" data-test="bf-slots">
            <i v-for="(full, i) in slots" :key="i" class="bf-slot" :class="{ 'is-full': full }" />
          </span>
          <b class="mono bf-occ-text" data-test="bf-occupancy">{{ occupancy }}</b>
        </span>
      </span>
      <span class="bf-metric">
        <span class="ov-label">{{ uiText('여유시간') }}</span>
        <b
          class="mono bf-margin"
          :class="[
            marginCls,
            { 'bf-word': marginKind !== 'NUMBER', 'is-stale': stateKey === 'cleared' },
          ]"
          data-test="bf-margin"
          :data-kind="marginKind"
          >{{ marginText }}</b
        >
      </span>
    </div>
    <p v-if="showCause" class="bf-line" data-test="bf-cause">
      <span class="ov-label">{{ uiText('원인') }}</span>
      <span class="bf-text">{{ causeText || '—' }}</span>
      <span v-if="causeIsCandidate" class="ov-faint bf-cand" data-test="bf-candidate">{{
        uiText('후보이며 실제 배정과 다를 수 있음')
      }}</span>
    </p>
    <p v-if="showDetail" class="bf-line" data-test="bf-agv-line">
      <span class="ov-label">{{ uiText('픽업 담당 AGV') }}</span>
      <span
        class="bf-agv"
        :class="agvIds.length ? 'mono' : 'ov-faint'"
        :data-known="agvIds.length ? 'true' : 'false'"
        data-test="bf-agv"
        >{{ agvText }}</span
      >
    </p>
    <p
      v-if="showAction"
      class="bf-line"
      :data-empty="actionText ? undefined : 'true'"
      data-test="bf-action"
    >
      <span class="ov-label">{{ uiText('대응') }}</span>
      <span class="bf-text" :class="{ 'ov-faint': !actionText }">{{
        actionText || uiText(NO_ACTION_NOTICE)
      }}</span>
    </p>
  </section>
</template>

<style scoped>
/* 3D 위에 뜨는 카드. 글자는 지도 위 다른 이름표(.fs-st)와 같은 11px, 지도와 섞이지 않게 단계 색 테두리·왼쪽 띠로 구분하고 여유시간만 조금 크게 */
.bf {
  position: relative;
  box-sizing: border-box;
  width: 214px;
  padding: 4px 8px 4px 12px;
  overflow: hidden;
  border: 1px solid var(--line-strong);
  border-radius: 3px;
  background: var(--surface);
  box-shadow: 0 2px 6px rgb(0 0 0 / 22%);
  font-size: var(--fs-xs);
  line-height: 15px;
  text-align: left;
  cursor: pointer;
}
/* 왼쪽 4px 단계 띠: 색만으로 전달하지 않도록 상태 글자(.ov-tag)를 함께 둔다 */
.bf::before {
  content: '';
  position: absolute;
  left: 0;
  top: 0;
  bottom: 0;
  width: 4px;
  background: var(--line-strong);
}
.bf.is-critical {
  border-color: var(--critical);
  background: var(--critical-bg);
}
.bf.is-critical::before {
  background: var(--critical);
}
.bf.is-warning {
  border-color: var(--warning);
  background: var(--warning-bg);
}
.bf.is-warning::before {
  background: var(--warning);
}
/* 확인함: 위험은 계속되니 띠·테두리 색은 유지, 바탕은 평소로 낮춘다 */
.bf.st-acked {
  background: var(--surface);
}
.bf.st-unknown {
  border-color: var(--line-strong);
  background: var(--surface-2);
}
.bf.st-unknown::before {
  background: var(--unknown);
}
/* 직전 판정 유지: 판단 불가여도 위험 색을 유지한다 */
.bf.st-unknown.is-critical {
  border-color: var(--critical);
  background: var(--critical-bg);
}
.bf.st-unknown.is-critical::before {
  background: var(--critical);
}
/* .bf에 붙은 색 클래스(is-critical·is-warning)가 글자색까지 바꾸지 않게 되돌린다 */
.bf.is-critical,
.bf.is-warning {
  color: var(--text);
}
.bf-head {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
}
.bf-name {
  font-size: var(--fs-sm);
}
.bf .ov-label {
  font-size: var(--fs-xs);
}
.bf-metrics {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 8px;
  margin-top: 2px;
}
.bf-metric {
  display: flex;
  flex-direction: column;
  gap: 0;
  min-width: 0;
}
.bf-occ {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.bf-occ-text {
  font-size: var(--fs-sm);
}
.bf-slots {
  display: inline-flex;
  gap: 2px;
}
.bf-slot {
  width: 9px;
  height: 9px;
  box-sizing: border-box;
  border: 1.5px solid var(--text);
  border-radius: 2px;
  background: transparent;
}
.bf-slot.is-full {
  background: var(--text);
}
.bf-margin {
  font-size: 16px;
  line-height: 1.1;
}
.bf-margin.bf-word {
  font-size: var(--fs-sm);
}
/* 해소 뒤 값은 해제 때의 옛 값 */
.bf-margin.is-stale {
  opacity: 0.5;
}
.bf-line {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 0 5px;
  margin: 2px 0 0;
  min-width: 0;
  font-size: var(--fs-xs);
  line-height: 15px;
}
.bf-text {
  flex: 1 1 100px; /* 길면 라벨 옆에서 줄을 바꾼다(라벨 아래로 떨어지지 않게) */
  min-width: 0;
  overflow-wrap: anywhere;
}
.bf-agv {
  flex: none;
}
.bf-cand {
  flex-basis: 100%;
  font-size: var(--fs-xs);
}
</style>
