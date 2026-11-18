<script setup>
// 투입 계획 화면 (/plans, 화면 설계서 §5)
// 계획 시트에 적기·엑셀 표 붙여넣기(T3-66, CSV로 바꿈) 또는 CSV 고르기·끌어다 놓기 → uploadPlan(서버 검증) → 결과 표(행·열·이유) → [발행] 화면 안 확인 → releasePlan → 목록·진행률.
// 올리기·발행 버튼은 can('planUpload')일 때만 보인다 (막는 것은 서버, interface.md §5).
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useSessionStore } from '@/stores/session'
import { fetchPlans, releasePlan, uploadPlan } from '@/api/plans'
import {
  PLAN_COLUMNS,
  TEMPLATE_FILENAME,
  downloadText,
  isCsvFile,
  planTemplateCsv,
  toCheck,
} from '@/components/plans/planTemplate'
import { isTypingTarget, sheetFile } from '@/components/plans/planPaste'
import PlanFileDrop from '@/components/plans/PlanFileDrop.vue'
import PlanSheet from '@/components/plans/PlanSheet.vue'
import PlanCheckResult from '@/components/plans/PlanCheckResult.vue'
import PlanList from '@/components/plans/PlanList.vue'
import ConfirmDialog from '@/components/plans/ConfirmDialog.vue'
import { planSummary } from '@/components/plans/planSummary'
import { hms } from '@/components/control/format'
import '@/components/plans/plans.css'

const session = useSessionStore()
const canUpload = computed(() => session.can('planUpload'))

const plans = ref([])
const plansLoading = ref(false)
const plansError = ref('')
const loadedAt = ref(null) // 기준 시각 (목록을 마지막으로 읽은 때)
const summary = computed(() => planSummary(plans.value))
const dash = (v) => (v == null ? '—' : v)
const check = ref(null)
const fileName = ref('')
const uploading = ref(false)
const message = ref('')
const messageBad = ref(false)
const confirmId = ref(null)
const releasing = ref(false)
const sheet = ref(null) // PlanSheet (loadText)
const checkFromSheet = ref(false) // 지금 검증 결과가 시트로 올린 것인지 (틀린 칸 표시용)

function say(text, bad = false) {
  message.value = text
  messageBad.value = bad
}

async function loadPlans() {
  plansLoading.value = true
  try {
    plans.value = (await fetchPlans()) || []
    plansError.value = ''
    loadedAt.value = Date.now()
  } catch (e) {
    plansError.value = `계획 목록을 불러오지 못했습니다: ${e?.message || '알 수 없는 오류'}`
  } finally {
    plansLoading.value = false
  }
}

async function onFile(file, label = '') {
  if (!canUpload.value || uploading.value) return
  say('')
  checkFromSheet.value = false
  if (!isCsvFile(file)) {
    say(
      'CSV 파일만 올릴 수 있습니다. 엑셀 표는 복사(Ctrl+C)해 위 계획 시트에 붙여 넣으세요(Ctrl+V).',
      true,
    )
    return
  }
  uploading.value = true
  fileName.value = label || file.name || ''
  try {
    check.value = toCheck(await uploadPlan(file))
  } catch (e) {
    const c = toCheck(e) // 400 PLAN_INVALID + errors 도 표로
    check.value = c
    if (!c) say(`올리지 못했습니다: ${e?.message || '알 수 없는 오류'}`, true)
  } finally {
    uploading.value = false
  }
  loadPlans()
}

// 엑셀에서 Ctrl+C → 이 화면 아무 곳에서 Ctrl+V → 계획 시트로 (글자 입력 칸 안은 시트가 직접 받음)
function onPaste(e) {
  if (!canUpload.value || uploading.value || isTypingTarget(e.target)) return
  const text = e.clipboardData?.getData('text/plain') || ''
  if (!text.trim() || !sheet.value) return
  e.preventDefault()
  say('')
  sheet.value.loadText(text)
}
async function uploadSheet(rows) {
  await onFile(sheetFile(rows), `계획 시트 · ${rows.length}행`)
  checkFromSheet.value = !!check.value
}
const sheetErrors = computed(() => (checkFromSheet.value && check.value?.errors) || [])

