<script setup>
// 아래 서랍 "생산 현황": 지금 받은 값으로 계산할 수 있는 것만 보인다. 없으면 '—'.
// 가동률은 누적 시간이 아니라 "지금 가동 중인 설비 비율"이다 (누적 가동률은 서버 집계가 생기면 바꾼다).
defineProps({
  // summary.kpis() 결과
  kpi: { type: Object, required: true },
})
const v = (x) => (x == null ? '—' : x)
</script>

<template>
  <div class="ov-head">
    <span class="ov-title">생산 현황</span>
    <span class="ov-faint note">지금 받은 값으로 계산</span>
  </div>
  <div class="tiles">
    <section class="tile" data-test="kpi-done">
      <div class="ov-label">완료 대수 / 계획</div>
      <div class="num">
        <!-- 계획 진행률(done)을 서버가 안 보내면 출고 대수로 보인다 (docs/api/plans.md 1) -->
        <b class="mono">{{ v(kpi.planTotal && kpi.planDone != null ? kpi.planDone : kpi.done) }}</b>
        <span class="mono ov-muted"> / {{ v(kpi.planTotal) }}</span>
      </div>
      <div class="sub ov-muted">
        출고 전체 <span class="mono">{{ v(kpi.done) }}</span
        >대 (계획 밖 포함)
      </div>
    </section>
    <section class="tile" data-test="kpi-wip">
      <div class="ov-label">재공 (라인 위 차량)</div>
      <div class="num">
        <b class="mono">{{ v(kpi.wip) }}</b
        ><span class="ov-muted"> 대</span>
      </div>
    </section>
    <section class="tile" data-test="kpi-equip">
      <div class="ov-label">설비 가동 중</div>
      <div class="num">
        <b class="mono">{{ kpi.equipRunPct == null ? '—' : `${kpi.equipRunPct}%` }}</b>
        <span class="mono ov-muted"> {{ v(kpi.equipRunning) }}/{{ v(kpi.equipKnown) }}</span>
      </div>
      <div class="sub" :class="kpi.equipDown ? 'is-critical' : 'ov-muted'">
        고장 <span class="mono">{{ v(kpi.equipDown) }}</span>
      </div>
    </section>
    <section class="tile" data-test="kpi-agv">
      <div class="ov-label">AGV 작업 중</div>
      <div class="num">
        <b class="mono">{{ v(kpi.agvBusy) }}</b>
        <span class="mono ov-muted"> / {{ v(kpi.agvTotal) }}</span>
      </div>
      <div class="sub" :class="kpi.agvLost ? 'is-critical' : 'ov-muted'">
        통신 끊김 <span class="mono">{{ v(kpi.agvLost) }}</span>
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
.sub {
  margin-top: 4px;
  font-size: var(--fs-sm);
}
</style>
