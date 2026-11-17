<script setup>
// 기준정보 미리보기 (T3-40, 목업 FE-MST-01·04)
// - 핵심 수치 (지금 → 올린 값)
// - JSON 파일 올리기: 지금 기준정보에 올린 시트만 덮어 검사·배치를 미리 본다. 반영은 하지 않는다
//   (서버 반영은 Excel 올리기. Excel 미리보기는 서버 검증 전용 API가 생기면 붙인다)
// - 2D 배치 평면: 올린 것(적용 전) / 지금
import { computed, ref, shallowRef } from 'vue'
import { buildLayout } from '@/domain/master/adapter'
import { validateMaster } from '@/domain/master/validate'
import { SHEET_NAME } from '@/domain/master/sheetDefs'
import { OPTIONAL_SHEETS } from '@/api/masterData'
import { masterStats, mergeSheets, nodeBreakdown, parseSheetFiles } from '@/domain/master/preview'
import { applyMasterJson, canApplyJson } from '@/api/masterAdmin'
import LayoutPlan from './LayoutPlan.vue'

const props = defineProps({
  sheets: { type: Object, default: null },
})
const emit = defineEmits(['applied'])

// ---- 적용 (가짜 모드 시연, T3-50). 서버 모드는 Excel 올리기로만 반영
const applicable = canApplyJson()
const applying = ref(false)
const applyError = ref('')
async function onApply() {
  const u = upload.value
  if (!applicable || !u?.keys.length || u.errors.length || applying.value) return
  applying.value = true
  applyError.value = ''
  try {
    const r = await applyMasterJson(u.sheets, u.keys)
    upload.value = null
    emit('applied', {
      ...r,
      text: `JSON 적용 (${u.keys.map((k) => SHEET_NAME[k] ?? k).join(', ')})`,
    })
  } catch (e) {
    applyError.value = `적용하지 못했습니다: ${
      e?.errors?.length
        ? e.errors.map((x) => x.reason).join(' / ')
        : e?.message || '알 수 없는 오류'
    }`
  } finally {
    applying.value = false
  }
}

function layoutOf(sheets) {
  try {
    return sheets ? buildLayout(sheets) : null
  } catch {
    return null
  }
}
const curLayout = computed(() => layoutOf(props.sheets))
const curStats = computed(() => masterStats(curLayout.value, props.sheets))

// ---- 올린 JSON
const fileInput = ref(null)
const upload = shallowRef(null) // { keys, sheets(합친 것), layout, errors, warnings, skipped }
const reading = ref(false)

// files: File 목록 (테스트는 { name, text() } 모양이면 됨)
async function readFiles(files) {
  if (!files.length) return
  reading.value = true
  try {
    const texts = await Promise.all(
      files.map(async (f) => ({ name: f.name, text: await f.text() })),
    )
    const { sheets: up, skipped } = parseSheetFiles(texts)
    const keys = Object.keys(up)
    const merged = mergeSheets(props.sheets, up)
    const { errors, warnings } = keys.length
      ? validateMaster(merged, { optional: OPTIONAL_SHEETS, strict: false })
      : { errors: [], warnings: [] }
    upload.value = {
      keys,
      sheets: merged,
      layout: keys.length ? layoutOf(merged) : null,
      errors,
      warnings,
      skipped,
    }
  } finally {
    reading.value = false
  }
}
function onPick(e) {
  const files = [...(e.target.files || [])]
  e.target.value = ''
  return readFiles(files)
}
function clearUpload() {
  upload.value = null
}
defineExpose({ readFiles })

const upStats = computed(() =>
  upload.value?.layout ? masterStats(upload.value.layout, upload.value.sheets) : null,
)
const rows = computed(() =>
  curStats.value.map((s, i) => ({ ...s, next: upStats.value ? upStats.value[i].value : null })),
)
function nodeText(layout) {
  const n = nodeBreakdown(layout)
  const z = layout?.ZONES?.length ?? 0
  const e = layout?.EDGES?.length ?? 0
  return `구역 ${z} · 노드 ${n.total} (차체 ${n.body} · 부품 ${n.part}) · 간선 ${e}`
}
</script>

