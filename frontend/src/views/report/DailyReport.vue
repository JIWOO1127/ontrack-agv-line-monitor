<script setup>
// 일일 실적 본문: 요약 → 누적 완료 vs 계획선·시간대별 완료 → 리드타임 분포 → 계획→투입→완료·사양별 → 시간대별 표
// (계산은 domain/reports/daily.js). 계획선은 사양·시간대별 계획 수량 API가 없어 '총량 ÷ 기간'이다.
import { computed } from 'vue'
import { STATUS_TEXT } from '@/domain/reportMarkdown'
import ChartFrame from '@/components/report/ChartFrame.vue'
import ColumnChart from '@/components/report/ColumnChart.vue'
import HistogramChart from '@/components/report/HistogramChart.vue'
import LineChart from '@/components/report/LineChart.vue'
import MeterList from '@/components/report/MeterList.vue'
import KpiTiles from './KpiTiles.vue'

const props = defineProps({ report: { type: Object, required: true } })

const r = computed(() => props.report)
const v = (x, unit = '') => (x == null ? '-' : `${x}${unit}`)
const BLUE = 'var(--rp-blue, #2a78d6)'
const GRAY = 'var(--line-strong, #a9a9a2)'
const unitLabel = computed(() =>
  r.value.bucketHours === 1 ? '시간당' : `${r.value.bucketHours}시간당`,
)

const tiles = computed(() => {
  const k = r.value.kpi
  return [
    { key: 'done', label: '완료', value: `${k.done}대`, sub: `지금 진행 중 ${k.wipNow}대` },
    {
      key: 'plan',
      label: '계획 대비',
      value: v(k.planPct, '%'),
      sub: k.planPct == null ? '계획 없음' : `${k.done} / ${r.value.plan.total}대`,
    },
    {
      key: 'perHour',
      label: '시간당 완료',
      value: k.perHour == null ? '-' : `${k.perHour}대`,
      sub: k.planPerHour == null ? '계획 없음' : `계획 ${k.planPerHour}대/시간`,
    },
    {
      key: 'lead',
      label: '리드타임 중앙값',
      value: v(k.lead.median, '분'),
      sub: k.lead.n
        ? `${k.lead.p90 != null ? `p90 ${k.lead.p90}분 · ` : ''}${k.lead.n}대, 투입 → 완료`
        : '집계 없음',
    },
    {
      key: 'rework',
      label: '재작업',
      value: `${k.reworkTotal}회`,
      sub: k.reworkPct == null ? '완료 없음' : `${k.reworkVehicles}대, 완료의 ${k.reworkPct}%`,
    },
  ]
})

// 누적 완료 vs 누적 계획 (칸 끝 시각마다 한 점, 시작점 0)
const width = computed(() => r.value.bucketHours * 3600_000)
const hasPlan = computed(() => r.value.plan.total != null)
const cumSeries = computed(() => {
  const rows = r.value.hourly
  if (!rows.length) return []
  const first = rows[0].from
  const act = [
    { x: first, y: 0 },
    ...rows.map((h) => ({
      x: h.from + width.value,
      y: h.cumDone,
      title: `${h.label} 누적 완료 ${h.cumDone}대`,
    })),
  ]
  const out = [{ name: '누적 완료', color: BLUE, points: act }]
  if (hasPlan.value)
    out.unshift({
      name: '누적 계획 (총량을 시간으로 나눈 값)',
      color: GRAY,
      dashed: true,
      points: [
        { x: first, y: 0 },
        ...rows.map((h) => ({
          x: h.from + width.value,
          y: h.planCum,
          title: `${h.label} 누적 계획 ${h.planCum}대`,
        })),
      ],
    })
  return out
})
const cumTicks = computed(() => {
  const rows = r.value.hourly
  const step = Math.max(1, Math.ceil(rows.length / 8))
  return rows.filter((_, i) => i % step === 0).map((h) => ({ x: h.from, label: h.label }))
})
const cumNotes = computed(() => {
  const rows = r.value.hourly
  const last = rows.at(-1)
  if (!last) return []
  const x = last.from + width.value
  const out = [
    {
      x,
      y: last.cumDone,
      text: `실적 ${last.cumDone}${last.diff != null ? ` (${last.diff >= 0 ? '+' : ''}${last.diff})` : ''}`,
      anchor: 'end',
    },
  ]
  if (hasPlan.value) out.push({ x, y: last.planCum, text: `계획 ${last.planCum}`, anchor: 'end' })
  return out
})
const cumTable = computed(() => ({
  head: ['시간대', '완료', '누적 완료', '누적 계획', '계획 대비 차이'],
  rows: r.value.hourly.map((h) => [h.label, h.done, h.cumDone, h.planCum, h.diff]),
  num: [1, 2, 3, 4],
}))

// 시간대별 완료 막대
const buckets = computed(() => r.value.hourly.map((h) => ({ label: h.label, values: [h.done] })))
const refLine = computed(() =>
  r.value.plan.perBucket
    ? { value: r.value.plan.perBucket, label: `${unitLabel.value} 계획` }
    : null,
)
const lowest = computed(() => {
  const rows = r.value.hourly
  if (rows.length < 2) return null
  const min = Math.min(...rows.map((h) => h.done))
  const idx = rows.map((h, i) => (h.done === min ? i : -1)).filter((i) => i >= 0)
  return idx.length === 1 ? idx[0] : null
})

