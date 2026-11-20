<script setup>
import { uiText } from '../control/displayText'
// 차량 카드 (바디번호 = 작업지시서). 일반 사양 12단계, 샤시캡(CHASSIS)은 셀 단계가 없어 11단계.
// 단계마다 진입·시작·완료 시각과 판정. 같은 단계에 회차가 2개 이상이면 "재작업 N회"를 보이고,
// 누르면 회차별(1차 NG 사유 → 2차 OK)로 펼친다. (interface.md 3.5: NG 뒤 재작업은 같은 공정 START→END 다시)
import { computed, reactive } from 'vue'
import {
  SPEC_LABEL,
  TASK_STATUS_LABEL,
  VEHICLE_STATUS_LABEL,
  hms,
  label,
  mss,
  ngText,
  secBetween,
} from '../control/format'
import { reworkCount } from '../control/summary'
import OvIcon from '../control/OvIcon.vue'
import '../control/overlay.css'

const props = defineProps({
  vehicle: { type: Object, required: true },
  wait: { type: Object, default: null }, // 입구 대기 { zoneId, since } (domain/entryWait.js)
  tasks: { type: Object, default: () => ({}) }, // 차체 운반 줄 (task의 도착 구역 단계 앞에 끼움)
  stations: { type: Object, default: () => ({}) }, // layout.STATIONS
  canHistory: { type: Boolean, default: false }, // 이력 화면이 있을 때만 '이력에서 보기'
  cell: { type: Object, default: null }, // 이 사양의 셀 { id, name } (기준정보 사양 default_cell). 샤시캡은 null
})
const emit = defineEmits(['close', 'select', 'camera', 'history'])

const open = reactive({}) // 펼친 재작업 단계 seq → true

const rows = computed(() =>
  (props.vehicle.steps || []).map((s) => {
    const attempts = s.attempts || []
    const first = attempts[0] || null
    const last = attempts[attempts.length - 1] || null
    const arrivedAt = first?.arrivedAt ?? last?.startedAt ?? null
    const state =
      last?.endedAt != null ? 'done' : arrivedAt != null || last?.startedAt != null ? 'cur' : 'todo'
    return {
      s,
      attempts,
      last,
      arrivedAt,
      state,
      rework: Math.max(0, attempts.length - 1),
      work: secBetween(last?.startedAt, last?.endedAt),
    }
  }),
)
// 차체 운반 task → 도착 구역(스테이션 zone_id)별 목록. 그 구역 단계 앞에 "차체 AGV 이송" 줄로 끼운다 (목업 FE-VEH-01)
const transports = computed(() => {
  const out = {}
  for (const t of Object.values(props.tasks || {})) {
    if (!t || t.bodyNo !== props.vehicle.bodyNo) continue
    if (t.type && t.type !== 'BODY_TRANSFER') continue
    const z = props.stations?.[t.toStation]?.zoneId
    if (z) (out[z] ||= []).push(t)
  }
  for (const k of Object.keys(out))
    out[k].sort((a, b) => (a.leg ?? 0) - (b.leg ?? 0) || (a.updatedAt ?? 0) - (b.updatedAt ?? 0))
  return out
})
const total = computed(() => rows.value.length)
const doneCount = computed(() => rows.value.filter((r) => r.state === 'done').length)
const reworks = computed(() => reworkCount(props.vehicle))
const isDone = computed(() => props.vehicle.status === 'DONE')
const isChassis = computed(() => props.vehicle.spec === 'CHASSIS')

function toggle(seq) {
  open[seq] = !open[seq]
}
</script>

