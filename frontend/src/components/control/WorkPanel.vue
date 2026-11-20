<script setup>
import { uiText } from './displayText'
// 왼쪽 서랍 "작업 · 설비" (목업 FE-FLT-01): 계획 진행률(B14) · 작업(진행 중/대기/최근 완료) · 재공 차량
// · AGV 현황(FleetList) · 설비 현황(EquipStatusList)
// 줄을 누르면 상세 카드(select). 계산은 summary.js.
import { computed, ref } from 'vue'
import {
  EQUIP_STATE_LABEL,
  LEG_LABEL,
  SPEC_LABEL,
  TASK_STATUS_LABEL,
  TASK_TYPE_LABEL,
  label,
  pct,
  stateClass,
} from './format'
import {
  currentStep,
  fleetRows,
  fleetSummary,
  legProgress,
  planProgress,
  taskBoard,
  reworkCount,
  wipVehicles,
  zoneJobs,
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
  kitStocks: { type: Object, default: () => ({}) }, // 셀 키트 재고 { zoneId: KitStock }
  layout: { type: Object, default: null },
  stalled: { type: Object, default: () => ({}) }, // AGV ID → 진행 없음 경보 (T3-76): 그 작업 줄 주황
})
const emit = defineEmits(['select'])

const tab = ref('tasks')
const filter = ref('active') // 작업 탭: active 진행 중 · waiting 대기 · recent 최근 완료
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
const board = computed(() => taskBoard(props.tasks))
const shown = computed(() => board.value[filter.value] || [])
const FILTERS = [
  { id: 'active', label: '진행 중', empty: '진행 중인 작업 없음', test: 'task-active' },
  { id: 'waiting', label: '대기', empty: '대기 작업 없음', test: 'task-waiting' },
  { id: 'recent', label: '최근 완료', empty: '최근 30분 안에 끝난 작업 없음', test: 'task-recent' },
]
const zones = computed(() => zoneJobs(props.vehicles, props.equipments, props.layout))
const cur = computed(() => FILTERS.find((f) => f.id === filter.value))
// 스테이션 이름 (기준정보). 없으면 ID 그대로
const stationName = (id) => (id ? props.layout?.STATIONS?.[id]?.name || id : '—')
const shortBody = (no) => (no ? String(no).split('-').pop() : '')
const prog = computed(() => planProgress(props.plans))
const fleet = computed(() => fleetSummary(fleetRows(props.agvs, props.layout), props.layout))
</script>

