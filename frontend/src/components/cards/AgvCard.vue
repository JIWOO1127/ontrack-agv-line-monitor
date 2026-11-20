<script setup>
import { uiText } from '../control/displayText'
// AGV 카드 (B17): 운송물 · 목적지(task 도착 스테이션) · 배터리 · 대기 원인(errors) · 현재 task · 운전 모드 · 통신
import { computed } from 'vue'
import {
  AGV_KIND_LABEL,
  ASSIGN_REASON_LABEL,
  LOAD_TYPE_LABEL,
  TASK_STATUS_LABEL,
  TASK_TYPE_LABEL,
  hms,
  label,
  mss,
  sinceText,
} from '../control/format'
import { stalledInfo } from '../control/summary'
import { useNow } from '../control/useNow'
import OvIcon from '../control/OvIcon.vue'
import { agvBusy } from '@/domain/plantItems'
import { BATTERY_LOW_DEFAULT } from '@/domain/master/adapter'
import '../control/overlay.css'

const props = defineProps({
  agv: { type: Object, required: true },
  task: { type: Object, default: null }, // agv.taskId 의 Task (없으면 null)
  batteryLow: { type: Number, default: BATTERY_LOW_DEFAULT }, // 배터리 주의 기준(%), agvBatteryLow(layout, id)
  stalled: { type: Object, default: null }, // 열린 AGV_STALLED 경보 (T3-76) → '진행 없음 N분째 · 위치' 줄
})
const emit = defineEmits(['close', 'select', 'camera'])

const now = useNow()
const stall = computed(() => (props.stalled ? stalledInfo(props.stalled, props.agv) : null))
const lost = computed(() => props.agv.comm === 'LOST')
const none = computed(() => props.agv.comm === 'NONE')
const battery = computed(() => {
  const b = props.agv.batteryPct
  return typeof b === 'number' && Number.isFinite(b)
    ? Math.max(0, Math.min(100, Math.round(b)))
    : null
})
const busy = computed(() => agvBusy(props.agv))
// 작업 중일 때만 작업 번호를 지금 작업으로 본다 (끝난 뒤에도 order_id가 남을 수 있음)
const currentTaskId = computed(() => (busy.value ? props.agv.taskId : null))
const remainText = computed(() => {
  const n = props.agv.remainingNodes
  return busy.value && n != null ? `${uiText('남은 노드')} ${n}` : ''
})
// 도착 예상: FMS는 eta_s를 배정 때 한 번만 계산한다(tracking.md) → 배정 시각 + eta_s 를 시각으로 보인다.
// 배정 시각이 없으면 남은 시간을 그대로(배정 때 값). 끝난 작업(0·null)은 숨긴다
// 내려놓는 중·끝난 작업은 이미 도착했으므로 숨긴다. 예상 시각이 지났는데 아직 가는 중이면 '지남'
const ARRIVED = new Set(['UNLOADING', 'COMPLETED', 'CANCELLED', 'FAILED'])
const eta = computed(() => {
  const t = props.task
  if (!t || !(t.etaS > 0) || ARRIVED.has(t.status)) return null
  const at = t.assignment?.assignedAt
  if (typeof at === 'number' && Number.isFinite(at)) {
    const when = at + t.etaS * 1000
    // 다시 계산 시점: task·AGV 값이 바뀔 때 (AGV state는 1초마다 옴)
    return { kind: 'at', text: hms(when), late: when < Date.now() }
  }
  return { kind: 'left', text: mss(t.etaS) }
})
const bodyLoad = computed(() => (props.agv.loads || []).find((l) => l.loadType === 'BODY') || null)
</script>

