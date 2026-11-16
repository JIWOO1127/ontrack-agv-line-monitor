<script setup>
// AGV·설비 탭: 표 → [추가]·[수정]은 옆 패널 폼, [삭제]는 확인창 (docs/api/master-data-admin.md 6장).
// 저장·삭제가 되면 applied({version, ...})를 올려 보내고, 화면(AdminView)이 기준정보를 다시 읽는다.
import { computed, ref, watch } from 'vue'
import { addRow, deleteRow, updateRow } from '@/api/masterAdmin'
import { EDITABLE_SHEETS, fieldsOf, keyOf } from '@/domain/master/adminFields'
import ConfirmDialog from '@/components/plans/ConfirmDialog.vue'
import RowForm from './RowForm.vue'
import '@/components/plans/plans.css'
import './admin.css'

const props = defineProps({
  sheet: { type: String, required: true },
  sheets: { type: Object, default: null },
  version: { type: Number, default: null }, // 화면이 읽은 버전 (If-Match). 모르면 null
})
const emit = defineEmits(['applied'])

const label = computed(() => EDITABLE_SHEETS[props.sheet]?.label ?? props.sheet)
const key = computed(() => keyOf(props.sheet))
const columns = computed(() => fieldsOf(props.sheet).filter((f) => f.list))
const rows = computed(() => props.sheets?.[props.sheet]?.rows ?? [])

const query = ref('')
const shown = computed(() => {
  const q = query.value.trim().toLowerCase()
  if (!q) return rows.value
  return rows.value.filter((r) =>
    Object.values(r).some((v) => v != null && String(v).toLowerCase().includes(q)),
  )
})

// 폼: null = 닫힘, { mode: 'new' } | { mode: 'edit', row }
const form = ref(null)
const busy = ref(false)
const formErrors = ref([])
const formMessage = ref('')
const confirmRow = ref(null)
const deleteMessage = ref('')

watch(
  () => props.sheet,
  () => {
    form.value = null
    query.value = ''
    deleteMessage.value = ''
  },
)

function openNew() {
  form.value = { mode: 'new' }
  formErrors.value = []
  formMessage.value = ''
}
function openEdit(row) {
  form.value = { mode: 'edit', row }
  formErrors.value = []
  formMessage.value = ''
}

function explain(e) {
  if (e?.status === 409) return e.message
  if (e?.status === 404 || e?.status === 405)
    return `서버에 아직 이 기능이 없습니다 (T3-24 진행 중): ${e.message}`
  if (e?.status === 400 && e.errors?.length) return e.message
  return `적용하지 못했습니다: ${e?.message || '알 수 없는 오류'}`
}

// 수정: 바뀐 필드만 보낸다 (PATCH)
function diff(before, after) {
  const out = {}
  for (const [k, v] of Object.entries(after)) {
    if (k === key.value) continue
    const b = before[k] ?? null
    if (String(b ?? '') !== String(v ?? '')) out[k] = v
  }
  return out
}

async function onSubmit(row) {
  if (busy.value) return
  formErrors.value = []
  formMessage.value = ''
  let body = row
  if (form.value.mode === 'edit') {
    body = diff(form.value.row, row)
    if (!Object.keys(body).length) {
      formMessage.value = '바뀐 값이 없습니다.'
      return
    }
  }
  busy.value = true
  try {
    const opts = { version: props.version }
    const id = form.value.row?.[key.value]
    const r =
      form.value.mode === 'new'
        ? await addRow(props.sheet, body, opts)
        : await updateRow(props.sheet, id, body, opts)
    const what = form.value.mode === 'new' ? `${row[key.value]} 추가` : `${id} 수정`
    form.value = null
    emit('applied', { ...r, text: `${label.value} ${what}` })
  } catch (e) {
    formErrors.value = e?.status === 400 ? (e.errors ?? []) : []
    formMessage.value = explain(e)
  } finally {
    busy.value = false
  }
}

