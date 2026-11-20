<script setup>
// 관제 근무 정리 보고서 (/report, T3-72). 실제 조회 API 응답만 기간으로 걸러 집계한다(domain/report.js).
// 순서: 요약 → 경보·정지 권고 → 설비 → 차량 흐름 → AI 해석 → (접힘) 데이터 출처와 한계.
// 값이 없으면 '집계 없음', 표본이 적으면 '표본 부족'. AI 해석은 서버가 로컬 Ollama를 불러 만든다(실패해도 집계·내려받기는 그대로).
import { computed, onMounted, ref } from 'vue'
import { apiMode } from '@/api/mode'
import { fetchReportSources, requestInterpretation } from '@/api/report'
import { downloadText } from '@/components/plans/planTemplate'
import {
  PERIOD_PRESETS,
  buildReport,
  formatKst,
  reportForAi,
  resolvePeriod,
  toKstInput,
} from '@/domain/report'
import {
  REPORT_LABELS as L,
  STATUS_TEXT,
  labelOf,
  reportFileName,
  reportToMarkdown,
} from '@/domain/reportMarkdown'
import ColumnChart from '@/components/report/ColumnChart.vue'
import HBarChart from '@/components/report/HBarChart.vue'
import HistogramChart from '@/components/report/HistogramChart.vue'
import TimelineChart from '@/components/report/TimelineChart.vue'
import BoxPlotChart from '@/components/report/BoxPlotChart.vue'
import MiniChart from '@/components/report/MiniChart.vue'
import '@/components/plans/plans.css'

const mode = apiMode()
const preset = ref('8h')
const customFrom = ref(toKstInput(Date.now() - 8 * 3600_000))
const customTo = ref(toKstInput(Date.now()))
const loading = ref(false)
const periodError = ref('')
const report = ref(null)
// AI 해석: {status: 'idle'|'loading'|'ok'|'error', model, text, generatedAt, error}
const ai = ref({ status: 'idle' })
let aiCtl = null

async function run() {
  loading.value = true
  periodError.value = ''
  try {
    const data = await fetchReportSources()
    const p = resolvePeriod(
      { preset: preset.value, from: customFrom.value, to: customTo.value },
      data.fetchedAt,
    )
    if (!p.ok) {
      periodError.value = p.error
      return
    }
    report.value = buildReport(data, p)
    // 보고서가 바뀌면 옛 해석은 버린다 (다른 수치에 대한 문장이므로)
    aiCtl?.abort()
    ai.value = { status: 'idle' }
  } finally {
    loading.value = false
  }
}

async function interpret() {
  if (!report.value || ai.value.status === 'loading') return
  aiCtl = new AbortController()
  const ctl = aiCtl
  ai.value = { status: 'loading' }
  try {
    const out = await requestInterpretation(reportForAi(report.value), { signal: ctl.signal })
    if (ctl.signal.aborted) return
    ai.value = { status: 'ok', ...out }
  } catch (e) {
    if (ctl.signal.aborted || e?.name === 'AbortError') return
    ai.value = { status: 'error', error: e?.message || 'AI 해석을 만들지 못했습니다.' }
  }
}

function exportMarkdown() {
  if (!report.value) return
  downloadText(
    reportFileName(report.value),
    reportToMarkdown(report.value, { mode, ai: ai.value }),
    'text/markdown;charset=utf-8',
  )
}

const s = computed(() => report.value?.sections)
const failed = computed(() => (report.value?.coverage || []).filter((c) => !c.ok))
const hhmm = (ms) => formatKst(ms).slice(11)
const num = (v, unit = '') => (v == null ? '-' : `${v}${unit}`)