<template>
  <aside
    class="ov-card ov-panel"
    :aria-label="`${uiText('차량')} ${vehicle.bodyNo} ${uiText('작업지시서')}`"
  >
    <div class="ov-card-head">
      <div class="title">
        <span class="mono ov-card-id">{{ vehicle.bodyNo }}</span>
        <div class="tags">
          <span class="ov-tag">{{ label(SPEC_LABEL, vehicle.spec) }}</span>
          <span class="ov-tag" :class="{ dark: !isDone }">{{
            label(VEHICLE_STATUS_LABEL, vehicle.status)
          }}</span>
          <span
            v-if="wait"
            class="ov-tag is-warning"
            data-test="entry-wait"
            :title="`${uiText('운반은 끝났는데')} ${wait.zoneId} ${uiText('진입(ARRIVE)이 아직 없음')}`"
          >
            {{ wait.zoneId }} {{ uiText('입구 대기')
            }}<template v-if="wait.since != null">
              · {{ hms(wait.since) }}{{ uiText('부터') }}</template
            >
          </span>
          <span v-if="reworks || vehicle.rework" class="ov-tag is-warning" data-test="rework-tag">
            {{ reworks ? `${uiText('재작업')} ${reworks}${uiText('회')}` : uiText('재작업') }}
          </span>
        </div>
      </div>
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
        <dt>{{ uiText('현재 위치') }}</dt>
        <dd>
          <template v-if="isDone"
            >{{ uiText('출고 완료') }}
            <span class="mono ov-muted">{{ hms(vehicle.finishedAt) }}</span></template
          >
          <button
            v-else-if="vehicle.currentZone"
            type="button"
            class="ov-link mono"
            @click="emit('select', 'zone', vehicle.currentZone)"
          >
            {{ vehicle.currentZone }}
          </button>
          <span v-else class="ov-muted">—</span>
        </dd>
        <dt>{{ uiText('셀') }}</dt>
        <dd data-test="cell">
          <button
            v-if="cell"
            type="button"
            class="ov-link"
            @click="emit('select', 'zone', cell.id)"
          >
            <span class="mono">{{ cell.id }}</span> {{ cell.name }}
          </button>
          <span v-else class="ov-muted">{{
            isChassis ? uiText('— (샤시캡은 셀 없음)') : '—'
          }}</span>
        </dd>
        <dt>{{ uiText('진행') }}</dt>
        <dd>
          <div class="prog">
            <span class="ov-bar"
              ><i :style="{ width: `${total ? (doneCount / total) * 100 : 0}%` }"
            /></span>
            <span class="mono" data-test="progress">{{ doneCount }}/{{ total }}</span>
          </div>
        </dd>
        <dt>{{ uiText('투입') }}</dt>
        <dd>
          <span class="mono">{{ hms(vehicle.createdAt) }}</span>
        </dd>
        <dt>{{ uiText('투입 계획') }}</dt>
        <dd>
          <template v-if="vehicle.planId">
            <span class="mono">{{ vehicle.planId }}</span>
            <span class="ov-muted">
              · {{ uiText('순번') }} <span class="mono">{{ vehicle.planSeq ?? '—' }}</span></span
            >
          </template>
          <span v-else class="ov-muted">{{ uiText('— (계획 없이 투입)') }}</span>
        </dd>
      </dl>

      <div class="ov-sec-title">
        <span data-test="step-count"
          >{{ uiText('작업지시서') }} {{ total }}{{ uiText('단계') }}</span
        >
        <span class="ov-faint" style="font-weight: 400">{{
          isChassis ? uiText('샤시캡은 셀 단계 없음') : uiText('진입 → 완료 · 작업 시간')
        }}</span>
      </div>
      <div v-if="!total" class="ov-empty">{{ uiText('단계 정보 없음') }}</div>
      <ol class="tl">
        <template v-for="r in rows" :key="r.s.seq">
          <li
            v-for="t in transports[r.s.stepId] || []"
            :key="`t-${t.taskId}`"
            class="leg"
            :class="{ cur: t.status !== 'COMPLETED' }"
            data-test="leg"
          >
            <span class="mark" aria-hidden="true" />
            <div class="st-main">
              <div class="l1">
                <span class="lbl">{{ uiText('차체 AGV 이송 →') }} {{ r.s.stepId }}</span>
                <button
                  v-if="t.agvId"
                  type="button"
                  class="ov-link mono"
                  @click="emit('select', 'agv', t.agvId)"
                >
                  {{ t.agvId }}
                </button>
              </div>
              <div class="l2 mono">
                <span>{{ t.taskId }}</span>
                <span>{{ label(TASK_STATUS_LABEL, t.status) }} · {{ hms(t.updatedAt) }}</span>
              </div>
            </div>
          </li>
          <li :class="['step', r.state]" data-test="step">
            <span class="mark" aria-hidden="true"
              ><OvIcon v-if="r.state === 'done'" name="check" :size="12"
            /></span>
            <div class="st-main">
              <div class="l1">
                <span class="mono zone">{{ r.s.stepId }}</span>
                <span class="lbl">{{ r.s.label }}</span>
                <button
                  v-if="r.rework"
                  type="button"
                  class="ov-tag is-warning rw-btn"
                  data-test="rework-toggle"
                  :aria-expanded="!!open[r.s.seq]"
                  @click="toggle(r.s.seq)"
                >
                  {{ uiText('재작업') }} {{ r.rework }}{{ uiText('회') }}
                </button>
                <span
                  v-if="r.last?.result"
                  class="ov-tag"
                  :class="{ 'is-critical': r.last.result === 'NG' }"
                  >{{ r.last.result }}</span
                >
                <span v-else-if="r.state === 'cur'" class="ov-tag dark">{{
                  r.last?.startedAt != null ? uiText('작업 중') : uiText('대기')
                }}</span>
              </div>
              <div v-if="r.state !== 'todo'" class="l2 mono">
                <span
                  >{{ hms(r.arrivedAt)
                  }}<template v-if="r.last?.endedAt != null">
                    → {{ hms(r.last.endedAt) }}</template
                  ></span
                >
                <span v-if="r.work != null">{{ uiText('작업') }} {{ mss(r.work) }}</span>
              </div>
              <ol v-if="r.rework && open[r.s.seq]" class="rounds" data-test="rounds">
                <li v-for="a in r.attempts" :key="a.round" data-test="round">
                  <b class="mono">{{ a.round }}{{ uiText('차') }}</b>
                  <span
                    v-if="a.result"
                    class="ov-tag"
                    :class="{ 'is-critical': a.result === 'NG' }"
                    >{{ a.result }}</span
                  >
                  <span v-else class="ov-tag dark">{{ uiText('진행') }}</span>
                  <span v-if="a.ngCode" class="is-critical">{{ ngText(a.ngCode) }}</span>
                  <span class="mono ov-muted rd-time">
                    {{ hms(a.startedAt ?? a.arrivedAt)
                    }}<template v-if="a.endedAt != null"> → {{ hms(a.endedAt) }}</template>
                  </span>
                </li>
              </ol>
            </div>
          </li>
        </template>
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
      <button
        v-if="canHistory"
        type="button"
        class="ov-btn"
        data-test="act-history"
        @click="emit('history', vehicle.bodyNo)"
      >
        <OvIcon name="history" :size="13" /> {{ uiText('이력에서 보기') }}
      </button>
    </div>
  </aside>
