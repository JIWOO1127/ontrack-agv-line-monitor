<script setup>
// 공정 병목 본문: 요약 → 대기 열지도 → 대기+작업 막대·대기열 선 → 부하율·오래 기다린 차량 (계산은 domain/reports/bottleneck.js)
import { computed, ref, watch } from 'vue'
import { formatKst } from '@/domain/report'
import { LOAD_WARN_PCT } from '@/domain/reports/bottleneck'
import { STATUS_TEXT } from '@/domain/reportMarkdown'
import ChartFrame from '@/components/report/ChartFrame.vue'
import HeatmapGrid from '@/components/report/HeatmapGrid.vue'
import StackedHBar from '@/components/report/StackedHBar.vue'
import LineChart from '@/components/report/LineChart.vue'
import MeterList from '@/components/report/MeterList.vue'
import KpiTiles from './KpiTiles.vue'

const props = defineProps({ report: { type: Object, required: true } })

const r = computed(() => props.report)
const v = (x, unit = '') => (x == null ? '-' : `${x}${unit}`)
const md = (ms) => formatKst(ms).slice(5) // MM-DD HH:mm
const hhmm = (ms) => formatKst(ms).slice(11)

const tiles = computed(() => {
  const k = r.value.kpi
  const few = '표본 부족'
  return [
    {
      key: 'worst',
      label: '가장 오래 기다린 공정',
      value: k.worst ? k.worst.stepId : '-',
      sub: k.worst
        ? `평균 대기 ${k.worst.mean}분${k.worst.name ? ` (${k.worst.name})` : ''}`
        : `${few} (공정마다 ${5}건 이상 필요)`,
    },
    {
      key: 'avg',
      label: '전 공정 평균 대기',
      value: v(k.avgWait, '분'),
      sub: `공정 ${k.stepCount}개, 대기 기록 ${k.waitCount}건`,
    },
    {
      key: 'queue',
      label: '최대 대기열',
      value: k.peakQueue && k.peakQueue.n > 0 ? `${k.peakQueue.n}대` : '-',
      sub:
        k.peakQueue && k.peakQueue.n > 0
          ? `${k.peakQueue.stepId} 앞, ${md(k.peakQueue.from)}`
          : '대기열 없음',
    },
    {
      key: 'load',
      label: '부하율 최고',
      value: k.loadMax ? `${k.loadMax.pct}%` : '-',
      sub: k.loadMax ? `${k.loadMax.label}, ${k.loadMax.basis}` : '집계 없음',
      warn: Boolean(k.loadMax?.warn),
    },
    {
      key: 'share',
      label: '대기가 체류에서 차지하는 비율',
      value: v(k.waitShare, '%'),
      sub:
        k.waitShare == null ? '집계 없음' : `대기 ${k.waitTotalMin}분 / 체류 ${k.stayTotalMin}분`,
    },
  ]
})

// 열지도
const heatRows = computed(() =>
  r.value.heat.rows.map((x) => ({
    label: x.label,
    cells: x.cells.map((c) => ({
      value: c.mean,
      title: c.mean == null ? '' : `${x.label} ${c.n}건 평균 ${c.mean}분`,
    })),
    extra: [v(x.avg)],
  })),
)
const heatCols = computed(() => r.value.buckets.map((b) => b.label))
const heatHl = computed(() => {
  const at = r.value.heat.maxAt
  if (!at) return null
  return { row: r.value.heat.rows.findIndex((x) => x.id === at.stepId), col: at.bucket }
})
const heatTable = computed(() => ({
  head: ['공정', ...heatCols.value, '평균', '건수'],
  rows: r.value.heat.rows.map((x) => [x.label, ...x.cells.map((c) => c.mean), x.avg, x.n]),
  num: heatCols.value
    .map((_, i) => i + 1)
    .concat([heatCols.value.length + 1, heatCols.value.length + 2]),
}))
const heatAria = computed(() => {
  const at = r.value.heat.maxAt
  return at
    ? `공정별 시간대별 평균 대기 열지도. ${at.stepId}의 ${heatCols.value[at.bucket]}가 ${r.value.heat.max}분으로 가장 길다.`
    : '공정별 시간대별 평균 대기 열지도'
})

// 대기 + 작업
const SERIES = [
  { name: '대기 (도착 → 시작)', color: 'var(--rp-blue, #2a78d6)' },
  { name: '작업 (시작 → 종료)', color: 'var(--rp-gray, #c9c9c3)' },
]
const stackRows = computed(() =>
  r.value.stack.map((s) => ({
    label: s.id,
    parts: [s.wait, s.work],
    text: `${v(s.wait)} + ${v(s.work)}`,
    title: `${s.label} 대기 ${v(s.wait, '분')}(${s.nWait}건) · 작업 ${v(s.work, '분')}(${s.nWork}건)`,
  })),
)
const stackTable = computed(() => ({
  head: ['공정', '대기(분)', '작업(분)', '대기 건수', '작업 건수'],
  rows: r.value.stack.map((s) => [s.label, s.wait, s.work, s.nWait, s.nWork]),
  num: [1, 2, 3, 4],
}))

