<script setup>
// 공정 품질 본문: 요약 → NG 사유 파레토·판정 공정별 NG율 → 시간대별 NG·재작업 → 사양 × NG 사유 열지도 → 재작업 많은 차량
// (계산은 domain/reports/quality.js). 불량의 물리적 원인은 데이터에 없다 → 사유 코드와 재작업 횟수까지만 말한다.
import { computed } from 'vue'
import { FEW_JUDGMENTS } from '@/domain/reports/quality'
import { STATUS_TEXT } from '@/domain/reportMarkdown'
import ChartFrame from '@/components/report/ChartFrame.vue'
import ColumnChart from '@/components/report/ColumnChart.vue'
import HeatmapGrid from '@/components/report/HeatmapGrid.vue'
import MeterList from '@/components/report/MeterList.vue'
import ParetoChart from '@/components/report/ParetoChart.vue'
import KpiTiles from './KpiTiles.vue'

const props = defineProps({ report: { type: Object, required: true } })

const r = computed(() => props.report)
const v = (x, unit = '') => (x == null ? '-' : `${x}${unit}`)
const BLUE = 'var(--rp-blue, #2a78d6)'

const tiles = computed(() => {
  const k = r.value.kpi
  return [
    {
      key: 'first',
      label: '1차 합격률',
      value: v(k.firstPassPct, '%'),
      sub: k.done ? `${k.clean} / ${k.done}대, 재작업 없이 끝남` : '완료 차량 없음',
    },
    {
      key: 'ng',
      label: 'NG 건수',
      value: `${k.ngTotal}건`,
      sub: `판정 ${k.judged}건, 판정 공정 ${k.judgeSteps}곳`,
    },
    {
      key: 'rework',
      label: '재작업한 차량',
      value: `${k.reworkVehicles}대`,
      sub: `재작업 ${k.reworkTotal}회`,
    },
    {
      key: 'top',
      label: '가장 많은 NG 사유',
      value: k.topCode ? k.topCode.code : '-',
      sub: k.topCode ? `${k.topCode.label} ${k.topCode.count}건, ${k.topCode.pct}%` : '없음',
    },
    {
      key: 'delta',
      label: '재작업으로 늘어난 시간',
      value: k.leadDelta == null ? '-' : `${k.leadDelta >= 0 ? '+' : ''}${k.leadDelta}분`,
      sub: '리드타임 중앙값 차이',
    },
  ]
})

// 파레토
const paretoRows = computed(() =>
  r.value.pareto.rows.map((x) => ({
    label: x.code,
    name: x.label === x.code ? '' : x.label, // 이름은 호버로
    count: x.count,
    pct: x.pct,
    cumPct: x.cumPct,
  })),
)
const paretoTable = computed(() => ({
  head: ['사유', '건수', '비중(%)', '누적(%)'],
  rows: paretoRows.value.map((x) => [x.label, x.count, x.pct, x.cumPct]),
  num: [1, 2, 3],
}))
const paretoSub = computed(() => {
  const p = r.value.pareto
  return p.top3Pct == null
    ? '막대는 사유별 비중, 점선은 누적이다. 같은 0~100% 눈금을 쓴다.'
    : `막대는 사유별 비중, 점선은 누적이다. 같은 0~100% 눈금을 쓴다. 상위 ${Math.min(3, p.rows.length)}개 사유가 ${p.top3Pct}%다.`
})
const paretoAria = computed(
  () => `NG 사유별 파레토. ${r.value.pareto.rows.map((x) => `${x.code} ${x.pct}%`).join(', ')}.`,
)

// 판정 공정별 NG율 (눈금 끝은 10% 이상이면 올림)
const rateMax = computed(() =>
  Math.max(10, Math.ceil(Math.max(0, ...r.value.steps.map((s) => s.pct)) / 5) * 5),
)
const rateRows = computed(() =>
  r.value.steps.map((s) => ({
    label: s.id,
    value: s.pct,
    valueText: `${s.ng} / ${s.n} · ${s.pct}%`,
    faint: s.few,
    title: `${s.label} NG ${s.ng}건 / 판정 ${s.n}건 = ${s.pct}%${s.few ? ` (판정 ${FEW_JUDGMENTS}건 미만)` : ''}`,
  })),
)
const rateTable = computed(() => ({
  head: ['판정 공정', 'NG', '판정', 'NG율(%)', ''],
  rows: r.value.steps.map((s) => [
    s.label,
    s.ng,
    s.n,
    s.pct,
    s.few ? `판정 ${FEW_JUDGMENTS}건 미만` : '',
  ]),
  num: [1, 2, 3],
}))