// 차트 입력 (집계 결과 → 차트 props). 경보 등급은 상태 색 + 범례 글자로 구분
const ALERT_SERIES = [
  { name: '위험', color: 'var(--critical)' },
  { name: '주의·알림', color: 'var(--warning)' },
]
const alertBuckets = computed(() =>
  (s.value?.alerts.hourlyByLevel || []).map((h) => ({
    label: hhmm(h.hour),
    values: [h.critical, h.other],
  })),
)
const peakIndex = computed(() => {
  const al = s.value?.alerts
  return al?.peak ? al.hourly.findIndex((h) => h.hour === al.peak.hour) : null
})
const repeatRows = computed(() =>
  (s.value?.alerts.repeat || []).map((r) => ({
    label: `${labelOf(L.alertKind, r.kind)} · ${r.target}`,
    value: r.count,
    valueText: `${r.count}건`,
    note: `${r.pct}% · 누적 ${r.cumPct}%`,
  })),
)
const downRows = computed(() =>
  (s.value?.equipment.downTop || []).map((d) => ({
    label: d.zoneId ? `${d.equipId} (${d.zoneId})` : d.equipId,
    value: d.minutes,
    valueText: `${d.minutes}분`,
    note: `${d.count}회 · 누적 ${d.cumPct}%`,
  })),
)
const timelineRows = computed(() =>
  (s.value?.equipment.timeline || []).map((t) => ({
    label: t.equipId,
    sub: t.zoneId ?? '',
    intervals: t.intervals,
  })),
)
const leadMarkers = computed(() => {
  const fl = s.value?.flow
  if (!fl) return []
  return [
    { value: fl.lead.median, label: '중앙값' },
    { value: fl.lead.p90, label: 'p90' },
    { value: fl.fenceMin, label: '이상치 기준' },
  ].filter((m) => m.value != null)
})
const stepRows = computed(() =>
  (s.value?.flow.steps || []).map((st) => ({
    label: st.rework ? `${st.stepId} (재작업 ${st.rework})` : st.stepId,
    box: st.box,
    n: st.n,
  })),
)

// 요약 지표 칸: 값이 없으면 '-'
const tiles = computed(() => {
  if (!s.value) return []
  const { alerts: al, equipment: eq, flow: fl } = s.value
  const bad = (sec) => (sec.status === 'error' ? '조회 실패' : null)
  return [
    {
      key: 'alerts',
      label: '경보 발생',
      value: bad(al) ?? `${al.count}건`,
      sub: al.status === 'error' ? '' : `위험 ${al.critical}건 · 시간당 ${num(al.perHour)}건`,
      mini:
        al.status === 'error'
          ? null
          : {
              kind: 'bars',
              items: al.hourly.map((h) => ({ label: hhmm(h.hour), value: h.count })),
              unit: '건',
              highlight: peakIndex.value,
            },
    },
    {
      key: 'ack',
      label: '확인까지 (중앙값)',
      value: bad(al) ?? (al.ackSec.median == null ? '-' : `${al.ackSec.median}초`),
      sub: al.status === 'error' ? '' : `표본 ${al.ackSec.n}건`,
      mini: al.status === 'error' ? null : { kind: 'box', box: al.ackBox, unit: '초' },
    },
    {
      key: 'open',
      label: '지금 미확인',
      value: bad(al) ?? `${al.unackedNow}건`,
      sub: al.status === 'error' ? '' : `30분 넘게 열림 ${al.standing.length}건`,
      warn: al.status !== 'error' && al.unackedNow > 0,
      mini:
        al.status === 'error'
          ? null
          : {
              kind: 'stack',
              items: [
                { label: '미확인', value: al.unackedNow, color: 'var(--warning)' },
                { label: '확인함(해제 전)', value: al.ackedNow, color: 'var(--text-3)' },
              ],
              unit: '건',
            },
    },
    {
      key: 'down',
      label: '설비 고장 정지',
      value: bad(eq) ?? `${eq.downTotalMin}분`,
      sub: eq.status === 'error' ? '' : `${eq.downEquip}대 · ${eq.downCount}회`,
      mini:
        eq.status === 'error'
          ? null
          : {
              kind: 'bars',
              items: eq.downTop.map((d) => ({ label: d.equipId, value: d.minutes })),
              unit: '분',
              highlight: eq.downTop.length ? 0 : null,
            },
    },
    {
      key: 'lead',
      label: '차량 리드타임 (중앙값)',
      value: bad(fl) ?? (fl.lead.median == null ? '-' : `${fl.lead.median}분`),
      sub: fl.status === 'error' ? '' : `완료 ${fl.completed}대 · 이상치 ${fl.outliers.length}대`,
      mini:
        fl.status === 'error'
          ? null
          : {
              kind: 'bars',
              items: fl.histogram.map((b) => ({ label: `${b.from}~${b.to}분`, value: b.count })),
              unit: '대',
            },
    },
  ]
})

onMounted(run)
</script>