<template>
  <div class="ov-head">
    <span class="ov-title">{{ uiText('작업 · 설비') }}</span>
    <div class="ov-seg" role="tablist">
      <button
        type="button"
        role="tab"
        :class="{ on: tab === 'tasks' }"
        :aria-selected="tab === 'tasks'"
        data-test="tab-tasks"
        @click="tab = 'tasks'"
      >
        {{ uiText('작업') }}
        <span class="mono">{{ board.active.length + board.waiting.length }}</span>
      </button>
      <button
        type="button"
        role="tab"
        :class="{ on: tab === 'vehicles' }"
        :aria-selected="tab === 'vehicles'"
        data-test="tab-vehicles"
        @click="tab = 'vehicles'"
      >
        {{ uiText('재공') }} <span class="mono">{{ wip.length }}</span>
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
        {{ uiText('설비') }}
      </button>
    </div>
  </div>

  <div class="plan" data-test="plan-progress">
    <span class="ov-label">{{ uiText('투입 계획') }}</span>
    <template v-if="prog.total">
      <span class="ov-bar grow"><i :style="{ width: `${pct(prog.done, prog.total)}%` }" /></span>
      <!-- 서버가 계획 진행률을 보내지 않으면(null) '—' (docs/api/plans.md 1) -->
      <span class="mono">{{ uiText('완료') }} {{ prog.done ?? '—' }}/{{ prog.total }}</span>
      <span class="mono ov-muted">{{ uiText('투입') }} {{ prog.released ?? '—' }}</span>
    </template>
    <span v-else-if="planError" class="ov-muted grow">{{ planError }}</span>
    <span v-else-if="plans === null" class="ov-faint grow">{{ uiText('불러오는 중') }}</span>
    <span v-else class="ov-faint grow">{{ uiText('발행된 계획 없음') }}</span>
  </div>

  <div class="ov-scroll">
    <template v-if="tab === 'vehicles'">
      <div v-if="!wip.length" class="ov-empty">{{ uiText('라인 위 차량 없음') }}</div>
      <button
        v-for="r in wip"
        :key="r.v.bodyNo"
        type="button"
        class="row"
        data-test="wip-row"
        @click="emit('select', 'vehicle', r.v.bodyNo)"
      >
        <span class="mono body">{{ r.v.bodyNo }}</span>
        <span class="spec">{{ label(SPEC_LABEL, r.v.spec) }}</span>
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
            r.rework ? `${uiText('재작업')} ${r.rework}${uiText('회')}` : uiText('재작업')
          }}</span>
          <span v-else-if="r.phase" class="ov-muted">{{ uiText(r.phase) }}</span>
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
      :kit-stocks="kitStocks"
      :layout="layout"
      @select="(k, id) => emit('select', k, id)"
    />

    <template v-else>
      <div class="tsum" data-test="task-summary">
        <span
          >{{ uiText('진행') }} <b class="mono">{{ board.active.length }}</b></span
        >
        <span
          >{{ uiText('대기') }} <b class="mono">{{ board.waiting.length }}</b></span
        >
        <span :class="{ 'is-warning': board.blocked }"
          >{{ uiText('막힘') }} <b class="mono">{{ board.blocked }}</b></span
        >
      </div>
      <div class="tfilter">
        <div class="ov-seg" role="group" :aria-label="uiText('작업 고르기')">
          <button
            v-for="f in FILTERS"
            :key="f.id"
            type="button"
            :class="{ on: filter === f.id }"
            :aria-pressed="filter === f.id"
            :data-test="'filter-' + f.id"
            @click="filter = f.id"
          >
            {{ uiText(f.label) }}
          </button>
        </div>
        <span class="ov-faint tfilter-hint">{{ uiText('배정·재배정은 FMS가 자동') }}</span>
      </div>
      <div v-if="!shown.length" class="ov-empty">{{ uiText(cur.empty) }}</div>
      <component
        :is="t.agvId ? 'button' : 'div'"
        v-for="t in shown"
        :key="t.taskId"
        :type="t.agvId ? 'button' : undefined"
        class="trow"
        :class="{
          static: !t.agvId,
          blocked: t.status === 'BLOCKED' || !!(t.agvId && stalled?.[t.agvId]),
        }"
        :data-test="cur.test"
        @click="t.agvId && emit('select', 'agv', t.agvId)"
      >
        <span class="l1">
          <b class="mono tid">{{ t.taskId }}</b>
          <span class="ov-tag">{{ label(TASK_TYPE_LABEL, t.type) }}</span>
          <span v-if="t.bodyNo" class="veh"
            ><i class="sw" /><span class="mono">{{ shortBody(t.bodyNo) }}</span>
            {{ t.spec ? label(SPEC_LABEL, t.spec) : '' }}</span
          >
          <span class="st" :class="{ 'is-warning': t.status === 'BLOCKED' }">{{
            label(TASK_STATUS_LABEL, t.status)
          }}</span>
        </span>
        <span class="l2">
          <span class="dest"
            >→ {{ stationName(t.toStation)
            }}<span v-if="t.leg" class="ov-faint"> · {{ uiText(LEG_LABEL[t.leg]) }}</span></span
          >
          <span class="mono ov-muted">{{ t.fromStation || '' }}</span>
          <span class="mono">{{ t.agvId || uiText('AGV 배정 전') }}</span>
          <span class="legbar" data-test="legbar"
            ><i
              v-for="k in legProgress(t.status).total"
              :key="k"
              :class="{ on: k <= legProgress(t.status).done }"
          /></span>
        </span>
        <span v-if="t.agvId && stalled?.[t.agvId]" class="cause" data-test="task-stalled"
          >AGV 진행 없음</span
        >
        <span v-if="t.blockCause" class="cause" data-test="block-cause">{{ t.blockCause }}</span>
      </component>

      <!-- 설비·라인 작업: 지금 차량이 들어와 있는 구역별 (진행 중 필터에서만) -->
      <template v-if="filter === 'active' && zones.length">
        <div class="ov-sec-title">
          <span
            >{{ uiText('설비·라인 작업') }} <span class="mono">{{ zones.length }}</span></span
          >
          <span class="ov-faint" style="font-weight: 400">{{ uiText('차량이 있는 구역') }}</span>
        </div>
        <div v-for="z in zones" :key="z.zoneId" class="zjob" data-test="zone-job">
          <button
            type="button"
            class="zj-head"
            data-test="zone-job-head"
            @click="emit('select', 'zone', z.zoneId)"
          >
            <b class="mono">{{ z.zoneId }}</b>
            <span class="ov-muted">{{ z.name }}</span>
            <span class="zj-eq">
              <span
                v-for="u in z.units"
                :key="u.id"
                class="mono zj-unit"
                :class="stateClass(u.state)"
                :title="u.name"
                data-test="zone-job-unit"
                >{{ u.id }} {{ label(EQUIP_STATE_LABEL, u.state) }}</span
              >
            </span>
          </button>
          <button
            v-for="c in z.vehicles"
            :key="c.bodyNo"
            type="button"
            class="zj-veh"
            data-test="zone-job-vehicle"
            @click="emit('select', 'vehicle', c.bodyNo)"
          >
            <span class="mono">{{ shortBody(c.bodyNo) }}</span>
            <span class="ov-muted">{{ label(SPEC_LABEL, c.spec) }}</span>
            <span class="ov-muted zj-step">{{ c.stepLabel }}</span>
            <span class="zj-phase">{{ uiText(c.phase) }}</span>
          </button>
        </div>
      </template>
    </template>
  </div>