// 시간대별 NG
const hourlyBuckets = computed(() =>
  r.value.hourly.map((h) => ({ label: h.label, values: [h.ng] })),
)
const avgLine = computed(() => (r.value.avgNg ? { value: r.value.avgNg, label: '평균' } : null))
const hourlyTable = computed(() => ({
  head: ['시간대', 'NG(건)'],
  rows: r.value.hourly.map((h) => [h.label, h.ng]),
  num: [1],
}))
const hourlyPeak = computed(() => {
  const rows = r.value.hourly
  const max = Math.max(0, ...rows.map((h) => h.ng))
  const idx = rows.map((h, i) => (h.ng === max && max > 0 ? i : -1)).filter((i) => i >= 0)
  return idx.length === 1 ? idx[0] : null
})

// 재작업 분포와 리드타임 영향
const distMax = computed(() => Math.max(1, ...r.value.reworkDist.map((d) => d.vehicles)))
const distRows = computed(() =>
  r.value.reworkDist.map((d) => ({
    label: `${d.times}회`,
    value: d.vehicles,
    valueText: `${d.vehicles}대`,
  })),
)
const leadMax = computed(() =>
  Math.max(
    10,
    Math.ceil(Math.max(r.value.lead.clean.median ?? 0, r.value.lead.rework.median ?? 0) / 10) * 10,
  ),
)
const leadRows = computed(() => [
  {
    label: '없음',
    value: r.value.lead.clean.median ?? 0,
    valueText:
      r.value.lead.clean.median == null
        ? '-'
        : `${r.value.lead.clean.median}분 · ${r.value.lead.clean.n}대`,
  },
  {
    label: '있음',
    value: r.value.lead.rework.median ?? 0,
    valueText:
      r.value.lead.rework.median == null
        ? '-'
        : `${r.value.lead.rework.median}분 · ${r.value.lead.rework.n}대`,
    faint: r.value.lead.rework.n < 5,
  },
])

// 사양 × NG 사유 열지도
const matrixCols = computed(() => r.value.matrix.cols.map((c) => c.label))
const matrixRows = computed(() =>
  r.value.matrix.rows.map((x) => ({
    label: x.label,
    cells: x.cells.map((n, i) => ({
      value: n,
      title: `${x.label} · ${r.value.matrix.cols[i].label} ${n}건`,
    })),
    extra: [x.total, `${x.total} / ${x.done}${x.pct == null ? '' : ` · ${x.pct}%`}`],
  })),
)
const matrixTable = computed(() => ({
  head: ['사양', ...matrixCols.value, '합계', '완료 대비'],
  rows: r.value.matrix.rows.map((x) => [
    x.label,
    ...x.cells,
    x.total,
    `${x.total} / ${x.done}${x.pct == null ? '' : ` · ${x.pct}%`}`,
  ]),
  num: matrixCols.value.map((_, i) => i + 1).concat([matrixCols.value.length + 1]),
}))
</script>