</template>

<style scoped>
.title {
  display: flex;
  flex-direction: column;
  gap: 3px;
  min-width: 0;
}
.tags {
  display: flex;
  gap: 4px;
}
.scroll {
  overflow-y: auto;
  min-height: 0;
  flex: 1;
}
.prog {
  display: grid;
  grid-template-columns: 1fr 44px;
  align-items: center;
  gap: 8px;
  text-align: right;
}
.tl {
  list-style: none;
  margin: 0;
  padding: 4px 0 6px;
}
.tl > li {
  position: relative;
  display: grid;
  grid-template-columns: 24px 1fr;
  padding: 4px 12px 4px 0;
}
.tl > li::before {
  content: '';
  position: absolute;
  left: 17px;
  top: 0;
  bottom: 0;
  width: 1px;
  background: var(--line);
}
.mark {
  position: relative;
  z-index: 1;
  justify-self: end;
  margin-top: 3px;
  width: 12px;
  height: 12px;
  border: 1px solid var(--line-strong);
  background: var(--surface);
  color: var(--text-2);
  display: flex;
  align-items: center;
  justify-content: center;
}
.leg .mark {
  width: 8px;
  height: 8px;
  margin-top: 5px;
  margin-right: 2px;
  border-radius: 50%;
}
.leg.cur .mark {
  border-color: var(--agv-body);
  background: var(--agv-body);
}
.leg .lbl {
  color: var(--text-2);
  font-size: var(--fs-sm);
}
.step.done .mark {
  border-color: var(--text-2);
}
.step.cur .mark {
  border-color: var(--text);
  background: var(--text);
}
.st-main {
  padding-left: 10px;
  min-width: 0;
}
.step.cur .st-main {
  background: var(--surface-3);
  margin-left: 4px;
  padding: 3px 6px 4px;
  border-radius: 2px;
}
.l1 {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}
.zone {
  flex: none;
  width: 30px;
  font-weight: 600;
  font-size: var(--fs-sm);
}
.lbl {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: var(--fs-sm);
}
.step.todo .zone,
.step.todo .lbl {
  color: var(--text-3);
}
.l2 {
  display: flex;
  gap: 10px;
  margin-top: 1px;
  padding-left: 36px;
  font-size: var(--fs-xs);
  color: var(--text-2);
}
.rw-btn {
  background: var(--surface);
  cursor: pointer;
  font-family: inherit;
}
.rounds {
  list-style: none;
  margin: 4px 0 2px 36px;
  padding: 4px 6px;
  border-left: 2px solid var(--warning);
  background: var(--warning-bg);
  font-size: var(--fs-xs);
}
.rounds li {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  padding: 2px 0;
}
.rd-time {
  margin-left: auto;
}
</style>
