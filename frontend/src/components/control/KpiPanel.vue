<script setup>
// 아래 서랍 "생산 현황" KPI 6개 (T3-67): 계획 달성 · 시간당 생산 · 직행률 · 재공 · 설비 가동률 · AGV 가동률.
// 순서는 결과 → 품질 → 흐름 → 자원. 숫자보다 모양으로 읽히게 (11/18 시안 확정):
//   계획 달성 = 진행 도넛 · 시간당 생산 = 반원 게이지 + 10분 막대 · 직행률 = 구성 도넛(한 번에/재작업) + 목표 눈금
//   재공 = 구역별 칸(칸 하나 = 차 한 대, BF는 칸 수만큼) · 설비·AGV = 상태 구성 도넛(+ AGV 목표 눈금)
// 색은 무채색, 주의(주황)·위험(빨강)에만 색. 목표는 기준정보 운영 기준에 있을 때만.
import { computed } from 'vue'
import { TONE_TEXT, kpiTargets } from './kpiTargets'
import KpiDonut from './KpiDonut.vue'
import KpiGauge from './KpiGauge.vue'

const props = defineProps({
  // summary.kpis() 결과
  kpi: { type: Object, required: true },
  settings: { type: Object, default: null }, // layout.SETTINGS
})
const v = (x) => (x == null ? '—' : x)
const pct = (x) => (x == null ? '—' : `${x}%`)
const t = computed(() => kpiTargets(props.kpi, props.settings))
const k = computed(() => props.kpi || {})

// 무채색 단계 + 상태 색
const C = {
  main: 'var(--text-2)',
  second: 'var(--line-strong)',
  third: 'var(--line)',
  rest: 'var(--surface-3)',
  warn: 'var(--warning)',
  crit: 'var(--critical)',
}

// 1. 계획 달성
const planParts = computed(() => {
  const { done, total } = t.value.plan
  if (done == null || !total) return []
  return [
    { value: Math.min(done, total), color: C.main },
    { value: Math.max(0, total - done), color: C.rest },
  ]
})

// 2. 시간당 생산: 게이지 끝 = (목표 × 1.5, 값) 중 큰 쪽을 10 단위로 올림
const gaugeMax = computed(() => {
  const target = props.settings?.targetUph
  const top = Math.max(Number.isFinite(target) ? target * 1.5 : 0, (k.value.uph ?? 0) * 1.1, 10)
  return Math.ceil(top / 10) * 10
})
const binMax = computed(() => Math.max(1, t.value.uph.binGoal || 0, ...(t.value.uph.bins || [])))
const BIN_LABELS = [60, 50, 40, 30, 20, 10]

// 3. 직행률
const fpyParts = computed(() => {
  const { ok, total } = t.value.fpy
  if (ok == null || !total) return []
  return [
    { value: ok, color: C.main },
    { value: total - ok, color: C.warn },
  ]
})

// 4. 재공: 구역별 칸
const wipRows = computed(() => {
  const p = k.value.wipParts
  if (!p) return []
  const cap = Number.isFinite(k.value.bufferCapacity) ? k.value.bufferCapacity : null
  const bfUsed = Number.isFinite(k.value.bufferUsed) ? k.value.bufferUsed : p.bf
  const rows = [
    { id: 'main', label: '메인', n: p.main },
    { id: 'bf', label: 'BF', n: bfUsed, cap, warn: cap != null && bfUsed >= cap },
    { id: 'cell', label: '셀', n: p.cell },
    { id: 'insp', label: '검사', n: p.insp },
  ]
  if (p.other) rows.push({ id: 'other', label: '운반', n: p.other })
  return rows
})
const MAX_CELLS = 8 // 칸이 이보다 많으면 숫자로 나머지 표시

// 5. 설비 상태 구성
const equipParts = computed(() => {
  const p = k.value.equipParts
  if (!p) return []
  return [
    { value: p.run, color: C.main },
    { value: p.idle, color: C.second },
    { value: p.stop, color: C.third },
    { value: p.down, color: C.crit },
  ]
})

// 6. AGV 상태 구성 (작업 중이 목표를 넘으면 주의 색)
const agvParts = computed(() => {
  const p = k.value.agvParts
  if (!p) return []
  return [
    { value: p.busy, color: t.value.agv.tone === 'warning' && !p.err ? C.warn : C.main },
    { value: p.idle, color: C.second },
    { value: p.charge, color: C.third },
    { value: p.err, color: C.crit },
  ]
})
const agvGoal = computed(() =>
  Number.isFinite(props.settings?.agvTargetUtil) ? props.settings.agvTargetUtil : null,
)
const fpyGoal = computed(() =>
  Number.isFinite(props.settings?.fpyTarget) ? props.settings.fpyTarget : null,
)
</script>