<template>
  <section class="card" data-test="sec-summary">
    <h2>
      요약 <span :class="['st', report.status]">{{ STATUS_TEXT[report.status] }}</span>
    </h2>
    <template v-if="report.status !== 'error'">
      <KpiTiles :items="tiles" />
      <ul v-if="report.findings.length" class="findings" data-test="findings">
        <li v-for="f in report.findings" :key="f">{{ f }}</li>
      </ul>
      <p v-else class="muted">기간 안에 요약할 기록이 없습니다.</p>
    </template>
  </section>

  <template v-if="report.status !== 'error'">
    <div class="grid2">
      <ChartFrame title="NG 사유별 비중과 누적" :sub="paretoSub" :table="paretoTable">
        <p v-if="!paretoRows.length" class="muted" data-test="no-ng">기간 안 NG 판정이 없습니다.</p>
        <ParetoChart v-else :rows="paretoRows" :aria-label="paretoAria" />
      </ChartFrame>

      <ChartFrame
        title="판정 공정별 NG율"
        :sub="`NG율 = NG 건수 / 판정 건수. 높은 순서다. 연한 막대는 판정 건수가 ${FEW_JUDGMENTS} 미만이라 비율이 흔들린다.`"
        :table="rateTable"
      >
        <p v-if="!rateRows.length" class="muted">기간 안 판정 기록이 없습니다.</p>
        <template v-else>
          <MeterList
            :rows="rateRows"
            :max="rateMax"
            :label-width="40"
            :value-width="110"
            aria-label="판정 공정별 NG율"
          />
          <p class="muted">눈금 끝 = {{ rateMax }}%</p>
        </template>
      </ChartFrame>
    </div>

    <div class="grid2">
      <ChartFrame
        title="시간대별 NG 건수"
        :sub="
          avgLine
            ? `점선은 시간대 평균(${avgLine.value}건)이다.`
            : '평균 기준선은 NG가 있을 때만 그린다.'
        "
        :table="hourlyTable"
      >
        <ColumnChart
          :buckets="hourlyBuckets"
          :series="[{ name: 'NG', color: BLUE }]"
          unit="건"
          :ref-line="avgLine"
          int-y
          :highlight="hourlyPeak"
          aria-label="시간대별 NG 건수"
        />
        <p class="muted">
          NG가 적으면 시간대마다 한두 건 차이다. 한두 건 차이로 원인을 말하지 않는다.
        </p>
      </ChartFrame>

      <div class="col">
        <ChartFrame
          title="재작업한 차량의 횟수"
          :sub="`재작업 없음 ${report.kpi.clean}대는 뺀 분포다. 그 막대가 너무 커서 나머지를 가린다.`"
        >
          <p v-if="!distRows.length" class="muted">재작업한 차량이 없습니다.</p>
          <MeterList
            v-else
            :rows="distRows"
            :max="distMax"
            :label-width="40"
            aria-label="재작업 횟수 분포"
          />
        </ChartFrame>
        <ChartFrame
          title="재작업이 리드타임에 준 영향"
          sub="리드타임 중앙값 (분). 재작업 차량이 5대 미만이면 참고용이다."
        >
          <MeterList
            :rows="leadRows"
            :max="leadMax"
            :label-width="40"
            :value-width="110"
            aria-label="재작업 유무별 리드타임"
          />
          <p class="muted">
            차이
            <b>{{
              report.lead.delta == null
                ? '-'
                : `${report.lead.delta >= 0 ? '+' : ''}${report.lead.delta}분`
            }}</b
            >. 눈금 끝 = {{ leadMax }}분.
          </p>
        </ChartFrame>
      </div>
    </div>

    <ChartFrame
      title="사양별 NG 사유"
      sub="칸 = NG 건수. 오른쪽 열은 완료 대수 대비 NG 건수 비율이다. 열 순서는 위 파레토와 같다."
      :table="matrixTable"
    >
      <p v-if="!matrixRows.length || !matrixCols.length" class="muted">
        기간 안 NG 판정이 없습니다.
      </p>
      <HeatmapGrid
        v-else
        :cols="matrixCols"
        :rows="matrixRows"
        :extra-heads="['합계', '완료 대비']"
        :thresholds="[1, 2]"
        :legend="['0', '1', '2 이상']"
        legend-title="NG 건수"
        legend-note="한 차량이 여러 번 NG면 건수가 완료 대수보다 많아질 수 있다."
        :label-width="80"
        aria-label="사양별 NG 사유 건수"
      />
    </ChartFrame>

    <section class="card" data-test="rework-table">
      <h2>재작업이 많은 차량</h2>
      <table v-if="report.reworkTable.length" class="tbl">
        <thead>
          <tr>
            <th>차량</th>
            <th>사양</th>
            <th class="num">재작업</th>
            <th>NG 사유 순서</th>
            <th class="num">리드타임</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="x in report.reworkTable" :key="x.bodyNo">
            <td class="mono">{{ x.bodyNo }}</td>
            <td>{{ x.specLabel }}</td>
            <td class="num">{{ x.times }}회</td>
            <td>{{ x.codes.join(' → ') || '-' }}</td>
            <td class="num">{{ v(x.leadMin, '분') }}</td>
          </tr>
        </tbody>
      </table>
      <p v-else class="muted">기간 안에 재작업한 차량이 없습니다.</p>
    </section>
  </template>
</template>

<style scoped>
.col {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-width: 0;
}
.mono {
  font-family: var(--font-mono);
}
</style>
