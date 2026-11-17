<script setup>
// 왼쪽 서랍 "차량 · 작업": 계획 진행률(B14) · 재공 차량(현재 공정, 재작업 표시) · AGV task(진행·대기)
// · AGV 현황(FleetList) · 설비 현황(EquipStatusList)
// 줄을 누르면 상세 카드(select). 계산은 summary.js.
import { computed, ref } from 'vue'
import {
  LEG_LABEL,
  SPEC_LABEL,
  TASK_STATUS_LABEL,
  TASK_TYPE_LABEL,
  label,
  mss,
  pct,
} from './format'
import {
  currentStep,
  fleetRows,
  fleetSummary,
  groupTasks,
  planProgress,
  reworkCount,
  wipVehicles,
} from './summary'
import FleetList from './FleetList.vue'
import EquipStatusList from './EquipStatusList.vue'

const props = defineProps({
  vehicles: { type: [Array, Object], default: () => [] },
  tasks: { type: [Array, Object], default: () => [] },
  plans: { type: Array, default: null }, // PlanItem[] | null(아직 못 받음)
  planError: { type: String, default: '' },
  agvs: { type: [Array, Object], default: () => [] },
  equipments: { type: [Array, Object], default: () => [] },
  layout: { type: Object, default: null },
})
const emit = defineEmits(['select'])

const tab = ref('vehicles')
const wip = computed(() =>
  wipVehicles(props.vehicles).map((v) => {
    const s = currentStep(v)
    const last = s?.attempts?.[s.attempts.length - 1]
    let phase = ''
    if (s && last)
      phase = last.endedAt != null ? '완료' : last.startedAt != null ? '작업 중' : '대기'
    return { v, step: s, phase, rework: reworkCount(v) }
  }),
)
const groups = computed(() => groupTasks(props.tasks))
const prog = computed(() => planProgress(props.plans))
const fleet = computed(() => fleetSummary(fleetRows(props.agvs, props.layout), props.layout))
</script>

