<script setup>
import { uiText } from '../control/displayText'
// 설비 카드 (B16): 상태 · 알람 · 지금 처리 중인 차량 · 실물/가상 · 최근 이벤트 20개
import { computed } from 'vue'
import { EQUIP_STATE_LABEL, hms, label, stateClass } from '../control/format'
import OvIcon from '../control/OvIcon.vue'
import '../control/overlay.css'

const props = defineProps({
  equipment: { type: Object, required: true },
})
const emit = defineEmits(['close', 'select', 'camera'])

const SOURCE_LABEL = { REAL: '실물', VIRTUAL: '가상' }
// 가짜 발생기는 이벤트 종류를, 서버(recent_events)는 바뀐 상태(to)를 type에 담는다
const EVENT_LABEL = {
  RUN: '가동',
  IDLE: '대기',
  STOP: '정지',
  DOWN: '고장',
  COMM_LOST: '통신 끊김',
  JUDGMENT: '판정',
  FAULT: '고장',
  RECOVER: '복구',
  KIT_CONSUMED: '키트 사용',
  STATE: '상태',
}
const FAULT_EVENTS = new Set(['FAULT', 'DOWN'])
// 상태 글자: 모르는 상태는 통신 끊김·받은 적 없음·자체 통신 감시 제외로 나눠 보인다
const stateText = computed(() => {
  const e = props.equipment
  if (e.state === 'UNKNOWN' && e.comm === 'LOST') return uiText('통신 끊김')
  if (e.state === 'UNKNOWN' && e.comm === 'NOT_MONITORED') return uiText('통신 감시 제외')
  if (e.state === 'UNKNOWN' && e.comm === 'NONE') return uiText('받은 적 없음')
  return label(EQUIP_STATE_LABEL, e.state)
})
// 현재 값(T3-47): 항목 이름 그대로. null은 그 태그를 못 읽은 것("값 모름")
const valueRows = computed(() =>
  Object.entries(props.equipment.values || {}).map(([k, v]) => [
    k,
    v == null ? uiText('값 모름') : String(v),
    v == null,
  ]),
)
// 최근 이벤트: 최신이 위, 20개까지
const events = computed(() =>
  (props.equipment.recentEvents || [])
    .slice()
    .sort((a, b) => (b.ts ?? 0) - (a.ts ?? 0))
    .slice(0, 20),
)
</script>

<template>
  <aside
    class="ov-card ov-panel"
    :aria-label="`${uiText('설비')} ${equipment.equipId} ${uiText('상세')}`"
  >
    <div class="ov-card-head">
      <div class="title">
        <span class="mono ov-card-id">{{ equipment.equipId }}</span>
        <span class="ov-label"
          >{{ uiText('구역') }} <span class="mono">{{ equipment.zoneId || '—' }}</span></span
        >
      </div>
      <span class="ov-tag" data-test="source">{{ label(SOURCE_LABEL, equipment.source) }}</span>
      <button
        type="button"
        class="ov-btn icon ov-close"
        :aria-label="uiText('닫기')"
        :title="uiText('닫기 (Esc)')"
        @click="emit('close')"
      >
        <OvIcon name="close" :size="14" />
      </button>
    </div>

    <div class="scroll">
      <dl class="ov-props">
        <dt>{{ uiText('상태') }}</dt>
        <dd>
          <b :class="stateClass(equipment.state)" data-test="state">{{ stateText }}</b>
          <span v-if="equipment.comm !== 'NOT_MONITORED'" class="ov-muted">
            · <span class="mono">{{ hms(equipment.updatedAt) }}</span> {{ uiText('갱신') }}</span
          >
        </dd>
        <template v-if="equipment.alarm">
          <dt>{{ uiText('알람') }}</dt>
          <dd class="is-critical">
            <span class="mono">{{ equipment.alarm.code }}</span> {{ equipment.alarm.text }}
          </dd>
        </template>
        <dt>{{ uiText('현재 차량') }}</dt>
        <dd>
          <button
            v-if="equipment.bodyNo"
            type="button"
            class="ov-link mono"
            @click="emit('select', 'vehicle', equipment.bodyNo)"
          >
            {{ equipment.bodyNo }}
          </button>
          <span v-else class="ov-muted">{{ uiText('없음') }}</span>
        </dd>
        <dt>{{ uiText('신호') }}</dt>
        <dd>
          {{
            equipment.source === 'REAL'
              ? uiText('실물 설비 (PLC·인버터)')
              : equipment.source === 'VIRTUAL'
                ? uiText('가상 설비 (시뮬레이터)')
                : '—'
          }}
        </dd>
      </dl>

      <div class="ov-sec-title">
        <span>{{ uiText('현재 값') }}</span>
        <span v-if="equipment.valuesTs" class="ov-faint mono" style="font-weight: 400">{{
          hms(equipment.valuesTs)
        }}</span>
      </div>
      <div v-if="!valueRows.length" class="ov-empty" data-test="values-empty">
        {{ uiText('수신 대기 (설비 값을 받은 적 없음)') }}
      </div>
      <div v-else class="vals">
        <div v-for="[k, v, unknown] in valueRows" :key="k" class="val" data-test="value">
          <span class="mono ov-muted">{{ k }}</span>
          <span class="mono" :class="{ 'ov-faint': unknown }">{{ v }}</span>
        </div>
      </div>

      <div class="ov-sec-title">
        <span
          >{{ uiText('최근 이벤트') }} <span class="mono">{{ events.length }}</span></span
        >
        <span class="ov-faint" style="font-weight: 400">{{ uiText('최근 20개') }}</span>
      </div>
      <div v-if="!events.length" class="ov-empty">{{ uiText('이벤트 없음') }}</div>
      <ol v-else class="ev">
        <li v-for="(e, i) in events" :key="`${e.ts}-${i}`" data-test="event">
          <span class="mono ov-muted">{{ hms(e.ts) }}</span>
          <span class="ev-type" :class="{ 'is-critical': FAULT_EVENTS.has(e.type) }">{{
            label(EVENT_LABEL, e.type)
          }}</span>
          <span class="ev-detail">{{ e.detail }}</span>
        </li>
      </ol>
    </div>
    <div class="ov-card-foot">
      <button
        type="button"
        class="ov-btn primary"
        data-test="act-focus"
        @click="emit('camera', 'focus')"
      >
        <OvIcon name="focus" :size="13" /> {{ uiText('3D에서 보기') }}
      </button>
    </div>
  </aside>
</template>

<style scoped>
.val {
  display: flex;
  justify-content: space-between;
  gap: 8px;
  padding: 3px 12px;
  font-size: var(--fs-sm);
  border-bottom: 1px solid var(--line);
}
.title {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
  flex: 1;
}
.scroll {
  overflow-y: auto;
  min-height: 0;
  flex: 1;
}
.ev {
  list-style: none;
  margin: 0;
  padding: 0;
}
.ev li {
  display: grid;
  grid-template-columns: 64px 64px 1fr;
  gap: 6px;
  padding: 5px 12px;
  border-bottom: 1px solid var(--line);
  font-size: var(--fs-sm);
}
.ev-type {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.ev-detail {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
</style>
