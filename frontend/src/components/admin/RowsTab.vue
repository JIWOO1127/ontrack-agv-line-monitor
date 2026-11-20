<script setup>
// AGV·설비 탭: 표 → [추가]·[수정]은 옆 패널 폼, [삭제]는 확인창 (docs/api/master-data-admin.md 6장).
// 저장·삭제가 되면 applied({version, ...})를 올려 보내고, 화면(AdminView)이 기준정보를 다시 읽는다.
import { computed, ref, watch } from 'vue'
import { addRow, deleteRow, updateRow } from '@/api/masterAdmin'
import { EDITABLE_SHEETS, fieldsOf, keyOf } from '@/domain/master/adminFields'
import ConfirmDialog from '@/components/plans/ConfirmDialog.vue'
import RowForm from './RowForm.vue'
import { useControlLocale } from '@/domain/controlLocale'
import '@/components/plans/plans.css'
import './admin.css'

const props = defineProps({
  sheet: { type: String, required: true },
  sheets: { type: Object, default: null },
  version: { type: Number, default: null }, // 화면이 읽은 버전 (If-Match). 모르면 null
})
const emit = defineEmits(['applied'])
const { t } = useControlLocale()
const FIELD_LABELS = {
  'AGV ID': ['AGV ID', 'AGV ID', 'AGV ID'],
  종류: ['Type', '種類', '类型'],
  '하는 일': ['Job', '作業', '任务'],
  '대기 스테이션': ['Home station', '待機ステーション', '待机站'],
  '충전 구역': ['Charging zone', '充電区域', '充电区域'],
  '충전 진입 (%)': ['Charge threshold (%)', '充電開始 (%)', '充电阈值 (%)'],
  '충전 완료 (%)': ['Charge complete (%)', '充電完了 (%)', '充电完成 (%)'],
  '설비 ID': ['Equipment ID', '設備 ID', '设备 ID'],
  '설비 이름': ['Equipment name', '設備名', '设备名称'],
  구역: ['Zone', '区域', '区域'],
  수량: ['Quantity', '数量', '数量'],
  '데이터 출처': ['Data source', 'データソース', '数据来源'],
  '접속 주소': ['Endpoint', '接続先', '连接地址'],
}
const fieldLabel = (ko) => t(ko, ...(FIELD_LABELS[ko] ?? [ko, ko, ko]))
const errorDetail = (message) =>
  t(message || '알 수 없는 오류', message || 'Unknown error', 'サーバーエラー', '服务器错误')

const label = computed(() => {
  const ko = EDITABLE_SHEETS[props.sheet]?.label ?? props.sheet
  return props.sheet === 'equipment' ? t(ko, 'Equipment', '設備', '设备') : ko
})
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
  if (e?.status === 409) return errorDetail(e.message)
  if (e?.status === 404 || e?.status === 405)
    return `${t('서버에 아직 이 기능이 없습니다', 'This feature is not available on the server yet', 'この機能はまだサーバーにありません', '服务器尚不支持此功能')}: ${errorDetail(e.message)}`
  if (e?.status === 400 && e.errors?.length) return errorDetail(e.message)
  return `${t('적용하지 못했습니다', 'Could not apply changes', '変更を適用できませんでした', '无法应用更改')}: ${errorDetail(e?.message)}`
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
      formMessage.value = t(
        '바뀐 값이 없습니다.',
        'No values changed.',
        '変更された値がありません。',
        '没有更改任何值。',
      )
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
    const what =
      form.value.mode === 'new'
        ? t(
            `${row[key.value]} 추가`,
            `${row[key.value]} added`,
            `${row[key.value]} を追加`,
            `已添加 ${row[key.value]}`,
            `Đã thêm ${row[key.value]}`,
          )
        : t(`${id} 수정`, `${id} updated`, `${id} を更新`, `已更新 ${id}`, `Đã cập nhật ${id}`)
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
    emit('applied', {
      ...r,
      text: t(
        `${label.value} ${id} 삭제`,
        `${label.value} ${id} deleted`,
        `${label.value} ${id} を削除`,
        `已删除 ${label.value} ${id}`,
        `Đã xóa ${label.value} ${id}`,
      ),
    })
  } catch (e) {
    const extra = e?.errors?.length
      ? ` (${e.errors.map((x) => t(x.reason, 'Validation error', '検証エラー', '验证错误')).join(', ')})`
      : ''
    deleteMessage.value = `${t(`${id}를 지우지 못했습니다`, `Could not delete ${id}`, `${id} を削除できませんでした`, `无法删除 ${id}`, `Không thể xóa ${id}`)}: ${explain(e)}${extra}`
  } finally {
    busy.value = false
    confirmRow.value = null
  }
}

const show = (v) => (v === null || v === undefined || v === '' ? '—' : v)
</script>