<template>
  <div class="rp-page">
    <header class="page-head">
      <h1>관제 근무 정리</h1>
      <span v-if="mode !== 'server'" class="badge" data-test="fake-badge"
        >가짜 모드 데이터 (실제 운영 값 아님)</span
      >
      <span v-if="report" class="meta" data-test="meta">
        {{ formatKst(report.period.from) }} ~ {{ formatKst(report.period.to) }} ({{
          report.period.label
        }}) · 생성 {{ formatKst(report.generatedAt) }} · 데이터 최신
        {{ formatKst(report.latestDataAt) }}
      </span>
    </header>

    <form class="controls rp-bar" @submit.prevent="run">
      <fieldset class="presets">
        <legend>기간 (KST)</legend>
        <label v-for="p in PERIOD_PRESETS" :key="p.id">
          <input v-model="preset" type="radio" name="preset" :value="p.id" />
          {{ p.label }}
        </label>
      </fieldset>
      <template v-if="preset === 'custom'">
        <label
          >시작 <input v-model="customFrom" type="datetime-local" data-test="from" required
        /></label>
        <label>끝 <input v-model="customTo" type="datetime-local" data-test="to" required /></label>
      </template>
      <button type="submit" class="pv-btn primary" :disabled="loading" data-test="run">
        {{ loading ? '조회 중…' : '보고서 만들기' }}
      </button>
      <button
        type="button"
        class="pv-btn"
        :disabled="!report || loading"
        data-test="export"
        @click="exportMarkdown"
      >
        Markdown 내려받기
      </button>
    </form>
    <p v-if="periodError" class="err strip" role="alert" data-test="period-error">
      {{ periodError }}
    </p>

    <div v-if="report" class="rp-body">
      <p v-if="failed.length" class="err" role="alert" data-test="partial">
        받지 못한 데이터: {{ failed.map((c) => c.label).join(', ') }} — 그 칸은 '조회 실패'로
        표시합니다.
      </p>

      <!-- 1. 요약 -->
      <section class="card" data-test="summary">
        <h2>요약</h2>
        <div class="tiles">
          <div
            v-for="t in tiles"
            :key="t.key"
            :class="['tile', { warn: t.warn }]"
            :data-test="`tile-${t.key}`"
          >
            <span class="tl">{{ t.label }}</span>
            <strong class="tv">{{ t.value }}</strong>
            <MiniChart v-if="t.mini" v-bind="t.mini" />
            <span class="ts">{{ t.sub }}</span>
          </div>
        </div>
        <ul v-if="report.findings.length" class="findings" data-test="findings">
          <li v-for="f in report.findings" :key="f">{{ f }}</li>
        </ul>
        <p v-else class="muted">기간 안에 요약할 기록이 없습니다.</p>
      </section>

      <!-- 2. 경보·정지 권고 -->
      <section class="card" data-test="sec-alerts">
        <h2>
          경보·정지 권고
          <span :class="['st', s.alerts.status]">{{ STATUS_TEXT[s.alerts.status] }}</span>
        </h2>
        <p v-if="s.alerts.status === 'error'" class="err">{{ s.alerts.error }}</p>
        <div v-else class="grid2">
          <div>
            <h3>
              시간대별 발생
              <small v-if="s.alerts.peak"
                >가장 많은 시간 {{ hhmm(s.alerts.peak.hour) }} ({{ s.alerts.peak.count }}건)</small
              >
            </h3>
            <ColumnChart
              v-if="s.alerts.count"
              :buckets="alertBuckets"
              :series="ALERT_SERIES"
              unit="건"
              :highlight="peakIndex"
            />
            <p v-else class="muted">기간 안 경보가 없습니다.</p>
          </div>
          <div>
            <h3>
              반복 경보 상위
              <small v-if="s.alerts.top5Pct != null"
                >상위 {{ s.alerts.repeat.length }}개가 전체의 {{ s.alerts.top5Pct }}%</small
              >
            </h3>
            <HBarChart v-if="s.alerts.repeat.length" :rows="repeatRows" data-test="repeat" />
            <p v-else class="muted">-</p>
          </div>
          <div>
            <h3>
              확인까지 걸린 시간 (초)
              <small>표본 {{ s.alerts.ackSec.n }}건</small>
            </h3>
            <BoxPlotChart
              v-if="s.alerts.ackBox"
              :rows="[{ label: '확인까지', box: s.alerts.ackBox, n: s.alerts.ackSec.n }]"
              unit="초"
              data-test="ack-box"
            />
            <p v-else class="muted">표본이 5건 미만이라 분포를 그리지 않습니다.</p>
          </div>
          <div>
            <h3>
              해제까지 걸린 시간 (분)
              <small>표본 {{ s.alerts.clearMin.n }}건</small>
            </h3>
            <BoxPlotChart
              v-if="s.alerts.clearBox"
              :rows="[{ label: '해제까지', box: s.alerts.clearBox, n: s.alerts.clearMin.n }]"
              unit="분"
              data-test="clear-box"
            />
            <p v-else class="muted">표본이 5건 미만이라 분포를 그리지 않습니다.</p>
          </div>
          <div v-if="s.alerts.standing.length" class="span2" data-test="standing">
            <h3>30분 넘게 열려 있는 경보 <small>지금 값</small></h3>
            <table class="tbl">
              <tbody>
                <tr v-for="(a, i) in s.alerts.standing" :key="i">
                  <td>{{ labelOf(L.level, a.level) }}</td>
                  <td>{{ labelOf(L.alertKind, a.kind) }}</td>
                  <td>{{ a.target }}</td>
                  <td>{{ labelOf(L.alertState, a.state) }}</td>
                  <td class="num">{{ a.openMin }}분째</td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>
      </section>

      <!-- 3. 설비 -->
      <section class="card" data-test="sec-equipment">
        <h2>
          설비
          <span :class="['st', s.equipment.status]">{{ STATUS_TEXT[s.equipment.status] }}</span>
        </h2>
        <p v-if="s.equipment.status === 'error'" class="err">{{ s.equipment.error }}</p>
        <template v-else>
          <p>
            고장 정지 합계 {{ s.equipment.downTotalMin }}분 ({{ s.equipment.downEquip }}대,
            {{ s.equipment.downCount }}회) · 통신 끊김 {{ s.equipment.commLost }}회
          </p>
          <div v-if="s.equipment.timeline.length" class="grid2">
            <div>
              <h3>고장 정지 시간 상위 <small>누적 비중</small></h3>
              <HBarChart :rows="downRows" data-test="down-top" />
            </div>
            <div>
              <h3>
                언제 멈췄나 <small>정지 긴 설비 {{ s.equipment.timeline.length }}대</small>
              </h3>
              <TimelineChart
                :rows="timelineRows"
                :from="report.period.from"
                :to="report.period.to"
                :format-tick="hhmm"
                data-test="down-timeline"
              />
            </div>
          </div>
          <p v-else class="muted">기간 안 고장 정지가 없습니다.</p>
        </template>
      </section>

      <!-- 4. 차량 흐름 -->
      <section class="card" data-test="sec-flow">
        <h2>
          차량 흐름 <span :class="['st', s.flow.status]">{{ STATUS_TEXT[s.flow.status] }}</span>
        </h2>
        <p v-if="s.flow.status === 'error'" class="err">{{ s.flow.error }}</p>
        <template v-else>
          <p>
            완료 {{ s.flow.completed }}대 (시간당 {{ num(s.flow.perHour) }}대) · 투입
            {{ s.flow.started }}대 · 지금 진행 중 {{ s.flow.wipNow }}대 · 재작업
            {{ s.flow.reworkTotal }}회
          </p>
          <div class="grid2">
            <div>
              <h3>
                리드타임 분포 (투입 → 완료, 분)
                <small v-if="s.flow.lead.n"
                  >중앙값 {{ num(s.flow.lead.median) }} · p90 {{ num(s.flow.lead.p90) }} ·
                  {{ s.flow.lead.n }}대</small
                >
              </h3>
              <HistogramChart
                v-if="s.flow.histogram.length"
                :bins="s.flow.histogram"
                :markers="leadMarkers"
                unit="분"
                data-test="lead-hist"
              />
              <p v-else class="muted">완료 차량이 5대 미만이라 분포를 그리지 않습니다.</p>
              <template v-if="s.flow.outliers.length">
                <h3>
                  이상치 <small>{{ s.flow.fenceMin }}분 초과 (IQR 기준)</small>
                </h3>
                <table class="tbl" data-test="outliers">
                  <tbody>
                    <tr v-for="o in s.flow.outliers" :key="o.bodyNo">
                      <td>{{ o.bodyNo }}</td>
                      <td>{{ labelOf(L.spec, o.spec) }}</td>
                      <td class="num">{{ o.min }}분</td>
                    </tr>
                  </tbody>
                </table>
              </template>
            </div>
            <div>
              <h3>공정별 머문 시간 (분) <small>중앙값 긴 순 · 병목 후보</small></h3>
              <BoxPlotChart
                v-if="s.flow.steps.length"
                :rows="stepRows"
                unit="분"
                data-test="steps"
              />
              <p v-else class="muted">기간 안에 끝난 공정 기록이 없습니다.</p>
            </div>
          </div>
        </template>
      </section>

      <!-- 5. AI 해석 -->
      <section class="card" data-test="ai">
        <h2>AI 해석 <span class="st">검토용 초안 · 로컬 모델이 만든 문장</span></h2>
        <p class="muted">
          위 집계 수치와 데이터 한계만 서버의 로컬 모델(Ollama)에 보냅니다. 차체 번호·사번·설비 ID는
          보내지 않습니다. 원인을 확정하는 문장이 아니니 검토해서 쓰세요.
        </p>
        <button
          type="button"
          class="pv-btn"
          :disabled="ai.status === 'loading'"
          data-test="ai-run"
          @click="interpret"
        >
          {{
            ai.status === 'loading'
              ? 'AI 해석 만드는 중… (최대 1~2분)'
              : ai.status === 'ok'
                ? 'AI 해석 다시 만들기'
                : 'AI 해석 만들기'
          }}
        </button>
        <template v-if="ai.status === 'ok'">
          <p class="ai-meta" data-test="ai-meta">
            모델 {{ ai.model }} · 생성 {{ formatKst(ai.generatedAt) }} (KST)
          </p>
          <div class="ai-text" data-test="ai-text">{{ ai.text }}</div>
          <p v-if="ai.unverifiedNumbers?.length" class="ai-warn" data-test="ai-unverified">
            요약에 없는 숫자: {{ ai.unverifiedNumbers.join(', ') }} — 모델이 만든 값일 수 있으니 위
            집계와 대조해 확인하세요.
          </p>
        </template>
        <p v-else-if="ai.status === 'error'" class="err" role="alert" data-test="ai-error">
          AI 해석을 만들지 못했습니다: {{ ai.error }} 집계 보고서와 내려받기는 그대로 쓸 수
          있습니다.
        </p>
      </section>

      <!-- 6. 데이터 출처와 한계 (접힘) -->
      <details class="card" data-test="limits">
        <summary>데이터 출처와 한계</summary>
        <table class="tbl" data-test="coverage">
          <tbody>
            <tr v-for="c in report.coverage" :key="c.key" :class="{ bad: !c.ok }">
              <td>{{ c.label }}</td>
              <td>{{ c.ok ? `${c.count}건 받음` : `실패: ${c.error}` }}</td>
            </tr>
          </tbody>
        </table>
        <ul>
          <li v-for="l in report.limits" :key="l">{{ l }}</li>
        </ul>
      </details>
    </div>
  </div>