<template>
  <div class="ov-head">
    <span class="ov-title">생산 현황</span>
    <span class="ov-faint note">받은 값으로 계산 · 목표는 기준정보 운영 기준</span>
  </div>
  <div class="tiles">
    <!-- 1. 계획 달성: 진행 도넛 -->
    <section class="tile" data-test="kpi-done">
      <div class="head">
        <span class="ov-label">계획 달성 <span class="per">오늘</span></span>
      </div>
      <div class="viz">
        <KpiDonut
          :parts="planParts"
          :center="pct(t.plan.value)"
          :sub="t.plan.total ? `${v(t.plan.done)}/${t.plan.total}대` : ''"
          label="계획 달성"
        />
        <div class="legend">
          <span
            >완료 <b class="mono">{{ v(t.plan.done) }}</b></span
          >
          <span
            >계획 <b class="mono">{{ v(t.plan.total) }}</b></span
          >
          <span v-if="kpi.done != null && kpi.planTotal"
            >출고 전체 <b class="mono">{{ kpi.done }}</b></span
          >
        </div>
      </div>
      <div v-if="t.plan.target" class="goal ov-faint" data-test="goal-done">
        목표 {{ t.plan.target }}
      </div>
    </section>

    <!-- 2. 시간당 생산: 반원 게이지 + 10분 막대 -->
    <section class="tile" data-test="kpi-uph">
      <div class="head">
        <span class="ov-label">시간당 생산 <span class="per">최근 60분</span></span>
        <span
          v-if="t.uph.tone"
          class="tone"
          :class="{ 'is-warning': t.uph.tone === 'warning' }"
          data-test="tone-uph"
          >{{ TONE_TEXT[t.uph.tone] }}</span
        >
        <span v-else-if="t.uph.hold" class="tone" :title="t.uph.hold" data-test="hold-uph"
          >판단 보류</span
        >
      </div>
      <div class="viz col">
        <KpiGauge
          :value="t.uph.value"
          :target="settings?.targetUph ?? null"
          :max="gaugeMax"
          unit=" 대/h"
          :warn="t.uph.tone === 'warning'"
        />
        <div v-if="t.uph.bins" class="bins" data-test="uph-bins" aria-label="10분 단위 출고 대수">
          <span
            v-if="t.uph.binGoal"
            class="bin-goal"
            :style="{ bottom: `${(t.uph.binGoal / binMax) * 100}%` }"
            :title="`10분 목표 ${t.uph.binGoal.toFixed(1)}대`"
          />
          <span
            v-for="(n, i) in t.uph.bins"
            :key="i"
            class="bin"
            :title="`${BIN_LABELS[i]}분 전 ~ ${BIN_LABELS[i] - 10}분 전: ${n}대`"
          >
            <i :style="{ height: `${(n / binMax) * 100}%` }" />
          </span>
        </div>
      </div>
      <div v-if="t.uph.target" class="goal ov-faint" data-test="goal-uph">
        목표 {{ t.uph.target }}
      </div>
    </section>

    <!-- 3. 직행률: 구성 도넛 + 목표 눈금 -->
    <section class="tile" data-test="kpi-fpy">
      <div class="head">
        <span class="ov-label">직행률 <span class="per">오늘</span></span>
        <span
          v-if="t.fpy.tone"
          class="tone"
          :class="{ 'is-warning': t.fpy.tone === 'warning' }"
          data-test="tone-fpy"
          >{{ TONE_TEXT[t.fpy.tone] }}</span
        >
      </div>
      <div class="viz" :title="t.fpy.value == null ? '오늘 완료한 차량이 없어 계산 못 함' : ''">
        <KpiDonut :parts="fpyParts" :center="pct(t.fpy.value)" :goal="fpyGoal" label="직행률" />
        <div class="legend">
          <span
            ><i :style="{ background: C.main }" />한 번에
            <b class="mono">{{ v(t.fpy.ok) }}</b></span
          >
          <span
            ><i :style="{ background: C.warn }" />재작업
            <b class="mono">{{
              t.fpy.total == null || t.fpy.ok == null ? '—' : t.fpy.total - t.fpy.ok
            }}</b></span
          >
        </div>
      </div>
      <div v-if="t.fpy.target" class="goal ov-faint" data-test="goal-fpy">
        목표 {{ t.fpy.target }}
      </div>
    </section>

    <!-- 4. 재공: 구역별 칸 -->
    <section class="tile" data-test="kpi-wip">
      <div class="head">
        <span class="ov-label">재공 <span class="per">지금</span></span>
        <span
          v-if="t.wip.tone === 'warning'"
          class="tone is-warning"
          data-test="tone-wip"
          title="분기 버퍼가 가득 참"
          >{{ TONE_TEXT.warning }}</span
        >
      </div>
      <div class="viz">
        <div v-if="wipRows.length" class="wip" data-test="wip-rows">
          <div v-for="r in wipRows" :key="r.id" class="wip-row" :data-test="`wip-${r.id}`">
            <span class="wip-label">{{ r.label }}</span>
            <span class="cells">
              <i
                v-for="n in Math.min(Math.max(r.n, r.cap ?? 0), MAX_CELLS)"
                :key="n"
                :class="{ on: n <= r.n, warn: r.warn }"
              />
              <em v-if="Math.max(r.n, r.cap ?? 0) > MAX_CELLS" class="more"
                >+{{ Math.max(r.n, r.cap ?? 0) - MAX_CELLS }}</em
              >
            </span>
            <b class="mono" :class="{ 'is-warning': r.warn }">{{
              r.cap != null ? `${r.n}/${r.cap}` : r.n
            }}</b>
          </div>
        </div>
        <b v-else class="mono big">—</b>
      </div>
      <div class="sub" :class="t.wip.tone === 'warning' ? 'is-warning' : 'ov-muted'">
        라인 위 <b class="mono">{{ v(t.wip.value) }}</b
        >대<template v-if="t.wip.tone === 'warning'"> · BF 만차</template>
      </div>
    </section>

    <!-- 5. 설비 가동률: 상태 구성 도넛 -->
    <section class="tile" data-test="kpi-equip">
      <div class="head">
        <span class="ov-label"
          >설비 가동률 <span class="per">{{ t.equip.live ? '지금' : '누적' }}</span></span
        >
        <span
          v-if="t.equip.tone"
          class="tone"
          :class="{ 'is-warning': t.equip.tone === 'warning' }"
          data-test="tone-equip"
          >{{ TONE_TEXT[t.equip.tone] }}</span
        >
      </div>
      <div
        class="viz"
        :title="
          (t.equip.live
            ? '가운데: 서버 누적 가동률이 없어 지금 가동 중인 설비 비율'
            : '가운데: 서버가 켜진 뒤 누적 가동 시간 비율(평균)') + ' · 링: 지금 상태'
        "
      >
        <KpiDonut :parts="equipParts" :center="pct(t.equip.value)" label="설비 가동률" />
        <div class="legend">
          <span
            ><i :style="{ background: C.main }" />가동
            <b class="mono">{{ v(kpi.equipParts?.run) }}</b></span
          >
          <span
            ><i :style="{ background: C.second }" />대기
            <b class="mono">{{ v(kpi.equipParts?.idle) }}</b></span
          >
          <span
            ><i :style="{ background: C.third }" />정지
            <b class="mono">{{ v(kpi.equipParts?.stop) }}</b></span
          >
          <span :class="{ 'is-critical': kpi.equipDown }"
            ><i :style="{ background: C.crit }" />고장
            <b class="mono">{{ v(kpi.equipParts?.down) }}</b></span
          >
        </div>
      </div>
    </section>

    <!-- 6. AGV 가동률: 상태 구성 도넛 + 목표 눈금 -->
    <section class="tile" data-test="kpi-agv">
      <div class="head">
        <span class="ov-label">AGV 가동률 <span class="per">지금</span></span>
        <span
          v-if="t.agv.tone"
          class="tone"
          :class="{ 'is-warning': t.agv.tone === 'warning' }"
          data-test="tone-agv"
          >{{ TONE_TEXT[t.agv.tone] }}</span
        >
      </div>
      <div class="viz">
        <KpiDonut
          :parts="agvParts"
          :center="pct(t.agv.value)"
          :sub="kpi.agvTotal ? `${v(kpi.agvBusy)}/${kpi.agvTotal}대` : ''"
          :goal="agvGoal"
          label="AGV 가동률"
        />
        <div class="legend">
          <span
            ><i :style="{ background: agvParts[0]?.color || C.main }" />작업 중
            <b class="mono">{{ v(kpi.agvParts?.busy) }}</b></span
          >
          <span
            ><i :style="{ background: C.second }" />대기
            <b class="mono">{{ v(kpi.agvParts?.idle) }}</b></span
          >
          <span
            ><i :style="{ background: C.third }" />충전
            <b class="mono">{{ v(kpi.agvParts?.charge) }}</b></span
          >
          <span :class="{ 'is-critical': kpi.agvParts?.err }"
            ><i :style="{ background: C.crit }" />멈춤·끊김
            <b class="mono">{{ v(kpi.agvParts?.err) }}</b></span
          >
        </div>
      </div>
      <div v-if="t.agv.target" class="goal ov-faint" data-test="goal-agv">
        목표 {{ t.agv.target }}
      </div>
    </section>
  </div>
