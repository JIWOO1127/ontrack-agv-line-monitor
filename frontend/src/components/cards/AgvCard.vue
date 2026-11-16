<script setup>
// AGV 카드 (B17): 운송물 · 목적지(task 도착 스테이션) · 배터리 · 대기 원인(errors) · 현재 task · 운전 모드 · 통신
import { computed } from 'vue'
import {
  AGV_KIND_LABEL,
  LOAD_TYPE_LABEL,
  TASK_STATUS_LABEL,
  TASK_TYPE_LABEL,
  hms,
  label,
  mss,
} from '../control/format'
import OvIcon from '../control/OvIcon.vue'
import { agvBusy } from '@/domain/plantItems'
import '../control/overlay.css'

const props = defineProps({
  agv: { type: Object, required: true },
  task: { type: Object, default: null }, // agv.taskId 의 Task (없으면 null)
})
const emit = defineEmits(['close', 'select'])

const BATTERY_LOW = 30 // 배터리 주의 표시 기준(%). 기준정보 운영 기준에 값이 생기면 그것을 쓴다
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
  return busy.value && n != null ? `남은 노드 ${n}` : ''
})
const bodyLoad = computed(() => (props.agv.loads || []).find((l) => l.loadType === 'BODY') || null)
</script>

<template>
  <aside class="ov-card ov-panel" :aria-label="`AGV ${agv.agvId} 상세`">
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
        aria-label="닫기"
        title="닫기 (Esc)"
        @click="emit('close')"
      >
        <OvIcon name="close" :size="14" />
      </button>
    </div>

    <dl class="ov-props scroll">
      <dt>상태</dt>
      <dd>
        <span data-test="busy">{{ busy ? '작업 중' : lost || none ? '—' : '대기' }}</span>
        <span v-if="remainText" class="ov-muted"> ({{ remainText }})</span>
        <span class="ov-muted"> · {{ agv.driving ? '주행 중' : '정지' }}</span>
        <span class="ov-muted"> · {{ agv.mode === 'MANUAL' ? '수동 (배차 제외)' : '자동' }}</span>
      </dd>

      <dt>대기 원인</dt>
      <dd data-test="errors">
        <template v-if="agv.errors?.length">
          <div v-for="(e, i) in agv.errors" :key="i" class="is-warning">
            <span class="mono">{{ e.code }}</span> {{ e.text }}
          </div>
        </template>
        <span v-else class="ov-muted">없음</span>
      </dd>

      <dt>운송물</dt>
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
        <span v-else class="ov-muted">공차</span>
      </dd>

      <dt>목적지</dt>
      <dd data-test="dest">
        <template v-if="task?.toStation">
          <span class="mono">{{ task.toStation }}</span>
          <span v-if="task.etaS != null" class="ov-muted">
            · 도착 예상 <span class="mono">{{ mss(task.etaS) }}</span></span
          >
        </template>
        <span v-else-if="currentTaskId" class="ov-muted">작업 정보 준비 중</span>
        <span v-else class="ov-muted">—</span>
      </dd>

      <dt>배터리</dt>
      <dd>
        <div v-if="battery != null" class="bat">
          <span class="ov-bar" :class="{ 'is-warning': battery <= BATTERY_LOW }"
            ><i :style="{ width: `${battery}%` }"
          /></span>
          <span class="mono" :class="{ 'is-warning': battery <= BATTERY_LOW }" data-test="battery"
            >{{ battery }}%</span
          >
        </div>
        <span v-else class="ov-muted">—</span>
      </dd>

      <dt>현재 task</dt>
      <dd data-test="task">
        <template v-if="currentTaskId">
          <span class="mono">{{ currentTaskId }}</span>
          <template v-if="task">
            · {{ label(TASK_TYPE_LABEL, task.type) }} · {{ label(TASK_STATUS_LABEL, task.status) }}
            <div class="ov-hint">
              <span class="mono">{{ task.fromStation || '—' }}</span> →
              <span class="mono">{{ task.toStation || '—' }}</span>
              <template v-if="task.bodyNo && !bodyLoad">
                · 차체 <span class="mono">{{ task.bodyNo }}</span></template
              >
            </div>
          </template>
          <div v-else class="ov-hint" data-test="task-pending">
            작업 정보 준비 중 · 서버가 작업 정보를 보내면 출발 → 도착이 표시됩니다
          </div>
        </template>
        <span v-else class="ov-muted"
          >없음<template v-if="agv.taskId">
            · 마지막 작업 <span class="mono">{{ agv.taskId }}</span></template
          ></span
        >
      </dd>

      <dt>위치</dt>
      <dd>
        <span class="mono">{{ agv.lastNodeId || '—' }}</span>
        <div class="ov-hint">
          x <span class="mono">{{ Number.isFinite(agv.x) ? agv.x.toFixed(1) : '—' }}</span> · y
          <span class="mono">{{ Number.isFinite(agv.y) ? agv.y.toFixed(1) : '—' }}</span> m
        </div>
      </dd>

      <dt>통신</dt>
      <dd data-test="comm">
        <span v-if="lost" class="is-critical"
          >통신 끊김 · 마지막 수신 <span class="mono">{{ hms(agv.updatedAt) }}</span></span
        >
        <span v-else-if="none" class="ov-muted">아직 받은 값 없음 (홈 스테이션에 표시)</span>
        <span v-else
          >정상
          <span class="ov-muted"
            >· <span class="mono">{{ hms(agv.updatedAt) }}</span></span
          ></span
        >
      </dd>
    </dl>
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
