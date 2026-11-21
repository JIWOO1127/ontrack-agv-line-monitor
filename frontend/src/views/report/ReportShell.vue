<script setup>
// 보고서 공통 틀 (/report). 종류 탭 + 기간 바 + (종류별 본문) + AI 해석 + 데이터 출처.
// 종류마다 달라지는 것(집계·AI 요약·내려받기 글·본문)은 reportTypes.js의 한 항목이다. 이 파일은 종류를 모른다.
// 내려받기: 문서(결재 문서 모양 .docx), PDF(화면을 찍어 A4 쪽으로 묶은 파일). 버튼을 누를 때만 라이브러리를 불러온다.
// 실제 조회 API 응답만 기간으로 걸러 집계한다. 값이 없으면 '집계 없음', 표본이 적으면 '표본 부족'.
// AI 해석은 서버가 로컬 Ollama를 불러 만든다(실패해도 집계·내려받기는 그대로).
import { computed, onMounted, ref, watch } from 'vue'
import { getActivePinia } from 'pinia'
import { RouterLink } from 'vue-router'
import { apiMode } from '@/api/mode'
import { fetchReportSources, requestInterpretation } from '@/api/report'
import { PERIOD_PRESETS, formatKst, resolvePeriod, toKstInput } from '@/domain/report'
import { useSessionStore } from '@/stores/session'
import { exportReportDocx } from './docxExport'
import { exportReportPdf } from './pdfExport'
import { REPORT_TYPES } from './reportTypes'
import './report.css'
import '@/components/plans/plans.css'

const props = defineProps({
  // 쿼리 ?type= 값. 모르는 값이거나 비면 첫 종류(기본)
  type: { type: String, default: '' },
  types: { type: Array, default: () => REPORT_TYPES },
})

const current = computed(() => props.types.find((t) => t.id === props.type) ?? props.types[0])

const mode = apiMode()
const defaultPresetOf = (t) =>
  typeof t.defaultPreset === 'function' ? t.defaultPreset() : (t.defaultPreset ?? '8h')
const preset = ref(defaultPresetOf(current.value))
const presets = computed(() => current.value.presets ?? PERIOD_PRESETS)
const customFrom = ref(toKstInput(Date.now() - 8 * 3600_000))
const customTo = ref(toKstInput(Date.now()))
const loading = ref(false)
const periodError = ref('')
const report = ref(null)
// 화면에서만 쓰는 입력(교대 메모·인수 확인 등). 종류가 usesExtra면 본문이 채우고 내려받는 문서·PDF에 들어간다
const extra = ref(null)
// AI 해석: {status: 'idle'|'loading'|'ok'|'error', model, text, generatedAt, error}
const ai = ref({ status: 'idle' })
let aiCtl = null
let runSeq = 0 // 종류를 바꾸는 사이 늦게 온 옛 응답을 버린다

function resetAi() {
  aiCtl?.abort()
  ai.value = { status: 'idle' }
}

async function run() {
  const seq = ++runSeq
  const kind = current.value
  loading.value = true
  periodError.value = ''
  try {
    const data = await fetchReportSources({ keys: kind.sources })
    if (seq !== runSeq) return
    const p = resolvePeriod(
      { preset: preset.value, from: customFrom.value, to: customTo.value },
      data.fetchedAt,
    )
    if (!p.ok) {
      periodError.value = p.error
      return
    }
    report.value = kind.build(data, p)
    extra.value = null
    // 보고서가 바뀌면 옛 해석은 버린다 (다른 수치에 대한 문장이므로)
    resetAi()
  } finally {
    if (seq === runSeq) loading.value = false
  }
}

async function interpret() {
  if (!report.value || ai.value.status === 'loading') return
  aiCtl = new AbortController()
  const ctl = aiCtl
  ai.value = { status: 'loading' }
  try {
    const out = await requestInterpretation(current.value.forAi(report.value), {
      signal: ctl.signal,
    })
    if (ctl.signal.aborted) return
    ai.value = { status: 'ok', ...out }
  } catch (e) {
    if (ctl.signal.aborted || e?.name === 'AbortError') return
    ai.value = { status: 'error', error: e?.message || 'AI 해석을 만들지 못했습니다.' }
  }
}

// 내려받기는 한 번에 하나만 만든다(busy: 'docx' | 'pdf' | ''). 실패하면 exportError에 어떤 파일인지와 이유를 둔다.
const headEl = ref(null)
const bodyEl = ref(null)
const busy = ref('')
const exportError = ref(null) // { what: '문서' | 'PDF', message }
async function runExport(what, key, make) {
  if (!report.value || busy.value) return
  busy.value = key
  exportError.value = null
  try {
    await make()
  } catch (e) {
    exportError.value = { what, message: e?.message || '알 수 없는 오류' }
  } finally {
    busy.value = ''
  }
}