</template>

<style scoped>
.note {
  margin-left: auto;
  font-size: var(--fs-xs);
}
.tiles {
  display: grid;
  grid-template-columns: repeat(6, minmax(0, 1fr));
  flex: 1;
  min-height: 0;
  overflow-y: auto;
}
/* 좁은 화면: 3개씩 두 줄 (서랍 안에서 위아래로 넘김) */
@media (max-width: 1280px) {
  .tiles {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
  .tile:nth-child(4) {
    border-left: 0;
  }
  .tile:nth-child(n + 4) {
    border-top: 1px solid var(--line);
  }
}
.tile {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 10px 12px;
  border-left: 1px solid var(--line);
  min-width: 0;
}
.tile:first-child {
  border-left: 0;
}
.head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.per {
  margin-left: 4px;
  color: var(--text-3);
  font-size: var(--fs-xs);
  font-weight: 400;
}
.tone {
  font-size: var(--fs-sm);
  color: var(--text-2);
  white-space: nowrap;
}
.tone.is-warning {
  color: var(--warning);
  font-weight: 600;
}
.viz {
  display: flex;
  align-items: center;
  gap: 10px;
  min-height: 96px;
  min-width: 0;
}
.viz.col {
  flex-direction: column;
  align-items: center;
  gap: 6px;
}
.legend {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
  font-size: var(--fs-xs);
  color: var(--text-2);
}
.legend span {
  white-space: nowrap;
}
.legend i {
  display: inline-block;
  width: 8px;
  height: 8px;
  margin-right: 4px;
  border-radius: 2px;
}
.legend b {
  margin-left: 2px;
  color: var(--text);
  font-weight: 600;
}
.legend .is-critical,
.legend .is-critical b {
  color: var(--critical);
}
/* 시간당 생산 10분 막대 6개 */
.bins {
  position: relative;
  display: flex;
  align-items: flex-end;
  gap: 3px;
  width: 104px;
  height: 22px;
}
.bin {
  flex: 1;
  height: 100%;
  display: flex;
  align-items: flex-end;
  background: var(--surface-2);
}
.bin > i {
  display: block;
  width: 100%;
  background: var(--text-2);
}
.bin-goal {
  position: absolute;
  left: 0;
  right: 0;
  border-top: 1px dashed var(--text);
  pointer-events: none;
  z-index: 1;
}
/* 재공 구역별 칸 */
.wip {
  display: flex;
  flex-direction: column;
  gap: 5px;
  width: 100%;
}
.wip-row {
  display: grid;
  grid-template-columns: 30px 1fr auto;
  align-items: center;
  gap: 6px;
  font-size: var(--fs-xs);
  color: var(--text-2);
}
.cells {
  display: flex;
  align-items: center;
  gap: 3px;
  min-width: 0;
  overflow: hidden;
}
.cells i {
  flex: none;
  width: 12px;
  height: 12px;
  border-radius: 2px;
  border: 1.5px solid var(--line-strong);
}
.cells i.on {
  background: var(--text-2);
  border-color: var(--text-2);
}
.cells i.warn {
  border-color: var(--warning);
}
.cells i.on.warn {
  background: var(--warning);
}
.more {
  font-style: normal;
  color: var(--text-3);
}
.wip-row b {
  color: var(--text);
}
.wip-row b.is-warning {
  color: var(--warning);
}
.big {
  font-size: var(--fs-num);
}
.goal {
  font-size: var(--fs-sm);
}
.sub {
  font-size: var(--fs-sm);
}
.sub.is-warning {
  color: var(--warning);
}
</style>