function askDelete(row) {
  deleteMessage.value = ''
  confirmRow.value = row
}
async function doDelete() {
  const id = confirmRow.value?.[key.value]
  if (!id || busy.value) return
  busy.value = true
  try {
    const r = await deleteRow(props.sheet, id, { version: props.version })
    if (form.value?.row?.[key.value] === id) form.value = null
    emit('applied', { ...r, text: `${label.value} ${id} 삭제` })
  } catch (e) {
    const extra = e?.errors?.length ? ` (${e.errors.map((x) => x.reason).join(', ')})` : ''
    deleteMessage.value = `${id}를 지우지 못했습니다: ${explain(e)}${extra}`
  } finally {
    busy.value = false
    confirmRow.value = null
  }
}

const show = (v) => (v === null || v === undefined || v === '' ? '—' : v)
</script>

<template>
  <div class="rt" :class="{ 'has-form': form }">
    <section class="pv-card ad-card" :aria-label="`${label} 목록`">
      <header class="pv-card-head">
        <h2>{{ label }}</h2>
        <span class="sub">{{ rows.length }}개</span>
        <div class="ad-tools pv-right">
          <input
            v-model="query"
            class="ad-input"
            type="search"
            placeholder="찾기"
            aria-label="찾기"
            data-test="row-search"
          />
          <button type="button" class="pv-btn primary" data-test="row-add" @click="openNew">
            {{ label }} 추가
          </button>
        </div>
      </header>
      <p v-if="deleteMessage" class="ad-msg bad del-msg" role="alert" data-test="delete-message">
        {{ deleteMessage }}
      </p>
      <div class="ad-scroll">
        <table>
          <thead>
            <tr>
              <th v-for="c in columns" :key="c.key" scope="col">{{ c.label }}</th>
              <th scope="col"><span class="sr">동작</span></th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="r in shown"
              :key="r[key]"
              :class="{ 'is-selected': form?.row?.[key] === r[key] }"
              data-test="row"
            >
              <td
                v-for="c in columns"
                :key="c.key"
                :class="{ mono: c.type === 'number' || c.key === key, r: c.type === 'number' }"
              >
                {{ show(r[c.key]) }}
              </td>
              <td>
                <div class="ad-row-actions">
                  <button type="button" class="pv-btn" data-test="row-edit" @click="openEdit(r)">
                    수정
                  </button>
                  <button type="button" class="pv-btn" data-test="row-delete" @click="askDelete(r)">
                    삭제
                  </button>
                </div>
              </td>
            </tr>
            <tr v-if="!shown.length">
              <td :colspan="columns.length + 1" class="dim">
                {{ rows.length ? '찾는 행이 없습니다' : '행이 없습니다' }}
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <RowForm
      v-if="form"
      :key="form.row?.[key] ?? '__new'"
      :sheet="sheet"
      :sheets="sheets"
      :row="form.row ?? null"
      :busy="busy"
      :errors="formErrors"
      :message="formMessage"
      :title="form.mode === 'new' ? `${label} 추가` : `${form.row[key]} 수정`"
      @submit="onSubmit"
      @cancel="form = null"
    />

    <ConfirmDialog
      :open="!!confirmRow"
      :title="`${label} 삭제`"
      confirm-text="삭제"
      :busy="busy"
      @confirm="doDelete"
      @cancel="confirmRow = null"
    >
      <p class="dlg-text">
        <b class="mono">{{ confirmRow?.[key] }}</b
        >를 기준정보에서 지웁니다.
      </p>
      <p class="dlg-text sub">
        새 버전이 만들어지고 FMS·시뮬레이터·화면이 새 기준정보를 다시 읽습니다. 다른 곳이 참조하거나
        작업 중이면 지워지지 않습니다.
      </p>
    </ConfirmDialog>
  </div>
</template>

<style scoped>
.rt {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 12px;
  align-items: start;
}
.rt.has-form {
  grid-template-columns: minmax(0, 1fr) 360px;
}
.rt.has-form > .rf {
  position: sticky;
  top: 0;
  max-height: calc(100vh - 200px);
}
.del-msg {
  margin: 10px 14px 0;
}
.sr {
  position: absolute;
  width: 1px;
  height: 1px;
  overflow: hidden;
  clip: rect(0 0 0 0);
}
.dlg-text {
  margin: 0 0 6px;
}
.dlg-text.sub {
  color: var(--text-2);
  font-size: var(--fs-sm);
}
@media (max-width: 1000px) {
  .rt.has-form {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
