<script setup>
// 기준정보 탭: 시트 보기 · Excel 내보내기(서버만) · Excel 올리기 · 버전 목록
// 올리기는 16개 시트를 통째로 반영한다. 실패하면 시트·행·열·이유 표를 보여 주고 아무것도 바뀌지 않는다.
import { computed, ref } from 'vue'
import { canExport, exportWorkbook, importWorkbook } from '@/api/masterAdmin'
import { SHEET_KEYS, SHEET_NAME } from '@/domain/master/sheetDefs'
import { mdhm } from '@/components/control/format'
import ConfirmDialog from '@/components/plans/ConfirmDialog.vue'
import MasterPreview from './MasterPreview.vue'
import '@/components/plans/plans.css'
import './admin.css'

const props = defineProps({
  sheets: { type: Object, default: null },
  versions: { type: Array, default: () => [] },
  versionsError: { type: String, default: '' },
})
const emit = defineEmits(['applied'])

const SOURCE_LABEL = { EDIT: '화면 수정', IMPORT: 'Excel 올리기', FILE: '파일' }

const sheetKeys = computed(() => SHEET_KEYS.filter((k) => props.sheets?.[k]))
const current = ref('agvs')
const body = computed(() => props.sheets?.[current.value] ?? null)
const show = (v) => (v === null || v === undefined || v === '' ? '' : v)

/* ───────── 내보내기 ───────── */
const exportable = canExport()
const exporting = ref(false)
const message = ref('')
const messageBad = ref(false)
function say(t, bad = false) {
  message.value = t
  messageBad.value = bad
}

async function onExport() {
  if (exporting.value) return
  exporting.value = true
  say('')
  try {
    const { blob, filename } = await exportWorkbook()
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = filename
    document.body.appendChild(a)
    a.click()
    a.remove()
    setTimeout(() => URL.revokeObjectURL(url), 1000)
  } catch (e) {
    say(`내보내지 못했습니다: ${e?.message || '알 수 없는 오류'}`, true)
  } finally {
    exporting.value = false
  }
}

/* ───────── 올리기 ───────── */
const fileInput = ref(null)
const picked = ref(null)
const importing = ref(false)
const importErrors = ref([])

function onPick(e) {
  const f = e.target.files?.[0]
  e.target.value = ''
  if (!f) return
  importErrors.value = []
  say('')
  picked.value = f
}

async function doImport() {
  const f = picked.value
  if (!f || importing.value) return
  importing.value = true
  try {
    const r = await importWorkbook(f)
    emit('applied', { ...r, text: `${f.name} 올림` })
    importErrors.value = []
  } catch (e) {
    importErrors.value = e?.status === 400 ? (e.errors ?? []) : []
    if (e?.status === 404 || e?.status === 405)
      say(`서버에 아직 올리기 기능이 없습니다 (T3-24 진행 중): ${e.message}`, true)
    else
      say(
        `올리지 못했습니다: ${e?.message || '알 수 없는 오류'}. 기준정보는 바뀌지 않았습니다.`,
        true,
      )
  } finally {
    importing.value = false
    picked.value = null
  }
}
</script>