</template>

<style scoped>
.zjob {
  border-bottom: 1px solid var(--line);
}
.zj-head,
.zj-veh {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  border: 0;
  background: var(--surface);
  text-align: left;
  font-size: var(--fs-sm);
  cursor: pointer;
}
.zj-head {
  flex-wrap: wrap;
  padding: 6px 12px 2px;
}
.zj-veh {
  padding: 2px 12px 2px 28px;
}
.zj-head:hover,
.zj-veh:hover {
  background: var(--surface-2);
}
.zj-eq {
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 2px 8px;
  margin-left: auto;
}
.zj-unit {
  white-space: nowrap;
}
.zj-step {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.zj-phase {
  margin-left: auto;
  color: var(--text-2);
}
.cause {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--warning);
  font-size: var(--fs-sm);
}
.tsum {
  display: flex;
  gap: 14px;
  padding: 8px 12px 4px;
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.tsum b {
  color: var(--text);
}
.tfilter {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 4px 12px 8px;
  border-bottom: 1px solid var(--line);
  font-size: var(--fs-sm);
}
/* 서랍이 좁아도 필터 글자는 줄바꿈하지 않는다(버튼 높이가 고정이라 두 줄이면 잘림). 줄어드는 건 오른쪽 안내 글 */
.tfilter .ov-seg {
  flex-shrink: 0;
}
.tfilter .ov-seg button {
  white-space: nowrap;
}
.tfilter-hint {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.trow {
  display: flex;
  flex-direction: column;
  gap: 3px;
  width: 100%;
  padding: 8px 12px;
  border: 0;
  border-bottom: 1px solid var(--line);
  background: var(--surface);
  text-align: left;
  font-size: var(--fs-sm);
  cursor: pointer;
}
.trow:hover {
  background: var(--surface-2);
}
.trow.static {
  cursor: default;
}
.trow.static:hover {
  background: var(--surface);
}
.trow.blocked {
  box-shadow: inset 2px 0 0 var(--warning);
}
.l1,
.l2 {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}
.tid {
  font-weight: 600;
}
.veh {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  color: var(--text-2);
  white-space: nowrap;
}
.sw {
  width: 9px;
  height: 9px;
  background: var(--agv-body);
  opacity: 0.6;
}
.st {
  margin-left: auto;
  color: var(--text-2);
  white-space: nowrap;
}
.dest {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.legbar {
  display: inline-flex;
  gap: 2px;
}
.legbar i {
  width: 9px;
  height: 4px;
  background: var(--line);
}
.legbar i.on {
  background: var(--text-2);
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