<template>
  <div class="ov-head">
    <span class="ov-title">차량 · 작업</span>
    <div class="ov-seg" role="tablist">
      <button
        type="button"
        role="tab"
        :class="{ on: tab === 'vehicles' }"
        :aria-selected="tab === 'vehicles'"
        @click="tab = 'vehicles'"
      >
        재공 <span class="mono">{{ wip.length }}</span>
      </button>
      <button
        type="button"
        role="tab"
        :class="{ on: tab === 'tasks' }"
        :aria-selected="tab === 'tasks'"
        @click="tab = 'tasks'"
      >
        작업 <span class="mono">{{ groups.active.length + groups.waiting.length }}</span>
      </button>
      <button
        type="button"
        role="tab"
        :class="{ on: tab === 'agvs' }"
        :aria-selected="tab === 'agvs'"
        data-test="tab-agvs"
        @click="tab = 'agvs'"
      >
        AGV <span class="mono">{{ fleet.available }}/{{ fleet.total }}</span>
      </button>
      <button
        type="button"
        role="tab"
        :class="{ on: tab === 'equipments' }"
        :aria-selected="tab === 'equipments'"
        data-test="tab-equipments"
        @click="tab = 'equipments'"
      >
        설비
      </button>
    </div>
  </div>

  <div class="plan" data-test="plan-progress">
    <span class="ov-label">투입 계획</span>
    <template v-if="prog.total">
      <span class="ov-bar grow"><i :style="{ width: `${pct(prog.done, prog.total)}%` }" /></span>
      <!-- 서버가 계획 진행률을 보내지 않으면(null) '—' (docs/api/plans.md 1) -->
      <span class="mono">완료 {{ prog.done ?? '—' }}/{{ prog.total }}</span>
      <span class="mono ov-muted">투입 {{ prog.released ?? '—' }}</span>
    </template>
    <span v-else-if="planError" class="ov-muted grow">{{ planError }}</span>
    <span v-else-if="plans === null" class="ov-faint grow">불러오는 중</span>
    <span v-else class="ov-faint grow">발행된 계획 없음</span>
  </div>

  <div class="ov-scroll">
    <template v-if="tab === 'vehicles'">
      <div v-if="!wip.length" class="ov-empty">라인 위 차량 없음</div>
      <button
        v-for="r in wip"
        :key="r.v.bodyNo"
        type="button"
        class="row"
        data-test="wip-row"
        @click="emit('select', 'vehicle', r.v.bodyNo)"
      >
        <span class="mono body">{{ r.v.bodyNo }}</span>
        <span class="spec">{{ SPEC_LABEL[r.v.spec] || r.v.spec }}</span>
        <span class="step">
          <template v-if="r.step"
            ><b class="mono">{{ r.step.stepId }}</b> {{ r.step.label }}</template
          >
          <template v-else-if="r.v.currentZone"
            ><b class="mono">{{ r.v.currentZone }}</b></template
          >
          <span v-else class="ov-faint">—</span>
        </span>
        <span class="tail">
          <span v-if="r.rework || r.v.rework" class="ov-tag is-warning">{{
            r.rework ? `재작업 ${r.rework}회` : '재작업'
          }}</span>
          <span v-else-if="r.phase" class="ov-muted">{{ r.phase }}</span>
        </span>
      </button>
    </template>

    <FleetList
      v-else-if="tab === 'agvs'"
      :agvs="agvs"
      :layout="layout"
      @select="(k, id) => emit('select', k, id)"
    />
    <EquipStatusList
      v-else-if="tab === 'equipments'"
      :equipments="equipments"
      :vehicles="vehicles"
      :layout="layout"
      @select="(k, id) => emit('select', k, id)"
    />

    <template v-else>
      <div class="ov-sec-title">
        <span
          >진행 <span class="mono">{{ groups.active.length }}</span></span
        ><span class="ov-faint" style="font-weight: 400">ETA 짧은 순</span>
      </div>
      <div v-if="!groups.active.length" class="ov-empty">진행 중인 작업 없음</div>
      <button
        v-for="t in groups.active"
        :key="t.taskId"
        type="button"
        class="row task"
        data-test="task-active"
        @click="emit('select', 'agv', t.agvId)"
      >
        <span class="mono body">{{ t.taskId }}</span>
        <span class="spec">{{ label(TASK_TYPE_LABEL, t.type) }}</span>
        <span class="step"
          ><span class="mono">{{ t.fromStation || '—' }}</span> →
          <span class="mono">{{ t.toStation || '—' }}</span></span
        >
        <span class="tail">
          <span class="mono">{{ t.agvId }}</span>
          <span class="ov-muted"
            >{{ label(TASK_STATUS_LABEL, t.status)
            }}<template v-if="t.etaS != null">
              · <span class="mono">{{ mss(t.etaS) }}</span></template
            ></span
          >
          <span v-if="t.blockCause" class="cause" data-test="block-cause">{{ t.blockCause }}</span>
        </span>
      </button>

      <div class="ov-sec-title">
        <span
          >대기 <span class="mono">{{ groups.waiting.length }}</span></span
        ><span class="ov-faint" style="font-weight: 400">AGV 배정 전</span>
      </div>
      <div v-if="!groups.waiting.length" class="ov-empty">대기 작업 없음</div>
      <div
        v-for="t in groups.waiting"
        :key="t.taskId"
        class="row task static"
        data-test="task-waiting"
      >
        <span class="mono body">{{ t.taskId }}</span>
        <span class="spec">{{ label(TASK_TYPE_LABEL, t.type) }}</span>
        <span class="step"
          ><span class="mono">{{ t.fromStation || '—' }}</span> →
          <span class="mono">{{ t.toStation || '—' }}</span></span
        >
        <span class="tail" :class="{ 'is-warning': t.status === 'BLOCKED' }">
          <span>{{ label(TASK_STATUS_LABEL, t.status) }}</span>
          <span v-if="t.blockCause" class="cause" data-test="block-cause">{{ t.blockCause }}</span>
          <span v-else-if="t.leg" class="ov-faint">{{ LEG_LABEL[t.leg] }}</span>
        </span>
      </div>
    </template>
  </div>
</template>

<style scoped>
.cause {
  max-width: 140px;
  overflow: hidden;
  text-overflow: ellipsis;
  color: var(--warning);
}
.ov-head .ov-seg {
  margin-left: auto;
}
.plan {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  border-bottom: 1px solid var(--line);
  font-size: var(--fs-sm);
}
.grow {
  flex: 1;
}
.row {
  display: grid;
  grid-template-columns: 128px 44px 1fr auto;
  align-items: center;
  gap: 8px;
  width: 100%;
  min-height: 34px;
  padding: 4px 12px;
  border: 0;
  border-bottom: 1px solid var(--line);
  background: var(--surface);
  text-align: left;
  font-size: var(--fs-sm);
  cursor: pointer;
}
.row:hover {
  background: var(--surface-2);
}
.row.static {
  cursor: default;
}
.row.static:hover {
  background: var(--surface);
}
.row.task {
  grid-template-columns: 88px 56px 1fr auto;
}
.body {
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.spec {
  color: var(--text-2);
}
.step {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.tail {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 1px;
  white-space: nowrap;
}
</style>
