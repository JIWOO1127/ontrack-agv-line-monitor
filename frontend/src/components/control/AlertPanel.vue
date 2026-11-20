<script setup>
import { localizeAlertNotes, uiText } from './displayText'
// 오른쪽 서랍 "권고 · 경보": 위는 정지 권고 2종(메인 라인·검사 라인), 아래는 그 밖의 경보.
// 미확인이 위(summary.sortAlerts). [확인]은 확인 권한(can('ack'))이 있을 때만 보인다.
import { computed } from 'vue'
import { useControlLocale } from '@/domain/controlLocale'
import { ALERT_KIND_LABEL, ALERT_STATE_LABEL, LEVEL_LABEL, hms, label } from './format'
import { RECOMMENDATION_KINDS, needsAck, sortAlerts } from './summary'
import LineStopRiskCard from './LineStopRiskCard.vue'
import InspectionIdleCard from './InspectionIdleCard.vue'
import AckRow from './AckRow.vue'
import './recommendation.css'

const props = defineProps({
  alerts: { type: [Array, Object], default: () => [] }, // Alert[] 또는 id → Alert
  canAck: { type: Boolean, default: false },
  busyIds: { type: Array, default: () => [] }, // 확인 요청을 보내는 중인 경보 id
})
const emit = defineEmits(['ack', 'select-vehicle'])
const { language } = useControlLocale()
const kindLabel = (kind) => label(ALERT_KIND_LABEL, kind)

const sorted = computed(() => sortAlerts(props.alerts))
const recs = computed(() => sorted.value.filter((a) => RECOMMENDATION_KINDS.includes(a.kind)))
const others = computed(() => sorted.value.filter((a) => !RECOMMENDATION_KINDS.includes(a.kind)))
const unack = computed(() => sorted.value.filter(needsAck).length)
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
    <span v-if="unack" class="is-critical unack"
      >{{ uiText('미확인') }} <span class="mono">{{ unack }}</span></span
    >
  </div>

  <div class="ov-scroll">
    <div class="ov-sec-title">
      <span
        >{{ uiText('정지 권고') }} <span class="mono">{{ recs.length }}</span></span
      >
      <span class="ov-faint" style="font-weight: 400">{{
        uiText('설비 정지는 작업자 HMI에서')
      }}</span>
    </div>
    <div v-if="!recs.length" class="ov-empty">{{ uiText('지금 권고 없음') }}</div>
    <template v-for="a in recs" :key="a.id">
      <LineStopRiskCard
        v-if="a.kind === 'LINE_STOP_RISK'"
        :alert="a"
        :can-ack="canAck"
        :busy="isBusy(a.id)"
        @ack="emit('ack', $event)"
      />
      <InspectionIdleCard
        v-else
        :alert="a"
        :can-ack="canAck"
        :busy="isBusy(a.id)"
        @ack="emit('ack', $event)"
        @select-vehicle="emit('select-vehicle', $event)"
      />
    </template>

    <div class="ov-sec-title sec-gap">
      <span
        >{{ uiText('경보') }} <span class="mono">{{ others.length }}</span></span
      >
    </div>
    <div v-if="!others.length" class="ov-empty">{{ uiText('활성 경보 없음') }}</div>
    <article
      v-for="a in others"
      :key="a.id"
      class="rc"
      :class="`st-${stageOf(a)}`"
      data-test="alert-row"
    >
      <header class="rc-head">
        <span
          class="ov-tag stage"
          :class="{ 'is-critical': a.level === 'CRITICAL', 'is-warning': a.level === 'WARNING' }"
        >
          {{ label(LEVEL_LABEL, a.level) }}
        </span>
        <span class="rc-title">{{
          language === 'ko' && a.title ? a.title : kindLabel(a.kind)
        }}</span>
        <span class="mono ov-muted rc-ts">{{ hms(a.updatedAt ?? a.openedAt) }}</span>
      </header>
      <div class="rc-target ov-muted">
        {{ kindLabel(a.kind) }}<template v-if="a.target"> · {{ a.target }}</template> ·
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
          <dt>{{ uiText('조치 제안') }}</dt>
          <dd>
            {{
              localizeAlertNotes(a.suggestions, a.actionNoteCodes, a.actionNoteParams).join(', ')
            }}
          </dd>
        </template>
      </dl>
      <AckRow
        :alert="a"
        :can-ack="canAck"
        :busy="isBusy(a.id)"
        :need="needsAck(a)"
        @ack="emit('ack', a.id)"
      />
    </article>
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
</style>