// 같은 계획이 이미 발행됐는지 (목록 기준)
const releasedAlready = computed(() => {
  const id = check.value?.planId
  return (
    !!id &&
    plans.value.some((p) => p.planId === id && (p.status === 'RELEASED' || p.status === 'DONE'))
  )
})

function askRelease(planId) {
  if (!canUpload.value || !planId) return
  confirmId.value = planId
}
async function doRelease() {
  const id = confirmId.value
  if (!id || releasing.value) return
  releasing.value = true
  try {
    await releasePlan(id)
    say(`${id} 계획을 발행했습니다.`)
    if (check.value?.planId === id) check.value = null
    confirmId.value = null
    await loadPlans()
  } catch (e) {
    say(
      e?.status === 409
        ? `${id}는 이미 발행된 계획입니다.`
        : `발행하지 못했습니다: ${e?.message || '알 수 없는 오류'}`,
      true,
    )
    confirmId.value = null
  } finally {
    releasing.value = false
  }
}

function downloadTemplate() {
  downloadText(TEMPLATE_FILENAME, planTemplateCsv())
}

onMounted(() => {
  loadPlans()
  document.addEventListener('paste', onPaste)
})
onBeforeUnmount(() => document.removeEventListener('paste', onPaste))
</script>

<template>
  <div class="pv-page">
    <header class="page-head">
      <h1>투입 계획</h1>
      <span v-if="loadedAt" class="asof mono">기준 시각 {{ hms(loadedAt) }}</span>
      <dl class="sum" data-test="summary">
        <div>
          <dt>진행 중 계획</dt>
          <dd class="mono">{{ summary.inProgress }}</dd>
        </div>
        <div>
          <dt>발행</dt>
          <dd class="mono">{{ summary.released }}</dd>
        </div>
        <div>
          <dt>계획 대수</dt>
          <dd class="mono">{{ summary.total }}대</dd>
        </div>
        <div title="서버가 진행률을 보내면 채워집니다">
          <dt>계획 투입</dt>
          <dd class="mono">{{ dash(summary.input) }}</dd>
        </div>
        <div title="서버가 진행률을 보내면 채워집니다">
          <dt>계획 완료</dt>
          <dd class="mono">{{ dash(summary.done) }}</dd>
        </div>
        <div>
          <dt>검증 대기</dt>
          <dd class="mono">{{ summary.validated }}</dd>
        </div>
      </dl>
      <button type="button" class="pv-btn" data-test="template" @click="downloadTemplate">
        CSV 양식 내려받기
      </button>
    </header>

    <p class="info">
      열 이름은 정확히 <span class="mono">{{ PLAN_COLUMNS.join(', ') }}</span> 입니다. 사양(spec)은
      기준정보 사양 시트에 있어야 하고, 수량(qty)은 1 이상 정수, 순번(seq)은 겹치면 안 됩니다. 틀린
      행이 하나라도 있으면 발행할 수 없습니다. 같은 파일을 두 번 올려도 계획은 하나입니다.
    </p>
    <p v-if="!canUpload" class="info ro" data-test="read-only">
      조회 전용입니다. 올리기·발행은 관제 요원과 관리자만 할 수 있습니다.
    </p>
    <p v-if="message" class="msg" :class="{ bad: messageBad }" role="status" data-test="message">
      {{ message }}
    </p>

    <section v-if="canUpload" class="pv-card" aria-label="계획 올리기" data-test="upload">
      <header class="pv-card-head">
        <h2>계획 올리기</h2>
        <span class="sub"
          >칸에 바로 적거나 엑셀 표를 붙여 넣고 [검증하기] · 발행은 검증 뒤 [발행]</span
        >
      </header>
      <div class="pv-card-body">
        <p class="paste-hint" data-test="paste-hint">
          엑셀에서 계획 표를 골라 <kbd>Ctrl</kbd>+<kbd>C</kbd> → 시트 칸을 누르고
          <kbd>Ctrl</kbd>+<kbd>V</kbd>. 머리줄(열 이름)까지 복사하면 열 순서가 달라도 맞춰 넣습니다.
          <b class="star">*</b> 표시 열은 꼭 적어야 합니다.
        </p>
        <PlanSheet ref="sheet" :errors="sheetErrors" :busy="uploading" @upload="uploadSheet" />
        <PlanFileDrop
          compact
          :disabled="uploading"
          :label="uploading ? '검증하는 중…' : 'CSV 파일로 올리기 — 끌어다 놓거나 눌러서 고르세요'"
          @file="onFile"
        />
      </div>
    </section>

    <PlanCheckResult
      v-if="check"
      :check="check"
      :file-name="fileName"
      :can-release="canUpload"
      :released-already="releasedAlready"
      @release="askRelease"
      @clear="check = null"
    />

    <PlanList
      :plans="plans"
      :loading="plansLoading"
      :error="plansError"
      :can-release="canUpload"
      @release="askRelease"
      @reload="loadPlans"
    />

    <ConfirmDialog
      :open="!!confirmId"
      title="계획 발행"
      confirm-text="발행"
      :busy="releasing"
      @confirm="doRelease"
      @cancel="confirmId = null"
    >
      <p class="dlg-text">
        <b class="mono">{{ confirmId }}</b> 계획을 발행합니다.
      </p>
      <p class="dlg-text sub">
        발행하면 FMS와 생산 시뮬레이터로 보내져 투입이 시작됩니다. 발행한 계획은 다시 발행할 수
        없습니다.
      </p>
    </ConfirmDialog>
  </div>