// 기안자 이름: 로그인한 사람. 아직 로그인 정보를 못 읽었으면 비워 둔다 (사번은 문서에 넣지 않는다)
const authorName = () => (getActivePinia() ? (useSessionStore().user?.name ?? '') : '')

// 문서: 결재 문서(기안문) 모양의 .docx. 본문 글은 화면·Markdown과 같은 글(toMarkdown)이다 (docxExport.js)
const exportDocx = () =>
  runExport('문서', 'docx', () =>
    exportReportDocx({
      title: current.value.title,
      docCode: current.value.docCode,
      markdown: current.value.toMarkdown(report.value, { mode, ai: ai.value, extra: extra.value }),
      generatedAt: report.value.generatedAt,
      author: authorName(),
      fileName: current.value.fileName(report.value, 'docx'),
    }),
  )

// PDF: 화면의 머리·본문을 찍어 PDF 파일로 바로 내려받는다 (pdfExport.js). 글자는 그림이라 선택·검색은 안 된다.
const exportPdf = () =>
  bodyEl.value &&
  runExport('PDF', 'pdf', () =>
    exportReportPdf({
      head: headEl.value,
      body: bodyEl.value,
      fileName: current.value.fileName(report.value, 'pdf'),
    }),
  )

// 본문이 extra를 쓰는 종류에만 넘긴다 (안 쓰는 본문에 넘기면 모르는 속성 경고가 난다)
const bodyExtra = computed(() =>
  current.value.usesExtra ? { extra: extra.value, 'onUpdate:extra': (x) => (extra.value = x) } : {},
)
const failed = computed(() => (report.value?.coverage || []).filter((c) => !c.ok))

// 종류가 바뀌면 이전 종류의 보고서·AI 해석을 비우고 새로 만든다
watch(
  () => current.value.id,
  () => {
    report.value = null
    extra.value = null
    preset.value = defaultPresetOf(current.value)
    resetAi()
    run()
  },
)
onMounted(run)
</script>

<template>
  <div class="rp-page">
    <header ref="headEl" class="page-head">
      <h1>{{ current.title }}</h1>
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

    <nav v-if="types.length > 1" class="rp-tabs" aria-label="보고서 종류" data-test="type-tabs">
      <RouterLink
        v-for="t in types"
        :key="t.id"
        :to="t.id === types[0].id ? { name: 'report' } : { name: 'report', query: { type: t.id } }"
        :class="{ active: t.id === current.id }"
        :aria-current="t.id === current.id ? 'page' : undefined"
        :data-test="`tab-${t.id}`"
        >{{ t.label }}</RouterLink
      >
    </nav>

    <form class="controls rp-bar" @submit.prevent="run">
      <fieldset class="presets">
        <legend>기간 (KST)</legend>
        <label v-for="p in presets" :key="p.id">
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
        :disabled="!report || loading || !!busy"
        data-test="export-docx"
        title="결재 문서(기안문) 양식의 Word 파일(.docx)로 내려받습니다"
        @click="exportDocx"
      >
        {{ busy === 'docx' ? '문서 만드는 중…' : '문서 내려받기 (.docx)' }}
      </button>
      <button
        type="button"
        class="pv-btn"
        :disabled="!report || loading || !!busy"
        data-test="export-pdf"
        title="화면을 A4 PDF 파일로 내려받습니다 (글자는 그림이라 선택·검색은 안 됩니다)"
        @click="exportPdf"
      >
        {{ busy === 'pdf' ? 'PDF 만드는 중…' : 'PDF 내려받기' }}
      </button>
    </form>
    <p v-if="periodError" class="err strip" role="alert" data-test="period-error">
      {{ periodError }}
    </p>
    <p v-if="exportError" class="err strip" role="alert" data-test="export-error">
      {{ exportError.what }}를 만들지 못했습니다: {{ exportError.message }} 다른 내려받기는 그대로
      쓸 수 있습니다.
    </p>

    <div v-if="report" ref="bodyEl" class="rp-body">
      <p v-if="failed.length" class="err" role="alert" data-test="partial">
        받지 못한 데이터: {{ failed.map((c) => c.label).join(', ') }} — 그 칸은 '조회 실패'로
        표시합니다.
      </p>

      <p v-if="report.status === 'error'" class="card err" role="alert" data-test="report-error">
        {{ current.title }} 보고서를 만들지 못했습니다: {{ report.error }}
      </p>
      <component :is="current.body" v-else :report="report" v-bind="bodyExtra" />

      <!-- 5. AI 해석 -->
      <section class="card" :class="{ 'rp-noprint': ai.status !== 'ok' }" data-test="ai">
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
