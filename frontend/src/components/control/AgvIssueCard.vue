<script setup>
// AGV 이상 카드 (T3-76). 이상 하나 = AGV 한 대 (control/agvIssues.js).
// 심각도별로 다르게 보인다:
//   위험 — 빨간 띠, 다섯 가지 전부(무엇·어디·언제부터·이유·무엇을), 이유를 모르면 현장 확인 순서
//   주의 — 주황 띠, 위와 같음
//   알림 — 한 줄짜리(무엇·어디·이유)
// 서버 경보(통신 끊김·진행 없음)가 있으면 확인 줄, 화면이 판단한 것(AGV 오류·작업 막힘)은 확인 기록이 없다고 적는다.
// 배너·소리는 쓰지 않는다(경보 단계 규칙: 진행 없음·통신 끊김은 '조치 필요').
import { computed } from 'vue'
import { LEVEL_LABEL, hms, label, sinceText } from './format'
import { uiText } from './displayText'
import { useControlLocale } from '@/domain/controlLocale'
import { isAcked, needsAck } from './summary'
import { FIELD_CHECKLIST } from './agvIssues'
import { useNow } from './useNow'
import AckRow from './AckRow.vue'
import './recommendation.css'

const props = defineProps({
  issue: { type: Object, required: true },
  canAck: { type: Boolean, default: false },
  busy: { type: Boolean, default: false },
  ackError: { type: String, default: '' }, // 확인 실패 (T3-81)
})
const emit = defineEmits(['ack', 'locate'])

const now = useNow()
const { t } = useControlLocale()
const i = computed(() => props.issue)
const compact = computed(() => i.value.severity === 'INFO')
const tone = computed(
  () => ({ CRITICAL: 'is-critical', WARNING: 'is-warning' })[i.value.severity] || '',
)
const stripe = computed(
  () => ({ CRITICAL: 'st-critical', WARNING: 'st-warning' })[i.value.severity] || 'st-info',
)
const since = computed(() => sinceText(i.value.since, now.value))
// 이유 줄: 제목에 이미 나온 첫 이유는 설명만, 나머지는 '제목 · 설명'
const reasonLines = computed(() =>
  i.value.reasons
    .map((r, k) => (k === 0 ? r.detail : [r.title, r.detail].filter(Boolean).join(' · ')))
    .filter(Boolean),
)
</script>

<template>
  <article
    class="rc"
    :class="[stripe, { compact, 'is-acked': isAcked(i.alert) }]"
    :data-severity="i.severity"
    data-test="issue-card"
    :aria-label="`${uiText('AGV 이상')} ${label(LEVEL_LABEL, i.severity)} ${i.agvId}`"
  >
    <header class="rc-head">
      <span class="ov-tag stage" :class="tone" data-test="issue-severity">{{
        label(LEVEL_LABEL, i.severity)
      }}</span>
      <span class="rc-title">{{ i.title }}</span>
      <span v-if="i.alert" class="mono ov-muted rc-ts">{{ hms(i.alert.openedAt) }}</span>
    </header>

    <dl class="rc-list st-rows">
      <dt>{{ uiText('어디') }}</dt>
      <dd>
        <button
          type="button"
          class="ov-link where"
          data-test="issue-where"
          :title="uiText('3D에서 이 AGV 보기')"
          @click="emit('locate', i.agvId)"
        >
          <b class="mono">{{ i.agvId }}</b
          ><template v-if="i.node">
            · <span class="mono">{{ i.node }}</span></template
          >
        </button>
      </dd>

      <template v-if="!compact && i.since != null">
        <dt>{{ uiText('언제부터') }}</dt>
        <dd>
          <b class="mono since" :class="tone" data-test="issue-since">{{ since || '—' }}</b>
          <span class="ov-muted">
            · <span class="mono">{{ hms(i.since) }}</span
            >{{ t('부터', ' onward', 'から', '起') }}</span
          >
        </dd>
      </template>

      <template v-if="!compact && i.taskId">
        <dt>{{ uiText('작업') }}</dt>
        <dd class="mono">{{ i.taskId }}</dd>
      </template>

      <template v-if="reasonLines.length">
        <dt>{{ uiText('이유') }}</dt>
        <dd data-test="issue-reasons">
          <div v-for="(l, k) in reasonLines" :key="k">{{ l }}</div>
        </dd>
      </template>

      <template v-if="!compact">
        <dt>{{ uiText('무엇을') }}</dt>
        <dd data-test="issue-actions">
          <template v-if="i.checklist">
            <div class="ov-muted">{{ uiText('현장에서 순서대로 확인') }}</div>
            <ol data-test="issue-checklist">
              <li v-for="c in FIELD_CHECKLIST" :key="c">{{ uiText(c) }}</li>
            </ol>
          </template>
          <ul v-else-if="i.actions.length">
            <li v-for="(a, k) in i.actions" :key="k">{{ a }}</li>
          </ul>
          <span v-else class="ov-muted">{{ uiText('할 일 정보 없음 · 현장 확인') }}</span>
        </dd>
      </template>
    </dl>

    <template v-if="i.alert">
      <AckRow
        :alert="i.alert"
        :can-ack="canAck"
        :busy="busy"
        :need="needsAck(i.alert)"
        :error="ackError"
        @ack="emit('ack', i.alert.id)"
      />
      <div v-if="needsAck(i.alert) && !canAck" class="foot ov-muted" data-test="issue-unacked">
        {{ uiText('아직 아무도 확인하지 않음') }}
      </div>
    </template>
    <div v-else-if="!compact" class="foot ov-faint" data-test="issue-derived">
      {{ uiText('AGV·FMS 상태로 판단 · 서버 경보 아님(확인 기록 없음)') }}
    </div>
  </article>
</template>

<style scoped>
.where {
  font-size: var(--fs-md);
  text-underline-offset: 4px;
}
.since {
  font-size: var(--fs-lg);
}
ol,
ul {
  margin: 2px 0 0;
  padding-left: 18px;
}
.foot {
  padding: 6px 12px 0;
  font-size: var(--fs-sm);
  text-align: right;
}
/* 위험은 바탕까지 칠해 목록에서 먼저 눈에 띄게 (색만으로 구분하지 않게 '위험' 글자도 같이) */
.rc.st-critical {
  background: var(--critical-bg);
}
.compact {
  padding-bottom: 6px;
}
</style>