</template>

<style scoped>
.pv-page {
  height: calc(100vh - var(--header-h, 48px));
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 12px;
  max-width: 1200px;
  margin: 0 auto;
  padding: 16px 24px 32px;
  background: transparent;
}
.page-head {
  display: flex;
  align-items: center;
  gap: 12px;
}
.page-head h1 {
  margin: 0;
  font-size: var(--fs-xl);
  font-weight: 600;
}
.asof {
  color: var(--text-3);
  font-size: var(--fs-sm);
}
.sum {
  display: flex;
  flex-wrap: wrap;
  margin: 0 auto 0 8px;
}
.sum > div {
  display: flex;
  gap: 6px;
  padding: 0 12px;
  border-left: 1px solid var(--line);
  font-size: var(--fs-sm);
}
.sum dt {
  color: var(--text-2);
}
.sum dd {
  margin: 0;
  font-weight: 600;
}
.info {
  margin: 0;
  color: var(--text-2);
  font-size: var(--fs-sm);
  line-height: 1.6;
}
.info.ro {
  color: var(--text);
}
.msg {
  margin: 0;
  padding: 8px 12px;
  border-left: 3px solid var(--text-2);
  background: var(--surface);
  font-size: var(--fs-md);
}
.msg.bad {
  border-left-color: var(--critical);
  background: var(--critical-bg);
  color: var(--critical);
}
.paste-hint {
  margin: 0;
  color: var(--text-2);
  font-size: var(--fs-sm);
  line-height: 1.6;
}
.paste-hint .star {
  color: var(--critical);
}
.paste-hint kbd {
  padding: 0 4px;
  border: 1px solid var(--line-strong);
  border-radius: 2px;
  background: var(--surface-2);
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
}
.dlg-text {
  margin: 0 0 6px;
}
.dlg-text.sub {
  color: var(--text-2);
  font-size: var(--fs-sm);
}
</style>