// 리드타임
const markers = computed(() => {
  const k = r.value.kpi.lead
  return [
    { value: k.median, label: '중앙값' },
    { value: k.p90, label: 'p90' },
    { value: r.value.fenceMin, label: '이상치 기준' },
  ].filter((m) => m.value != null)
})

// 계획 → 투입 → 완료, 사양별
const funnelMax = computed(() =>
  Math.max(1, r.value.funnel.plan ?? 0, r.value.funnel.started, r.value.funnel.done),
)
const funnelRows = computed(() => {
  const f = r.value.funnel
  const rows = []
  if (f.plan != null)
    rows.push({
      label: '계획',
      value: f.plan,
      valueText: `${f.plan}대`,
      color: 'var(--rp-gray, #c9c9c3)', // 맥락 값은 회색
    })
  rows.push({ label: '투입', value: f.started, valueText: `${f.started}대` })
  rows.push({ label: '완료', value: f.done, valueText: `${f.done}대` })
  return rows
})
const specMax = computed(() => Math.max(1, ...r.value.specs.map((s) => s.count)))
const specRows = computed(() =>
  r.value.specs.map((s) => ({
    label: s.label,
    value: s.count,
    valueText: `${s.count}대 · ${s.pct}%`,
  })),
)
const specTable = computed(() => ({
  head: ['사양', '완료(대)', '비중(%)'],
  rows: r.value.specs.map((s) => [s.label, s.count, s.pct]),
  num: [1, 2],
}))
</script>

<template>
  <section class="card" data-test="sec-summary">
    <h2>
      요약 <span :class="['st', report.status]">{{ STATUS_TEXT[report.status] }}</span>
      <span v-if="report.plan.ids?.length" class="st">계획 {{ report.plan.ids.join(', ') }}</span>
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
      <ChartFrame
        title="계획선 대비 누적 완료"
        :sub="
          hasPlan
            ? '회색 면이 계획과 실적의 차이다. 선이 벌어지기 시작한 시각이 뒤처진 시점이다.'
            : '기간 안에 발행된 투입 계획이 없어 계획선을 그리지 않는다.'
        "
        :table="cumTable"
      >
        <LineChart
          :series="cumSeries"
          :x-ticks="cumTicks"
          :band="hasPlan ? { upper: 0, lower: 1 } : null"
          :notes="cumNotes"
          int-y
          unit="대"
          aria-label="누적 완료와 누적 계획"
        />
      </ChartFrame>

      <ChartFrame
        :title="`${r.bucketHours === 1 ? '시간대별' : `${r.bucketHours}시간 칸별`} 완료 대수`"
        :sub="refLine ? '점선은 계획(총량을 시간으로 나눈 값).' : '계획이 없어 기준선이 없다.'"
        :table="cumTable"
      >
        <ColumnChart
          :buckets="buckets"
          :series="[{ name: '완료', color: BLUE }]"
          unit="대"
          :ref-line="refLine"
          int-y
          :highlight="lowest"
          aria-label="시간대별 완료 대수"
        />
      </ChartFrame>
    </div>

    <div class="grid2">
      <section class="card" data-test="lead-card">
        <h2>리드타임 분포 (투입 → 완료, 분)</h2>
        <HistogramChart
          v-if="report.histogram.length"
          :bins="report.histogram"
          :markers="markers"
          unit="분"
          data-test="lead-hist"
        />
        <p v-else class="muted">완료 차량이 5대 미만이라 분포를 그리지 않습니다.</p>
        <template v-if="report.outliers.length">
          <h3>
            이상치 <small>{{ report.fenceMin }}분 초과 (IQR 기준)</small>
          </h3>
          <table class="tbl" data-test="outliers">
            <tbody>
              <tr v-for="o in report.outliers" :key="o.bodyNo">
                <td class="mono">{{ o.bodyNo }}</td>
                <td>{{ o.specLabel }}</td>
                <td class="num">{{ o.min }}분</td>
              </tr>
            </tbody>
          </table>
        </template>
      </section>

      <div class="col">
        <ChartFrame
          title="계획 → 투입 → 완료"
          sub="계획 총량은 투입 계획 목록(/api/plans), 투입·완료는 차량 기록이다."
        >
          <MeterList
            :rows="funnelRows"
            :max="funnelMax"
            :label-width="40"
            aria-label="계획 투입 완료"
          />
          <p class="muted">지금 라인 안에 {{ report.funnel.wipNow }}대가 있다(조회 시점 값).</p>
        </ChartFrame>
        <ChartFrame title="사양별 완료" sub="많은 순서." :table="specTable">
          <p v-if="!specRows.length" class="muted">기간 안에 완료한 차량이 없습니다.</p>
          <MeterList
            v-else
            :rows="specRows"
            :max="specMax"
            :label-width="56"
            :value-width="96"
            aria-label="사양별 완료"
          />
        </ChartFrame>
      </div>
    </div>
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