<template>
  <div class="ms">
    <p
      v-if="message"
      class="ad-msg"
      :class="{ bad: messageBad }"
      role="status"
      data-test="ms-message"
    >
      {{ message }}
    </p>

    <MasterPreview :sheets="sheets" @applied="(r) => emit('applied', r)" />

    <section class="pv-card" aria-label="Excel">
      <header class="pv-card-head">
        <h2>Excel</h2>
        <span class="sub"
          >16개 시트를 통째로 내려받고 올립니다. 올리면 전체를 검사하고, 틀린 곳이 하나라도 있으면
          반영하지 않습니다.</span
        >
      </header>
      <div class="pv-card-body">
        <div class="ad-tools">
          <button
            type="button"
            class="pv-btn"
            data-test="export"
            :disabled="!exportable || exporting"
            :title="
              exportable ? '' : '가짜 데이터 모드에서는 내보낼 수 없습니다 (서버 모드에서 사용)'
            "
            @click="onExport"
          >
            {{ exporting ? '만드는 중…' : 'Excel 내보내기' }}
          </button>
          <button
            type="button"
            class="pv-btn primary"
            data-test="import"
            :disabled="importing"
            @click="fileInput?.click()"
          >
            {{ importing ? '검사하는 중…' : 'Excel 올리기' }}
          </button>
          <input
            ref="fileInput"
            type="file"
            accept=".xlsx,application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            hidden
            data-test="import-file"
            @change="onPick"
          />
          <span v-if="!exportable" class="ad-dim"
            >가짜 모드: 내보내기 없음, 올리기는 버전만 올림</span
          >
        </div>
        <div v-if="importErrors.length" data-test="import-errors">
          <p class="ad-err">틀린 곳 {{ importErrors.length }}개 (반영하지 않음)</p>
          <div class="ad-scroll errs">
            <table>
              <thead>
                <tr>
                  <th scope="col">시트</th>
                  <th scope="col" class="r">행</th>
                  <th scope="col">열</th>
                  <th scope="col">이유</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="(e, i) in importErrors" :key="i">
                  <td>{{ SHEET_NAME[e.sheet] ?? e.sheet ?? '—' }}</td>
                  <td class="r mono">{{ e.row ?? '—' }}</td>
                  <td class="mono">{{ e.field || '—' }}</td>
                  <td class="wrap">{{ e.reason }}</td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>
      </div>
    </section>

    <div class="cols">
      <section class="pv-card ad-card" aria-label="시트 보기">
        <header class="pv-card-head">
          <h2>시트</h2>
          <select
            v-model="current"
            class="ad-select"
            aria-label="시트 고르기"
            data-test="sheet-select"
          >
            <option v-for="k in sheetKeys" :key="k" :value="k">
              {{ SHEET_NAME[k] ?? k }} ({{ k }})
            </option>
          </select>
          <span v-if="body" class="sub">{{ body.rows.length }}행</span>
          <span class="sub pv-right">보기 전용 · AGV·설비는 각 탭에서 고칩니다</span>
        </header>
        <div class="ad-scroll">
          <table v-if="body" data-test="sheet-table">
            <thead>
              <tr>
                <th v-for="c in body.columns" :key="c" scope="col" class="mono">{{ c }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="(r, i) in body.rows" :key="i">
                <td v-for="c in body.columns" :key="c">{{ show(r[c]) }}</td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>

      <section class="pv-card ad-card" aria-label="버전" data-test="versions">
        <header class="pv-card-head">
          <h2>버전</h2>
          <span v-if="versions.length" class="sub">지금 v{{ versions[0].version }}</span>
        </header>
        <p v-if="versionsError" class="ad-msg bad vmsg">{{ versionsError }}</p>
        <div class="ad-scroll">
          <table>
            <thead>
              <tr>
                <th scope="col" class="r">버전</th>
                <th scope="col">시각</th>
                <th scope="col">방법</th>
                <th scope="col">내용</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="v in versions" :key="v.version" data-test="version-row">
                <td class="r mono">v{{ v.version }}</td>
                <td class="mono">{{ v.appliedAt ? mdhm(v.appliedAt) : '—' }}</td>
                <td>{{ SOURCE_LABEL[v.source] ?? v.source }}</td>
                <td class="wrap">
                  {{ v.summary }}
                  <span v-if="v.appliedBy" class="ad-dim mono">· {{ v.appliedBy }}</span>
                </td>
              </tr>
              <tr v-if="!versions.length && !versionsError">
                <td colspan="4" class="dim">버전이 없습니다</td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>
    </div>

    <ConfirmDialog
      :open="!!picked"
      title="Excel 올리기"
      confirm-text="올리기"
      :busy="importing"
      @confirm="doImport"
      @cancel="picked = null"
    >
      <p class="dlg-text">
        <b>{{ picked?.name }}</b
        >로 기준정보 전체를 바꿉니다.
      </p>
      <p class="dlg-text sub">
        검사를 통과하면 새 버전이 되고 FMS·시뮬레이터·화면이 다시 읽습니다. 진행 중인 작업은 옛
        값으로 끝납니다.
      </p>
    </ConfirmDialog>
  </div>
</template>

<style scoped>
.ms {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.cols {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 380px;
  gap: 12px;
  align-items: start;
}
.errs {
  max-height: 240px;
  min-height: 0;
}
.vmsg {
  margin: 10px 14px 0;
}
.dlg-text {
  margin: 0 0 6px;
}
.dlg-text.sub {
  color: var(--text-2);
  font-size: var(--fs-sm);
}
@media (max-width: 1000px) {
  .cols {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