<template>
  <div class="rt">
    <div class="aa-bar">
      <input
        v-model="query"
        class="ad-input aa-search"
        type="search"
        :placeholder="
          t(
            'ID·이름·메모 검색',
            'Search ID, name, memo',
            'ID・名前・メモを検索',
            '搜索 ID、名称、备注',
            'Tìm ID, tên, ghi chú',
          )
        "
        :aria-label="t('찾기', 'Search', '検索', '搜索')"
        data-test="row-search"
      />
      <span class="aa-count"
        ><span class="mono">{{ shown.length }}</span
        >{{
          shown.length === rows.length
            ? t('개', 'items', '件', '个', 'mục')
            : t(
                ` / ${rows.length}개`,
                ` / ${rows.length} items`,
                ` / ${rows.length} 件`,
                ` / ${rows.length} 个`,
                ` / ${rows.length} mục`,
              )
        }}</span
      >
      <div class="aa-right">
        <button type="button" class="aa-btn primary" data-test="row-add" @click="openNew">
          {{
            t(`${label} 추가`, `Add ${label}`, `${label} を追加`, `添加${label}`, `Thêm ${label}`)
          }}
        </button>
      </div>
    </div>
    <p v-if="deleteMessage" class="aa-msg bad" role="alert" data-test="delete-message">
      {{ deleteMessage }}
    </p>

    <div class="aa-body">
      <section
        class="aa-grid"
        :aria-label="
          t(
            `${label} 목록`,
            `${label} list`,
            `${label} 一覧`,
            `${label} 列表`,
            `Danh sách ${label}`,
          )
        "
      >
        <table>
          <thead>
            <tr>
              <th v-for="c in columns" :key="c.key" scope="col" :class="{ r: c.type === 'number' }">
                {{ fieldLabel(c.label) }}
              </th>
              <th scope="col" class="r">
                <span class="sr">{{ t('동작', 'Actions', '操作', '操作') }}</span>
              </th>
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
                :class="{
                  mono: c.type === 'number' || c.key === key,
                  key: c.key === key,
                  r: c.type === 'number',
                }"
              >
                {{ show(r[c.key]) }}
              </td>
              <td>
                <div class="ad-row-actions">
                  <button type="button" class="aa-btn sm" data-test="row-edit" @click="openEdit(r)">
                    {{ t('수정', 'Edit', '編集', '编辑') }}
                  </button>
                  <button
                    type="button"
                    class="aa-btn sm"
                    data-test="row-delete"
                    @click="askDelete(r)"
                  >
                    {{ t('삭제', 'Delete', '削除', '删除') }}
                  </button>
                </div>
              </td>
            </tr>
            <tr v-if="!shown.length">
              <td :colspan="columns.length + 1" class="dim">
                {{
                  rows.length
                    ? t(
                        '찾는 행이 없습니다',
                        'No matching rows',
                        '一致する行がありません',
                        '没有匹配的行',
                      )
                    : t('행이 없습니다', 'No rows', '行がありません', '没有数据行')
                }}
              </td>
            </tr>
          </tbody>
        </table>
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
        :title="
          form.mode === 'new'
            ? t(`${label} 추가`, `Add ${label}`, `${label} を追加`, `添加${label}`, `Thêm ${label}`)
            : t(
                `${form.row[key]} 수정`,
                `Edit ${form.row[key]}`,
                `${form.row[key]} を編集`,
                `编辑 ${form.row[key]}`,
                `Sửa ${form.row[key]}`,
              )
        "
        @submit="onSubmit"
        @cancel="form = null"
      />
    </div>

    <ConfirmDialog
      :open="!!confirmRow"
      :title="
        t(`${label} 삭제`, `Delete ${label}`, `${label} を削除`, `删除${label}`, `Xóa ${label}`)
      "
      :confirm-text="t('삭제', 'Delete', '削除', '删除')"
      :busy="busy"
      @confirm="doDelete"
      @cancel="confirmRow = null"
    >
      <p class="dlg-text">
        <b class="mono">{{ confirmRow?.[key] }}</b
        >{{
          t(
            '를 기준정보에서 지웁니다.',
            ' will be removed from master data.',
            ' をマスターデータから削除します。',
            ' 将从主数据中删除。',
          )
        }}
      </p>
      <p class="dlg-text sub">
        {{
          t(
            '새 버전이 만들어지고 FMS·시뮬레이터·화면이 새 기준정보를 다시 읽습니다. 다른 곳이 참조하거나 작업 중이면 지워지지 않습니다.',
            'A new version is created and FMS, simulators, and screens reload it. Referenced or in-use rows cannot be deleted.',
            '新しいバージョンが作成され、FMS・シミュレーター・画面が再読み込みします。参照中または作業中の行は削除できません。',
            '系统会创建新版本，FMS、模拟器和界面将重新加载。被引用或正在使用的行无法删除。',
          )
        }}
      </p>
    </ConfirmDialog>
  </div>
</template>

<style scoped>
.rt {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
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
</style>
