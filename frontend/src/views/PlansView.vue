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
import { useControlLocale } from '@/domain/controlLocale'
import '@/components/plans/plans.css'

const session = useSessionStore()
const { t } = useControlLocale()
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
    plansError.value = `${t('계획 목록을 불러오지 못했습니다', 'Could not load the plan list', '計画一覧を読み込めませんでした', '无法加载计划列表')}: ${e?.message || t('알 수 없는 오류', 'Unknown error', '不明なエラー', '未知错误')}`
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
      t(
        'CSV 파일만 올릴 수 있습니다. 엑셀 표는 복사(Ctrl+C)해 위 계획 시트에 붙여 넣으세요(Ctrl+V).',
        'Only CSV files can be uploaded. Copy the Excel table (Ctrl+C) and paste it into the plan sheet above (Ctrl+V).',
        'アップロードできるのはCSVファイルのみです。Excel表をコピー（Ctrl+C）して上の計画シートに貼り付けてください（Ctrl+V）。',
        '只能上传CSV文件。请复制Excel表格（Ctrl+C）并粘贴到上方计划表中（Ctrl+V）。',
      ),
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
    if (!c)
      say(
        `${t('올리지 못했습니다', 'Upload failed', 'アップロードできませんでした', '上传失败')}: ${e?.message || t('알 수 없는 오류', 'Unknown error', '不明なエラー', '未知错误')}`,
        true,
      )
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
  await onFile(
    sheetFile(rows),
    `${t('계획 시트', 'Plan sheet', '計画シート', '计划表')} · ${rows.length}${t('행', ' rows', '行', '行')}`,
  )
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
    say(
      t(
        `${id} 계획을 발행했습니다.`,
        `Plan ${id} was released.`,
        `計画${id}を発行しました。`,
        `计划${id}已发布。`,
        `Đã phát hành kế hoạch ${id}.`,
      ),
    )
    if (check.value?.planId === id) check.value = null
    confirmId.value = null
    await loadPlans()
  } catch (e) {
    say(
      e?.status === 409
        ? t(
            `${id}는 이미 발행된 계획입니다.`,
            `Plan ${id} has already been released.`,
            `計画${id}はすでに発行されています。`,
            `计划${id}已发布。`,
            `Kế hoạch ${id} đã được phát hành trước đó.`,
          )
        : `${t('발행하지 못했습니다', 'Release failed', '発行できませんでした', '发布失败')}: ${e?.message || t('알 수 없는 오류', 'Unknown error', '不明なエラー', '未知错误')}`,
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
  <div class="pv-page pl-page">
    <header class="page-head">
      <div class="title">
        <h1>{{ t('투입 계획', 'Production plans', '投入計画', '投产计划') }}</h1>
        <span v-if="loadedAt" class="asof"
          >{{ t('기준 시각', 'As of', '基準時刻', '截至') }}
          <span class="mono">{{ hms(loadedAt) }}</span></span
        >
      </div>
      <dl class="sum" data-test="summary">
        <div>
          <dt>{{ t('진행 중 계획', 'Active plans', '進行中の計画', '进行中的计划') }}</dt>
          <dd class="mono">{{ summary.inProgress }}</dd>
        </div>
        <div>
          <dt>{{ t('발행', 'Released', '発行済み', '已发布') }}</dt>
          <dd class="mono">{{ summary.released }}</dd>
        </div>
        <div>
          <dt>{{ t('계획 대수', 'Planned vehicles', '計画台数', '计划车辆数') }}</dt>
          <dd class="mono">{{ summary.total }}{{ t('대', ' vehicles', '台', '辆') }}</dd>
        </div>
        <div
          :title="
            t(
              '서버가 진행률을 보내면 채워집니다',
              'Filled when the server reports progress',
              'サーバーが進捗を送信すると表示されます',
              '服务器发送进度后显示',
            )
          "
        >
          <dt>{{ t('계획 투입', 'Input', '投入', '投入') }}</dt>
          <dd class="mono">{{ dash(summary.input) }}</dd>
        </div>
        <div
          :title="
            t(
              '서버가 진행률을 보내면 채워집니다',
              'Filled when the server reports progress',
              'サーバーが進捗を送信すると表示されます',
              '服务器发送进度后显示',
            )
          "
        >
          <dt>{{ t('계획 완료', 'Completed', '完了', '完成') }}</dt>
          <dd class="mono">{{ dash(summary.done) }}</dd>
        </div>
        <div>
          <dt>{{ t('검증 대기', 'Validated', '検証待ち', '待验证') }}</dt>
          <dd class="mono">{{ summary.validated }}</dd>
        </div>
      </dl>
    </header>

    <div class="bar">
      <span class="bar-note">{{
        t(
          '계획 시트에 적거나 CSV를 올려 검증한 뒤 발행합니다',
          'Enter plans in the sheet or upload a CSV, validate, then publish.',
          '計画シートに入力するかCSVをアップロードして検証し、発行します。',
          '在计划表中填写或上传CSV，验证后发布。',
          'Nhập vào bảng kế hoạch hoặc tải CSV lên, kiểm tra rồi phát hành.',
        )
      }}</span>
      <button type="button" class="pv-btn right" data-test="template" @click="downloadTemplate">
        {{
          t(
            '투입 계획 양식 내려받기 (CSV)',
            'Download production plan template (CSV)',
            '投入計画テンプレートをダウンロード（CSV）',
            '下载投产计划模板（CSV）',
            'Tải mẫu kế hoạch đầu vào (CSV)',
          )
        }}
      </button>
    </div>

    <p class="info">
      {{ t('열 이름은 정확히', 'Column names must be exactly', '列名は正確に', '列名必须为') }}
      <span class="mono">{{ PLAN_COLUMNS.join(', ') }}</span
      >.
      {{
        t(
          '사양(spec)은 기준정보 사양 시트에 있어야 하고, 수량(qty)은 1 이상 정수, 순번(seq)은 겹치면 안 됩니다. 틀린 행이 하나라도 있으면 발행할 수 없습니다. 같은 파일을 두 번 올려도 계획은 하나입니다.',
          'The spec must exist in master data, qty must be a positive integer, and seq values must be unique. A plan cannot be released if any row is invalid. Uploading the same file twice still creates one plan.',
          'specは基準情報に存在し、qtyは1以上の整数、seqは重複できません。不正な行がある計画は発行できません。同じファイルを再度アップロードしても計画は1件です。',
          'spec必须存在于基础数据中，qty必须为大于等于1的整数，seq不得重复。存在错误行时无法发布。同一文件重复上传仍只有一个计划。',
        )
      }}
    </p>
    <p v-if="!canUpload" class="info ro" data-test="read-only">
      {{
        t(
          '조회 전용입니다. 올리기·발행은 관제 요원과 관리자만 할 수 있습니다.',
          'Read only. Only operators and administrators can upload and release plans.',
          '参照専用です。アップロードと発行はオペレーターと管理者のみ行えます。',
          '当前为只读。仅操作员和管理员可以上传及发布计划。',
        )
      }}
    </p>
    <p v-if="message" class="msg" :class="{ bad: messageBad }" role="status" data-test="message">
      {{ message }}
    </p>

    <div class="pl-body">
      <section
        v-if="canUpload"
        class="pv-card"
        :aria-label="t('계획 올리기', 'Upload plan', '計画をアップロード', '上传计划')"
        data-test="upload"
      >
        <header class="pv-card-head">
          <h2>{{ t('계획 올리기', 'Upload plan', '計画をアップロード', '上传计划') }}</h2>
          <span class="sub">{{
            t(
              '칸에 바로 적거나 엑셀 표를 붙여 넣고 [검증하기] · 발행은 검증 뒤 [발행]',
              'Enter values or paste an Excel table, then select [Validate]. After validation, select [Release].',
              'セルに入力またはExcel表を貼り付けて［検証］を選択し、検証後に［発行］します。',
              '直接输入或粘贴Excel表格后点击“验证”，验证后点击“发布”。',
            )
          }}</span>
        </header>
        <div class="pv-card-body">
          <p class="paste-hint" data-test="paste-hint">
            {{
              t(
                '엑셀에서 계획 표를 골라',
                'Select the plan table in Excel',
                'Excelで計画表を選択し',
                '在Excel中选择计划表',
              )
            }}
            <kbd>Ctrl</kbd>+<kbd>C</kbd> →
            {{
              t(
                '시트 칸을 누르고',
                'select a sheet cell and press',
                'シートのセルを選択して',
                '点击表格单元格后按',
              )
            }}
            <kbd>Ctrl</kbd>+<kbd>V</kbd>.
            {{
              t(
                '머리줄(열 이름)까지 복사하면 열 순서가 달라도 맞춰 넣습니다.',
                'Include the header row to map columns in any order.',
                'ヘッダー行を含めると列順が異なっても対応します。',
                '包含表头时可自动匹配不同列顺序。',
                'Gồm cả dòng tiêu đề để ghép cột theo bất kỳ thứ tự nào.',
              )
            }}
            <b class="star">*</b>
            {{
              t(
                '표시 열은 꼭 적어야 합니다.',
                'Fields marked are required.',
                '印の列は必須です。',
                '标记的列为必填项。',
                'Các cột có dấu * là bắt buộc.',
              )
            }}
          </p>
          <PlanSheet ref="sheet" :errors="sheetErrors" :busy="uploading" @upload="uploadSheet" />
          <PlanFileDrop
            compact
            :disabled="uploading"
            :label="
              uploading
                ? t('검증하는 중…', 'Validating…', '検証中…', '正在验证…')
                : t(
                    'CSV 파일로 올리기 — 끌어다 놓거나 눌러서 고르세요',
                    'Upload CSV — drop or select a file',
                    'CSVをアップロード — ドロップまたは選択',
                    '上传CSV — 拖放或选择文件',
                  )
            "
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
    </div>

    <ConfirmDialog
      :open="!!confirmId"
      :title="t('계획 발행', 'Release plan', '計画を発行', '发布计划')"
      :confirm-text="t('발행', 'Release', '発行', '发布')"
      :busy="releasing"
      @confirm="doRelease"
      @cancel="confirmId = null"
    >
      <p class="dlg-text">
        <b class="mono">{{ confirmId }}</b>
        {{ t('계획을 발행합니다.', 'will be released.', 'を発行します。', '将被发布。') }}
      </p>
      <p class="dlg-text sub">
        {{
          t(
            '발행하면 FMS와 생산 시뮬레이터로 보내져 투입이 시작됩니다. 발행한 계획은 다시 발행할 수 없습니다.',
            'Releasing sends the plan to the FMS and production simulator and starts input. A released plan cannot be released again.',
            '発行するとFMSと生産シミュレーターに送信され、投入が開始されます。発行済みの計画は再発行できません。',
            '发布后计划将发送至FMS和生产模拟器并开始投入。已发布的计划无法再次发布。',
          )
        }}
      </p>
    </ConfirmDialog>
  </div>
</template>

<style scoped>
/* 목업(작업지시서) 틀: 헤더 아래 전체 폭, 흰 띠(머리·바·안내)와 12px 간격 본문 */
.pl-page {
  height: calc(100vh - var(--header-h, 48px));
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  background: var(--surface-2);
}
.pl-page > * {
  flex: none;
}
.page-head {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 6px 32px;
  padding: 14px 16px 10px;
  background: var(--surface);
  border-bottom: 1px solid var(--line);
}
.title {
  display: flex;
  align-items: baseline;
  gap: 12px;
}
.page-head h1 {
  margin: 0;
  font-size: var(--fs-xl);
  font-weight: 600;
  letter-spacing: -0.01em;
}
.asof {
  color: var(--text-3);
  font-size: var(--fs-sm);
}
.sum {
  display: flex;
  flex-wrap: wrap;
  margin: 0;
}
.sum > div {
  display: flex;
  align-items: baseline;
  gap: 6px;
  padding: 0 14px;
  border-left: 1px solid var(--line);
  font-size: var(--fs-sm);
}
.sum > div:first-child {
  padding-left: 0;
  border-left: 0;
}
.sum dt {
  color: var(--text-2);
}
.sum dd {
  margin: 0;
  font-weight: 600;
}
.bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 12px;
  padding: 8px 16px;
  background: var(--surface);
  border-bottom: 1px solid var(--line);
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.bar .right {
  margin-left: auto;
}
.info {
  margin: 0;
  padding: 6px 16px;
  background: var(--surface);
  border-bottom: 1px solid var(--line);
  color: var(--text-2);
  font-size: var(--fs-sm);
  line-height: 1.5;
}
.info.ro {
  color: var(--text);
}
.msg {
  margin: 0;
  padding: 6px 16px;
  border-bottom: 1px solid var(--line);
  border-left: 3px solid var(--text-2);
  background: var(--surface-3);
  font-size: var(--fs-sm);
}
.msg.bad {
  border-left-color: var(--critical);
  background: var(--critical-bg);
  color: var(--critical);
}
.pl-body {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 12px 16px 24px;
}
/* 카드 머리 (목업 .mv-card-head) · 표 머리는 흰 바탕 */
.pl-page :deep(.pv-card) {
  min-width: 0;
}
.pl-page :deep(.pv-card-head) {
  flex-wrap: wrap;
  gap: 4px 12px;
  min-height: 38px;
  padding: 6px 12px;
  font-size: var(--fs-sm);
}
.pl-page :deep(.pv-card-head h2) {
  font-size: var(--fs-md);
}
.pl-page :deep(.pv-card-body) {
  padding: 12px;
}
.pl-page :deep(.pv-card th) {
  background: var(--surface);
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