// 대기열 선: 공정을 골라 본다 (기본은 가장 오래 기다린 공정)
const step = ref(r.value.queue.defaultStep)
watch(
  () => r.value.queue.defaultStep,
  (d) => (step.value = d),
)
const stepIds = computed(() => Object.keys(r.value.queue.steps))
const queuePts = computed(() => r.value.queue.steps[step.value] || [])
const bufferLimit = computed(() => {
  const z = r.value.load.find((l) => l.id === step.value)
  return z?.kind === 'buffer' ? r.value.queue.bufferCap : null
})
const queueSeries = computed(() => [
  {
    name: '대기 차량 수',
    color: 'var(--rp-blue, #2a78d6)',
    points: queuePts.value.map((q) => ({ x: q.from, y: q.n, title: `${q.label} 최대 ${q.n}대` })),
  },
])
const queueTicks = computed(() => {
  const step2 = Math.max(1, Math.ceil(queuePts.value.length / 8))
  return queuePts.value
    .filter((_, i) => i % step2 === 0)
    .map((q) => ({ x: q.from, label: q.label }))
})
const queuePeak = computed(() => {
  const best = queuePts.value.reduce((m, q) => (q.n > (m?.n ?? 0) ? q : m), null)
  return best && best.n > 0 ? [{ x: best.from, y: best.n, label: `최대 ${best.n}대` }] : []
})
const queueTable = computed(() => ({
  head: ['시간대', '최대 대기 차량(대)'],
  rows: queuePts.value.map((q) => [q.label, q.n]),
  num: [1],
}))
const overLimit = computed(() =>
  bufferLimit.value == null
    ? 0
    : queuePts.value.filter((q) => q.n > bufferLimit.value).length * r.value.bucketHours,
)

// 부하율
const loadRows = computed(() =>
  r.value.load.map((l) => ({
    label: l.id,
    value: l.pct,
    valueText: `${l.pct}%`,
    chip: l.warn ? '주의' : '',
    tone: 'warn',
    title: `${l.label}: ${l.kind === 'buffer' ? '칸 점유율' : '부하율'} ${l.pct}% (${l.basis})`,
  })),
)
const loadTable = computed(() => ({
  head: ['공정', '부하율(%)', '계산', '주의'],
  rows: r.value.load.map((l) => [l.label, l.pct, l.basis, l.warn ? '주의' : '']),
  num: [1],
}))
const longestTable = computed(() => r.value.longest)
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
    <ChartFrame
      title="공정별 평균 대기 (시간대별, 분)"
      sub="칸 = 그 시간대에 공정에 도착한 차량의 평균 대기(분). 진한 칸이 병목이다."
      :table="heatTable"
    >
      <p v-if="!heatRows.length" class="muted">대기 기록이 없습니다.</p>
      <HeatmapGrid
        v-else
        :cols="heatCols"
        :rows="heatRows"
        :extra-heads="['평균']"
        :thresholds="[2, 4, 7, 11, 16]"
        :legend="['0~1', '2~3', '4~6', '7~10', '11~15', '16 이상']"
        legend-title="평균 대기(분)"
        legend-note="검은 테두리 = 가장 긴 칸"
        :highlight="heatHl"
        :aria-label="heatAria"
      />
    </ChartFrame>

    <div class="grid2">
      <ChartFrame
        title="공정에서 보낸 시간 = 기다림 + 작업"
        sub="대기가 긴 순서. 파랑이 기다린 시간이다. 공정 평균(분)"
        :table="stackTable"
      >
        <StackedHBar
          :rows="stackRows"
          :series="SERIES"
          unit="분"
          note="BF는 버퍼라 작업 시간이 없다"
          aria-label="공정별 평균 대기와 작업 시간"
        />
      </ChartFrame>

      <ChartFrame
        :title="`${step ?? '공정'} 앞에 쌓인 대기 차량 수`"
        sub="시간대별 최대 대수. 대기열 = 도착했지만 아직 시작하지 않은 차량."
        :table="queueTable"
      >
        <label v-if="stepIds.length" class="pick">
          공정
          <select v-model="step" data-test="queue-step">
            <option v-for="id in stepIds" :key="id" :value="id">{{ id }}</option>
          </select>
        </label>
        <LineChart
          :series="queueSeries"
          :x-ticks="queueTicks"
          :ref-lines="bufferLimit ? [{ y: bufferLimit, label: `버퍼 한계 ${bufferLimit}칸` }] : []"
          :emphasis="bufferLimit ? { series: 0, above: bufferLimit } : null"
          :markers="queuePeak"
          int-y
          unit="대"
          :aria-label="`${step} 앞 대기열 길이 추이`"
        />
        <p v-if="bufferLimit" class="muted" data-test="over-limit">
          버퍼 한계를 넘은 시간대 약 {{ overLimit }}시간.
        </p>
      </ChartFrame>
    </div>

    <div class="grid2">
      <ChartFrame
        title="공정별 부하율"
        :sub="`부하율 = (처리 대수 × 사이클 시간) / 가용 시간. 막대 끝 = 처리 한계(100%). '주의'는 ${LOAD_WARN_PCT}% 이상.`"
        :table="loadTable"
      >
        <p v-if="!loadRows.length" class="muted" data-test="no-load">
          사이클 시간을 아는 공정이 없어 부하율을 계산하지 못했습니다.
        </p>
        <MeterList v-else :rows="loadRows" :max="100" aria-label="공정별 부하율" />
      </ChartFrame>

      <section class="card" data-test="longest">
        <h2>가장 오래 기다린 차량 5건</h2>
        <table v-if="longestTable.length" class="tbl">
          <thead>
            <tr>
              <th>차량</th>
              <th>사양</th>
              <th>공정</th>
              <th class="num">대기(분)</th>
              <th class="num">도착</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="(o, i) in longestTable" :key="i">
              <td class="mono">{{ o.bodyNo }}</td>
              <td>{{ o.spec ?? '-' }}</td>
              <td>{{ o.stepId }}</td>
              <td class="num">{{ o.waitMin }}</td>
              <td class="num">{{ hhmm(o.arrivedAt) }}</td>
            </tr>
          </tbody>
        </table>
        <p v-else class="muted">대기 기록이 없습니다.</p>
      </section>
    </div>
  </template>
</template>

<style scoped>
.pick {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 6px;
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.mono {
  font-family: var(--font-mono);
}
</style>