<template>
  <aside class="ov-card ov-panel" :aria-label="`AGV ${agv.agvId} ${uiText('상세')}`">
    <div class="ov-card-head">
      <i
        class="swatch"
        :class="agv.kind === 'BODY' ? 'body' : 'part'"
        :style="lost || none ? { background: 'var(--unknown)' } : null"
      />
      <span class="mono ov-card-id">{{ agv.agvId }}</span>
      <span class="ov-label">{{ label(AGV_KIND_LABEL, agv.kind) }}</span>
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

    <dl class="ov-props scroll">
      <template v-if="stall">
        <dt>{{ uiText('진행 없음') }}</dt>
        <dd class="is-warning" data-test="agv-stalled">
          <b class="mono">{{ sinceText(stall.since, now) || '—' }}</b
          ><template v-if="stall.node">
            · <span class="mono">{{ stall.node }}</span></template
          >
        </dd>
      </template>
      <dt>{{ uiText('상태') }}</dt>
      <dd>
        <span data-test="busy">{{
          busy ? uiText('작업 중') : lost || none ? '—' : uiText('대기')
        }}</span>
        <span v-if="remainText" class="ov-muted"> ({{ remainText }})</span>
        <span class="ov-muted"> · {{ agv.driving ? uiText('주행 중') : uiText('정지') }}</span>
      </dd>

      <dt>{{ uiText('운전 모드') }}</dt>
      <dd data-test="mode" :class="{ 'is-warning': agv.mode === 'MANUAL' }">
        {{ agv.mode === 'MANUAL' ? uiText('수동 (배차 제외)') : uiText('자동') }}
      </dd>

      <dt>{{ uiText('대기 원인') }}</dt>
      <dd data-test="errors">
        <template v-if="agv.errors?.length">
          <div v-for="(e, i) in agv.errors" :key="i" class="is-warning">
            <span class="mono">{{ e.code }}</span> {{ uiText(e.text) }}
          </div>
        </template>
        <span v-else class="ov-muted">{{ uiText('없음') }}</span>
      </dd>

      <dt>{{ uiText('운송물') }}</dt>
      <dd data-test="loads">
        <template v-if="agv.loads?.length">
          <div v-for="l in agv.loads" :key="l.loadId">
            {{ label(LOAD_TYPE_LABEL, l.loadType) }}
            <button
              v-if="l.loadType === 'BODY'"
              type="button"
              class="ov-link mono"
              @click="emit('select', 'vehicle', l.loadId)"
            >
              {{ l.loadId }}
            </button>
            <span v-else class="mono ov-muted">{{ l.loadId }}</span>
          </div>
        </template>
        <span v-else class="ov-muted">{{ uiText('공차') }}</span>
      </dd>

      <dt>{{ uiText('목적지') }}</dt>
      <dd data-test="dest">
        <template v-if="task?.toStation">
          <span class="mono">{{ task.toStation }}</span>
          <span v-if="eta" class="ov-muted" data-test="eta">
            · {{ uiText('도착 예상') }} <span class="mono">{{ eta.text }}</span
            ><template v-if="eta.kind === 'left'"> {{ uiText('남음(배정 때 계산)') }}</template
            ><b v-if="eta.late" class="is-warning" data-test="eta-late">
              {{ uiText('지남') }}</b
            ></span
          >
        </template>
        <span v-else-if="currentTaskId" class="ov-muted">{{ uiText('작업 정보 준비 중') }}</span>
        <span v-else class="ov-muted">—</span>
      </dd>

      <dt>{{ uiText('배터리') }}</dt>
      <dd>
        <div v-if="battery != null" class="bat">
          <span class="ov-bar" :class="{ 'is-warning': battery <= batteryLow }"
            ><i :style="{ width: `${battery}%` }"
          /></span>
          <span class="mono" :class="{ 'is-warning': battery <= batteryLow }" data-test="battery"
            >{{ battery }}%</span
          >
        </div>
        <span v-else class="ov-muted">—</span>
      </dd>

      <dt>{{ uiText('현재 task') }}</dt>
      <dd data-test="task">
        <template v-if="currentTaskId">
          <span class="mono">{{ currentTaskId }}</span>
          <template v-if="task">
            · {{ label(TASK_TYPE_LABEL, task.type) }} · {{ label(TASK_STATUS_LABEL, task.status) }}
            <div class="ov-hint">
              <span class="mono">{{ task.fromStation || '—' }}</span> →
              <span class="mono">{{ task.toStation || '—' }}</span>
              <template v-if="task.bodyNo && !bodyLoad">
                · {{ uiText('차체') }} <span class="mono">{{ task.bodyNo }}</span></template
              >
            </div>
            <div v-if="task.blockCause" class="ov-hint is-warning" data-test="task-block">
              {{ uiText('막힘') }} · {{ task.blockCause }}
            </div>
            <div v-if="task.assignment?.reason" class="ov-hint" data-test="task-assign">
              {{ uiText('배정') }} · {{ label(ASSIGN_REASON_LABEL, task.assignment.reason) }}
              <template v-if="task.assignment.prevAgvId">
                (<span class="mono">{{ task.assignment.prevAgvId }}</span> →
                {{ uiText('이 AGV') }})</template
              ><template v-if="task.assignment.detail"> · {{ task.assignment.detail }}</template>
            </div>
          </template>
          <div v-else class="ov-hint" data-test="task-pending">
            {{ uiText('작업 정보 준비 중 · 서버가 작업 정보를 보내면 출발 → 도착이 표시됩니다') }}
          </div>
        </template>
        <span v-else class="ov-muted"
          >{{ uiText('없음')
          }}<template v-if="agv.taskId">
            · {{ uiText('마지막 작업') }} <span class="mono">{{ agv.taskId }}</span></template
          ></span
        >
      </dd>

      <dt>{{ uiText('위치') }}</dt>
      <dd>
        <span class="mono">{{ agv.lastNodeId || '—' }}</span>
        <div class="ov-hint">
          x <span class="mono">{{ Number.isFinite(agv.x) ? agv.x.toFixed(1) : '—' }}</span> · y
          <span class="mono">{{ Number.isFinite(agv.y) ? agv.y.toFixed(1) : '—' }}</span> m
        </div>
      </dd>

      <dt>{{ uiText('통신') }}</dt>
      <dd data-test="comm">
        <span v-if="lost" class="is-critical"
          >{{ uiText('통신 끊김 · 마지막 수신') }}
          <span class="mono">{{ hms(agv.updatedAt) }}</span></span
        >
        <span v-else-if="none" class="ov-muted">{{
          uiText('아직 받은 값 없음 (홈 스테이션에 표시)')
        }}</span>
        <span v-else
          >{{ uiText('정상') }}
          <span class="ov-muted"
            >· <span class="mono">{{ hms(agv.updatedAt) }}</span></span
          ></span
        >
      </dd>
    </dl>
    <div class="ov-card-foot">
      <button
        type="button"
        class="ov-btn primary"
        data-test="act-follow"
        @click="emit('camera', 'follow')"
      >
        <OvIcon name="follow" :size="13" /> {{ uiText('따라가기') }}
      </button>
      <button
        type="button"
        class="ov-btn"
        data-test="act-overview"
        @click="emit('camera', 'overview')"
      >
        <OvIcon name="overview" :size="13" /> {{ uiText('전체 보기') }}
      </button>
    </div>
  </aside>
</template>

<style scoped>
.swatch {
  width: 14px;
  height: 14px;
  border-radius: 2px;
  flex: none;
}
.swatch.body {
  background: var(--agv-body);
}
.swatch.part {
  background: var(--agv-part);
}
.scroll {
  overflow-y: auto;
  min-height: 0;
}
.bat {
  display: grid;
  grid-template-columns: 1fr 40px;
  align-items: center;
  gap: 8px;
  text-align: right;
}
</style>
