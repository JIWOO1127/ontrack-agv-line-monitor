<script setup>
import { localizeAlertNotes, uiText } from './displayText'
// 오른쪽 서랍 "권고 · 경보": 위에서부터 AGV 이상(11/19 맨 위로) → 라인(메인 라인 정지·검사 라인) → 그 밖의 경보.
// 미확인이 위(summary.sortAlerts). [확인]은 확인 권한(can('ack'))이 있을 때만 보인다.
// T3-81: 확인한 카드는 각 칸에서 확인 전 것 아래로, 흐리게(is-acked). 확인 실패는 그 카드에.
// T3-76: 맨 위 "AGV" 칸 = AGV 이상(agvIssues: 통신 끊김·진행 없음 경보 + AGV 오류 + 작업 막힘), 위험 → 주의 → 알림.
//        진행 없음이 정지 권고의 원인이면 권고 카드 안 '원인' 줄로만 보이고 AGV 칸에 따로 안 띄운다.
//        같은 종류(이유)가 3개 이상이면 묶고 누르면 펼친다. 기록만 단계(RECORD)는 목록에서 뺀다.
import { computed, nextTick, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { useControlLocale } from '@/domain/controlLocale'
import { ALERT_KIND_LABEL, ALERT_STATE_LABEL, LEVEL_LABEL, hms, label } from './format'
import {
  RECOMMENDATION_KINDS,
  alertTier,
  groupAlerts,
  isAcked,
  levelTone,
  needsAck,
  sortAlerts,
  stalledCauseOf,
  stalledInfo,
  worstLevel,
} from './summary'
import LineStopRiskCard from './LineStopRiskCard.vue'
import InspectionIdleCard from './InspectionIdleCard.vue'
import LineMarginTrend from './LineMarginTrend.vue'
import LineStopCauseBars from './LineStopCauseBars.vue'
import { agvIssues, groupIssues, issueFocusKey, shownLevel } from './agvIssues'
import AgvIssueCard from './AgvIssueCard.vue'
import AckRow from './AckRow.vue'
import './recommendation.css'

const props = defineProps({
  alerts: { type: [Array, Object], default: () => [] }, // Alert[] 또는 id → Alert
  canAck: { type: Boolean, default: false },
  busyIds: { type: Array, default: () => [] }, // 확인 요청을 보내는 중인 경보 id
  ackErrors: { type: Object, default: () => ({}) }, // 확인 실패 { 경보 id: 글자 } (T3-81, 그 카드에 보인다)
  agvs: { type: Object, default: () => ({}) }, // AGV 이상(오류·마지막 노드·적재)
  tasks: { type: Object, default: () => ({}) }, // AGV 이상(작업 막힘 BLOCKED·block_cause)
  // 경보 보기 신호 { seq, id } (3D BF 카드를 누르면 스토어가 올린다): seq 가 바뀔 때마다 그 경보 카드로 가서 잠깐 강조한다
  focus: { type: Object, default: () => ({ seq: 0, id: null }) },
})
const emit = defineEmits(['ack', 'select-vehicle', 'locate'])
const { language } = useControlLocale()
const kindLabel = (kind) => label(ALERT_KIND_LABEL, kind)

const sorted = computed(() => sortAlerts(props.alerts).filter((a) => alertTier(a) !== 'RECORD'))
const recs = computed(() => sorted.value.filter((a) => RECOMMENDATION_KINDS.includes(a.kind)))
// 권고별 원인 진행 없음 AGV
const causeOf = computed(() => {
  const out = {}
  for (const r of recs.value)
    out[r.id] = stalledCauseOf(r, sorted.value).map((s) => ({
      alert: s,
      ...stalledInfo(s, props.agvs?.[s.target]),
    }))
  return out
})
const embedded = computed(
  () => new Set(Object.values(causeOf.value).flatMap((l) => l.map((s) => s.alert.id))),
)
const issues = computed(() =>
  agvIssues(sorted.value, props.agvs, props.tasks, { skipAlertIds: [...embedded.value] }),
)
const issueRows = computed(() => groupIssues(issues.value))
const inIssue = computed(() => new Set(issues.value.map((i) => i.alert?.id).filter(Boolean)))
const others = computed(() =>
  sorted.value.filter(
    (a) =>
      !RECOMMENDATION_KINDS.includes(a.kind) &&
      !embedded.value.has(a.id) &&
      !inIssue.value.has(a.id),
  ),
)
const rows = computed(() => groupAlerts(others.value))
const open = reactive({}) // 묶음 펼침 { kind: true }

// ---- 경보 보기 신호: 묶음이 접혀 있으면 펼치고, 카드로 스크롤하고, 잠깐 강조한다 ----
const FOCUS_MS = 1600
const scrollEl = ref(null)
const focusedId = ref(null)
let focusTimer = null
watch(
  () => props.focus?.seq,
  async (seq) => {
    const id = props.focus?.id
    if (!seq || id == null) return // id 가 없으면 서랍만 열린 상태
    const key = String(id)
    for (const row of rows.value)
      if (row.items?.some((a) => String(a.id) === key)) open[row.kind] = true
    for (const row of issueRows.value)
      if (row.items?.some((i) => issueFocusKey(i) === key)) open[row.key] = true
    await nextTick()
    const el = scrollEl.value?.querySelector(`[data-alert-id="${CSS.escape(key)}"]`)
    if (!el) return // 목록에 없는 경보
    el.scrollIntoView?.({ block: 'nearest', behavior: 'smooth' }) // (jsdom 시험 환경에는 없다)
    focusedId.value = key
    clearTimeout(focusTimer)
    focusTimer = setTimeout(() => {
      focusedId.value = null
    }, FOCUS_MS)
  },
)
const isFocused = (id) => focusedId.value != null && focusedId.value === String(id)
onBeforeUnmount(() => clearTimeout(focusTimer))
const unackList = computed(() => sorted.value.filter(needsAck))
const unack = computed(() => unackList.value.length)
// 미확인 숫자는 가장 심각한 미확인 경보의 색(위험 빨강·주의 주황)을 따른다
const unackTone = computed(() =>
  levelTone(worstLevel(unackList.value, (a) => shownLevel(a, issues.value))),
)
const isBusy = (id) => props.busyIds.includes(id)
const stageOf = (a) => {
  if (a.state === 'CLEARED') return 'cleared'
  if (a.level === 'CRITICAL') return 'critical'
  if (a.level === 'WARNING') return 'warning'
  return 'info'
}
</script>

<template>
  <div class="ov-head">
    <span class="ov-title">{{ uiText('권고 · 경보') }}</span>
    <span v-if="unack" class="unack" :class="unackTone" data-test="unack"
      >{{ uiText('미확인') }} <span class="mono">{{ unack }}</span></span
    >
  </div>

  <div ref="scrollEl" class="ov-scroll">
    <div class="ov-sec-title">
      <span
        >AGV <span class="mono">{{ issues.length }}</span></span
      >
      <span class="ov-faint" style="font-weight: 400">{{ uiText('위험 → 주의 → 알림') }}</span>
    </div>
    <div v-if="!issues.length" class="ov-empty">{{ uiText('AGV 이상 없음') }}</div>
    <template v-for="row in issueRows" :key="row.key">
      <button
        v-if="row.items"
        type="button"
        class="grp"
        :class="{ 'is-critical-grp': row.severity === 'CRITICAL' }"
        :aria-expanded="!!open[row.key]"
        data-test="issue-group"
        @click="open[row.key] = !open[row.key]"
      >
        <span class="grp-arrow" aria-hidden="true">{{ open[row.key] ? '▾' : '▸' }}</span>
        <b>{{ row.label }}</b>
        <span v-if="row.unack" class="is-critical"
          >{{ uiText('미확인') }} <span class="mono">{{ row.unack }}</span></span
        >
        <span class="ov-faint grp-hint">{{ uiText(open[row.key] ? '접기' : '펼치기') }}</span>
      </button>
      <AgvIssueCard
        v-for="i in row.items ? (open[row.key] ? row.items : []) : [row.issue]"
        :key="i.key"
        :data-alert-id="issueFocusKey(i)"
        :class="{ 'is-focused': isFocused(issueFocusKey(i)) }"
        :issue="i"
        :can-ack="canAck"
        :busy="!!i.alert && isBusy(i.alert.id)"
        :ack-error="(i.alert && ackErrors[i.alert.id]) || ''"
        @ack="emit('ack', $event)"
        @locate="emit('locate', $event)"
      />
    </template>

    <div class="ov-sec-title sec-gap">
      <span
        >{{ uiText('라인') }} <span class="mono">{{ recs.length }}</span></span
      >
      <span class="ov-faint" style="font-weight: 400">{{
        uiText('설비 정지는 작업자 HMI에서')
      }}</span>
    </div>
    <div v-if="!recs.length" class="ov-empty">{{ uiText('지금 라인 경보 없음') }}</div>
    <template v-for="a in recs" :key="a.id">
      <LineStopRiskCard
        v-if="a.kind === 'LINE_STOP_RISK'"
        :data-alert-id="a.id"
        :class="{
          'is-focused': isFocused(a.id) || (causeOf[a.id] || []).some((s) => isFocused(s.alert.id)),
        }"
        :alert="a"
        :can-ack="canAck"
        :busy="isBusy(a.id)"
        :stalled="causeOf[a.id]"
        :busy-ids="busyIds"
        :ack-error="ackErrors[a.id] || ''"
        :ack-errors="ackErrors"
        @ack="emit('ack', $event)"
        @locate="emit('locate', $event)"
      />
      <InspectionIdleCard
        v-else
        :data-alert-id="a.id"
        :class="{ 'is-focused': isFocused(a.id) }"
        :alert="a"
        :can-ack="canAck"
        :busy="isBusy(a.id)"
        :ack-error="ackErrors[a.id] || ''"
        @ack="emit('ack', $event)"
        @select-vehicle="emit('select-vehicle', $event)"
      />
    </template>
    <!-- T3-101: 정지 위험 여유 추이(최근 30분)·원인별 건수(오늘). 경보가 없어도 보이고, 높이는 작게 고정 -->
    <LineMarginTrend />
    <LineStopCauseBars />

    <div class="ov-sec-title sec-gap">
      <span
        >{{ uiText('경보') }} <span class="mono">{{ others.length }}</span></span
      >
    </div>
    <div v-if="!others.length" class="ov-empty">{{ uiText('활성 경보 없음') }}</div>
    <template v-for="row in rows" :key="row.key">
      <!-- 같은 종류 3개 이상: 한 줄로 묶음 -->
      <button
        v-if="row.items"
        type="button"
        class="grp"
        :aria-expanded="!!open[row.kind]"
        data-test="alert-group"
        @click="open[row.kind] = !open[row.kind]"
      >
        <span class="grp-arrow" aria-hidden="true">{{ open[row.kind] ? '▾' : '▸' }}</span>
        <b>{{ row.label }}</b>
        <span v-if="row.unack" class="is-critical"
          >{{ uiText('미확인') }} <span class="mono">{{ row.unack }}</span></span
        >
        <span class="ov-faint grp-hint">{{ uiText(open[row.kind] ? '접기' : '펼치기') }}</span>
      </button>
      <template
        v-for="a in row.items ? (open[row.kind] ? row.items : []) : [row.alert]"
        :key="a.id"
      >
        <article
          class="rc"
          :class="[`st-${stageOf(a)}`, { 'is-acked': isAcked(a), 'is-focused': isFocused(a.id) }]"
          :data-alert-id="a.id"
          data-test="alert-row"
        >
          <header class="rc-head">
            <span
              class="ov-tag stage"
              :class="{
                'is-critical': a.level === 'CRITICAL',
                'is-warning': a.level === 'WARNING',
              }"
            >
              {{ label(LEVEL_LABEL, a.level) }}
            </span>
            <span class="rc-title">{{
              language === 'ko' && a.title ? a.title : kindLabel(a.kind)
            }}</span>
            <span class="mono ov-muted rc-ts">{{ hms(a.updatedAt ?? a.openedAt) }}</span>
          </header>
          <div class="rc-target ov-muted">
            {{ kindLabel(a.kind)
            }}<template v-if="a.targetLabel || a.target">
              · {{ a.targetLabel || a.target }}</template
            >
            ·
            {{ label(ALERT_STATE_LABEL, a.state) }}
          </div>
          <dl v-if="a.causes?.length || a.suggestions?.length" class="rc-list">
            <template v-if="a.causes?.length">
              <dt>{{ uiText('원인') }}</dt>
              <dd>
                {{ localizeAlertNotes(a.causes, a.causeNoteCodes, a.causeNoteParams).join(', ') }}
              </dd>
            </template>
            <template v-if="a.suggestions?.length">
              <dt>{{ uiText('할 일') }}</dt>
              <dd>
                {{
                  localizeAlertNotes(a.suggestions, a.actionNoteCodes, a.actionNoteParams).join(
                    ', ',
                  )
                }}
              </dd>
            </template>
          </dl>
          <AckRow
            :alert="a"
            :can-ack="canAck"
            :busy="isBusy(a.id)"
            :need="needsAck(a)"
            :error="ackErrors[a.id] || ''"
            @ack="emit('ack', a.id)"
          />
        </article>
      </template>
    </template>
  </div>
</template>

<style scoped>
.unack {
  margin-left: auto;
  font-size: var(--fs-sm);
  font-weight: 600;
}
.sec-gap {
  margin-top: 12px;
  border-top: 1px solid var(--line);
}
.grp {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  padding: 8px 12px;
  font: inherit;
  font-size: var(--fs-md);
  text-align: left;
  color: var(--text);
  background: var(--surface-2);
  border: 0;
  border-bottom: 1px solid var(--line);
  cursor: pointer;
}
.grp:hover {
  background: var(--surface-3);
}
.grp:focus-visible {
  outline: 2px solid var(--text);
  outline-offset: -2px;
}
.grp.is-critical-grp {
  border-left: 3px solid var(--critical);
}
.grp-arrow {
  width: 10px;
  color: var(--text-2);
}
.grp-hint {
  margin-left: auto;
  font-size: var(--fs-xs);
}
</style>