</template>

<style scoped>
/* 목업 틀: 헤더 아래 전체 폭, 흰 띠(머리·조건 바)와 12px 간격 본문, 카드 머리는 선으로 나눔 */
.rp-page {
  height: calc(100vh - var(--header-h, 48px));
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  background: var(--surface-2);
}
.rp-page > * {
  flex: none;
}
.page-head {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 6px 12px;
  padding: 14px 16px 10px;
  background: var(--surface);
  border-bottom: 1px solid var(--line);
}
.page-head h1 {
  margin: 0;
  font-size: var(--fs-xl);
  font-weight: 600;
  letter-spacing: -0.01em;
}
.rp-bar {
  padding: 8px 16px;
  background: var(--surface);
  border-bottom: 1px solid var(--line);
  font-size: var(--fs-sm);
}
.strip {
  margin: 0;
  padding: 6px 16px;
  background: var(--critical-bg);
  border-bottom: 1px solid var(--line);
  font-size: var(--fs-sm);
}
.rp-body {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 12px 16px 24px;
}
.badge {
  font-size: var(--fs-sm);
  color: var(--warning);
  background: var(--warning-bg);
  padding: 2px 8px;
  border-radius: var(--radius);
}
.controls {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  gap: 8px 12px;
}
.presets {
  display: flex;
  gap: 12px;
  border: 1px solid var(--line);
  border-radius: var(--radius);
  padding: 2px 10px 4px;
  margin: 0;
}
.presets legend {
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.meta {
  margin: 0;
  font-size: var(--fs-sm);
  color: var(--text-2);
  font-family: var(--font-mono);
}
.card {
  min-width: 0;
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius);
  padding: 0 12px 12px;
}
.card h2 {
  margin: 0 -12px 12px;
  padding: 9px 12px;
  min-height: 38px;
  border-bottom: 1px solid var(--line);
  font-size: var(--fs-md);
  font-weight: 600;
}
.card h3 {
  margin: 10px 0 6px;
  font-size: var(--fs-md);
  font-weight: 600;
}
.card h3 small {
  font-weight: 400;
  color: var(--text-3);
  margin-left: 6px;
}
.card p {
  margin: 4px 0;
}
.tiles {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(170px, 1fr));
  gap: 8px;
}
.tile {
  display: flex;
  flex-direction: column;
  gap: 2px;
  border: 1px solid var(--line);
  border-radius: var(--radius);
  padding: 8px 10px;
}
.tile.warn {
  border-color: var(--warning);
  background: var(--warning-bg);
}
.tl {
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.tv {
  font-size: var(--fs-num);
  font-weight: 600;
  font-family: var(--font-mono);
}
.ts {
  font-size: var(--fs-xs);
  color: var(--text-3);
}
.findings {
  margin: 10px 0 0;
  padding-left: 18px;
}
.grid2 {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 16px 24px;
}
@media (max-width: 900px) {
  .grid2 {
    grid-template-columns: 1fr;
  }
}
.span2 {
  grid-column: 1 / -1;
}
.st {
  font-size: var(--fs-sm);
  font-weight: 400;
  margin-left: 8px;
  color: var(--text-2);
}
.st.insufficient,
.st.none {
  color: var(--text-3);
}
.st.error {
  color: var(--critical);
}
.tbl {
  width: 100%;
  border-collapse: collapse;
  font-size: var(--fs-md);
}
.tbl th,
.tbl td {
  text-align: left;
  padding: 3px 6px;
  border-bottom: 1px solid var(--line);
}
.tbl th {
  font-weight: 600;
  color: var(--text-2);
}
.tbl .num {
  text-align: right;
  font-family: var(--font-mono);
}
.tbl tr.bad td {
  color: var(--critical);
}
.barcell {
  display: grid;
  grid-template-columns: 1fr 64px;
  align-items: center;
  gap: 6px;
}
.bars {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
  max-height: 260px;
  overflow-y: auto;
}
.bars li {
  display: grid;
  grid-template-columns: 64px 1fr 32px;
  align-items: center;
  gap: 6px;
  font-size: var(--fs-sm);
}
.bars .t,
.barcell .n,
.bars .n {
  font-family: var(--font-mono);
  color: var(--text-2);
}
.bars .n,
.barcell .n {
  text-align: right;
}
.bar {
  height: 10px;
  background: var(--surface-2);
}
.bar i {
  display: block;
  height: 100%;
  background: var(--text-2);
  border-radius: 0 4px 4px 0;
}
.bars li.peak .bar i {
  background: var(--text);
}
.muted {
  color: var(--text-3);
}
.err {
  color: var(--critical);
}
.ai-meta {
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.ai-warn {
  margin-top: 6px;
  font-size: var(--fs-sm);
  color: var(--warning);
}
.ai-text {
  white-space: pre-wrap;
  background: var(--surface-2);
  border-left: 3px solid var(--line-strong);
  padding: 8px 12px;
  margin-top: 6px;
}
details.card summary {
  margin: 0 -12px;
  padding: 9px 12px;
  min-height: 38px;
  cursor: pointer;
  font-size: var(--fs-md);
  font-weight: 600;
}
details.card[open] summary {
  margin-bottom: 12px;
  border-bottom: 1px solid var(--line);
}
details.card ul {
  margin: 8px 0 0;
  padding-left: 18px;
  color: var(--text-2);
  font-size: var(--fs-sm);
}
</style>