<template>
  <section class="pv-card" aria-label="핵심 수치" data-test="master-stats">
    <header class="pv-card-head">
      <h2>핵심 수치</h2>
      <span class="sub">지금 3D가 쓰는 값<template v-if="upStats"> → 올린 기준정보</template></span>
    </header>
    <div class="stats">
      <div v-for="s in rows" :key="s.key" class="stat" :data-test="`stat-${s.key}`">
        <div class="lbl">{{ s.label }}</div>
        <div class="val mono">{{ s.value }}</div>
        <div
          v-if="s.next != null"
          class="next mono"
          :class="{ changed: s.next !== s.value }"
          data-test="stat-next"
        >
          → {{ s.next }}
        </div>
      </div>
    </div>
  </section>

  <section class="pv-card" aria-label="JSON 미리보기" data-test="json-preview">
    <header class="pv-card-head">
      <h2>JSON으로 미리보기</h2>
      <span class="sub"
        >팀 <span class="mono">docs/design/master-data</span> 형식(zones.json …). 올린 시트만 바꿔
        검사·배치를 미리 봅니다.
        <template v-if="applicable"
          >가짜 모드에서는 [적용]으로 3D까지 바꿔 볼 수 있습니다(새로 고치면 원래대로).</template
        >
        <template v-else><b>반영하지 않습니다</b> (반영은 Excel 올리기)</template></span
      >
    </header>
    <div class="pv-card-body">
      <div class="ad-tools">
        <button
          type="button"
          class="pv-btn"
          data-test="json-pick"
          :disabled="reading"
          @click="fileInput?.click()"
        >
          {{ reading ? '읽는 중…' : 'JSON 파일 고르기 (여러 개)' }}
        </button>
        <input
          ref="fileInput"
          type="file"
          accept=".json,application/json"
          multiple
          hidden
          data-test="json-file"
          @change="onPick"
        />
        <button
          v-if="applicable && upload?.keys.length"
          type="button"
          class="pv-btn primary"
          data-test="json-apply"
          :disabled="!!upload.errors.length || applying"
          :title="upload.errors.length ? '틀린 곳을 고쳐야 적용할 수 있습니다' : ''"
          @click="onApply"
        >
          {{ applying ? '적용하는 중…' : '적용' }}
        </button>
        <button
          v-if="upload"
          type="button"
          class="pv-btn"
          data-test="json-clear"
          @click="clearUpload"
        >
          올린 것 버리기
        </button>
      </div>
      <p v-if="applyError" class="ad-err" role="alert" data-test="json-apply-error">
        {{ applyError }}
      </p>
      <template v-if="upload">
        <p class="ad-dim" data-test="json-summary">
          올린 시트 {{ upload.keys.length }}개<template v-if="upload.keys.length">
            ({{ upload.keys.map((k) => SHEET_NAME[k] ?? k).join(', ') }})</template
          >
          · 나머지는 지금 값
        </p>
        <ul v-if="upload.skipped.length" class="skip" data-test="json-skipped">
          <li v-for="s in upload.skipped" :key="s.name">
            <span class="mono">{{ s.name }}</span> — {{ s.reason }}
          </li>
        </ul>
        <p v-if="upload.keys.length && !upload.errors.length" class="ok" data-test="json-ok">
          검사 통과 (경고 {{ upload.warnings.length }}개)
        </p>
        <div v-if="upload.errors.length" data-test="json-errors">
          <p class="ad-err">틀린 곳 {{ upload.errors.length }}개</p>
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
                <tr v-for="(e, i) in upload.errors" :key="i">
                  <td>{{ SHEET_NAME[e.sheet] ?? e.sheet ?? '—' }}</td>
                  <td class="r mono">{{ e.row ?? '—' }}</td>
                  <td class="mono">{{ e.field || '—' }}</td>
                  <td class="wrap">{{ e.message }}</td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>
      </template>
    </div>
  </section>

  <div class="plans">
    <section
      v-if="upload?.keys.length"
      class="pv-card"
      aria-label="올린 배치"
      data-test="plan-upload"
    >
      <header class="pv-card-head">
        <h2>올린 기준정보 배치 (적용 전)</h2>
        <span class="sub">{{ nodeText(upload.layout) }}</span>
      </header>
      <div class="pv-card-body"><LayoutPlan :layout="upload.layout" /></div>
    </section>
    <section class="pv-card" aria-label="지금 배치" data-test="plan-current">
      <header class="pv-card-head">
        <h2>지금 배치</h2>
        <span class="sub">{{ nodeText(curLayout) }}</span>
      </header>
      <div class="pv-card-body"><LayoutPlan :layout="curLayout" /></div>
    </section>
  </div>
</template>

<style scoped>
.stats {
  display: grid;
  grid-template-columns: repeat(7, minmax(0, 1fr));
}
.stat {
  padding: 10px 14px;
  border-left: 1px solid var(--line);
}
.stat:first-child {
  border-left: 0;
}
.lbl {
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.val {
  margin-top: 4px;
  font-size: 22px;
  font-weight: 600;
}
.next {
  font-size: var(--fs-sm);
  color: var(--text-3);
}
.next.changed {
  color: var(--warning);
  font-weight: 600;
}
.plans {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(420px, 1fr));
  gap: 12px;
}
.skip {
  margin: 4px 0;
  padding-left: 18px;
  color: var(--warning);
  font-size: var(--fs-sm);
}
.ok {
  margin: 6px 0 0;
  color: var(--text-2);
  font-size: var(--fs-sm);
}
@media (max-width: 900px) {
  .stats {
    grid-template-columns: repeat(4, minmax(0, 1fr));
  }
}
</style>
