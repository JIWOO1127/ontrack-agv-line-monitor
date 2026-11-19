<script setup>
// 아래 서랍 "생산 현황": 지금 받은 값으로 계산할 수 있는 것만 보인다. 없으면 '—'.
// 가동률은 누적 시간이 아니라 "지금 가동 중인 설비 비율"이다 (누적 가동률은 서버 집계가 생기면 바꾼다).
// 카드마다 목표(기준정보 운영 기준에 있을 때만)와 정상/주의 (목업 06)
import { computed } from 'vue'
import { TONE_TEXT, kpiTargets } from './kpiTargets'

const props = defineProps({
  // summary.kpis() 결과
  kpi: { type: Object, required: true },
  settings: { type: Object, default: null }, // layout.SETTINGS
})
const v = (x) => (x == null ? '—' : x)
const t = computed(() => kpiTargets(props.kpi, props.settings))
</script>

<template>
  <div class="ov-head">
    <span class="ov-title">생산 현황</span>
    <span class="ov-faint note">지금 받은 값으로 계산</span>
  </div>
  <div class="tiles">
    <section class="tile" data-test="kpi-done">
      <div class="head">
        <span class="ov-label">완료 대수 / 계획</span>
        <span
          v-if="t.done.tone"
          class="tone"
          :class="{ 'is-warning': t.done.tone === 'warning' }"
          data-test="tone-done"
          >{{ TONE_TEXT[t.done.tone] }}</span
        >
      </div>
      <div class="num">
        <!-- 계획 진행률(done)을 서버가 안 보내면 출고 대수로 보인다 (docs/api/plans.md 1) -->
        <b class="mono">{{ v(kpi.planTotal && kpi.planDone != null ? kpi.planDone : kpi.done) }}</b>
        <span class="mono ov-muted"> / {{ v(kpi.planTotal) }}</span>
      </div>
      <div class="sub ov-muted">
        출고 전체 <span class="mono">{{ v(kpi.done) }}</span
        >대 (계획 밖 포함)
      </div>
      <div v-if="t.done.target" class="goal ov-faint" data-test="goal-done">
        목표 {{ t.done.target }}
      </div>
    </section>
    <section class="tile" data-test="kpi-wip">
      <div class="head">
        <span class="ov-label">재공 (라인 위 차량)</span>
        <span
          v-if="t.wip.tone"
          class="tone"
          :class="{ 'is-warning': t.wip.tone === 'warning' }"
          data-test="tone-wip"
          >{{ TONE_TEXT[t.wip.tone] }}</span
        >
      </div>
      <div class="num">
        <b class="mono">{{ v(kpi.wip) }}</b
        ><span class="ov-muted"> 대</span>
      </div>
    </section>
    <section class="tile" data-test="kpi-equip">
      <div class="head">
        <span class="ov-label">설비 가동 중</span>
        <span
          v-if="t.equip.tone"
          class="tone"
          :class="{ 'is-warning': t.equip.tone === 'warning' }"
          data-test="tone-equip"
          >{{ TONE_TEXT[t.equip.tone] }}</span
        >
      </div>
      <div class="num">
        <b class="mono">{{ kpi.equipRunPct == null ? '—' : `${kpi.equipRunPct}%` }}</b>
        <span class="mono ov-muted"> {{ v(kpi.equipRunning) }}/{{ v(kpi.equipKnown) }}</span>
      </div>
      <div class="sub" :class="kpi.equipDown ? 'is-critical' : 'ov-muted'">
        고장 <span class="mono">{{ v(kpi.equipDown) }}</span>
      </div>
    </section>
    <section class="tile" data-test="kpi-agv">
      <div class="head">
        <span class="ov-label">AGV 작업 중</span>
        <span
          v-if="t.agv.tone"
          class="tone"
          :class="{ 'is-warning': t.agv.tone === 'warning' }"
          data-test="tone-agv"
          >{{ TONE_TEXT[t.agv.tone] }}</span
        >
      </div>
      <div class="num">
        <b class="mono">{{ v(kpi.agvBusy) }}</b>
        <span class="mono ov-muted"> / {{ v(kpi.agvTotal) }}</span>
      </div>
      <div class="sub" :class="kpi.agvLost ? 'is-critical' : 'ov-muted'">
        통신 끊김 <span class="mono">{{ v(kpi.agvLost) }}</span>
        <template v-if="t.agv.util != null">
          · 가동률 <span class="mono">{{ t.agv.util }}%</span></template
        >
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
  grid-template-columns: repeat(4, minmax(0, 1fr));
  flex: 1;
  min-height: 0;
}
.tile {
  padding: 14px 16px;
  border-left: 1px solid var(--line);
}
.tile:first-child {
  border-left: 0;
}
.num {
  margin-top: 6px;
}
.num b {
  font-size: var(--fs-num);
  font-weight: 600;
}
.head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.tone {
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.tone.is-warning {
  color: var(--warning);
  font-weight: 600;
}
.goal {
  margin-top: 6px;
  font-size: var(--fs-sm);
}
.sub {
  margin-top: 4px;
  font-size: var(--fs-sm);
}
</style>
