<script setup>
// AGV·설비 한 행 추가·수정 폼 (옆 패널). 필드는 adminFields.js 정의(= 시트 열).
// 저장을 누르면 폼에서 알 수 있는 오류(필수·숫자·범위)를 먼저 보고, 통과하면 submit(정규화한 행)을 보낸다.
// 서버 검증 오류(errors)는 필드 옆에, 필드가 없는 오류는 위에 보여 준다.
import { computed, ref, watch } from 'vue'
import { checkRow, fieldsOf, keyOf, normalizeRow, optionsFor } from '@/domain/master/adminFields'
import { useControlLocale } from '@/domain/controlLocale'
import '@/components/plans/plans.css'
import './admin.css'

const props = defineProps({
  sheet: { type: String, required: true },
  sheets: { type: Object, default: null },
  row: { type: Object, default: null }, // null = 새로 추가
  busy: { type: Boolean, default: false },
  errors: { type: Array, default: () => [] }, // 서버 오류 [{field, reason}]
  message: { type: String, default: '' }, // 409 등 이유
  title: { type: String, default: '' },
})
const emit = defineEmits(['submit', 'cancel'])
const { t } = useControlLocale()
const FIELD_LABELS = {
  종류: ['Type', '種類', '类型'],
  '하는 일': ['Job', '作業', '任务'],
  '대기 스테이션': ['Home station', '待機ステーション', '待机站'],
  '충전 구역': ['Charging zone', '充電区域', '充电区域'],
  '충전 진입 (%)': ['Charge threshold (%)', '充電開始 (%)', '充电阈值 (%)'],
  '충전 완료 (%)': ['Charge complete (%)', '充電完了 (%)', '充电完成 (%)'],
  '빈 차 속도 (m/s)': ['Empty speed (m/s)', '空車速度 (m/s)', '空载速度 (m/s)'],
  '적재 속도 (m/s)': ['Loaded speed (m/s)', '積載速度 (m/s)', '载货速度 (m/s)'],
  '최대 적재 (kg)': ['Maximum load (kg)', '最大積載量 (kg)', '最大载重 (kg)'],
  통신: ['Communication', '通信', '通信'],
  메모: ['Notes', 'メモ', '备注'],
  '설비 ID': ['Equipment ID', '設備 ID', '设备 ID'],
  '설비 이름': ['Equipment name', '設備名', '设备名称'],
  구역: ['Zone', '区域', '区域'],
  수량: ['Quantity', '数量', '数量'],
  자재: ['Material', '資材', '物料'],
  '데이터 출처': ['Data source', 'データソース', '数据来源'],
  신호: ['Signals', '信号', '信号'],
  프로토콜: ['Protocol', 'プロトコル', '协议'],
  '접속 주소': ['Endpoint', '接続先', '连接地址'],
  수집: ['Collection', '収集', '采集'],
  근거: ['Basis', '根拠', '依据'],
  '미정 사항': ['Open items', '未決事項', '待定事项'],
}
const fieldLabel = (ko) => t(ko, ...(FIELD_LABELS[ko] ?? [ko, ko, ko]))
const validationReason = (ko) => t(ko, 'Validation error', '検証エラー', '验证错误')

const fields = computed(() => fieldsOf(props.sheet))
const keyField = computed(() => keyOf(props.sheet))
const isNew = computed(() => !props.row)

const draft = ref({})
const localErrors = ref([])
watch(
  () => [props.sheet, props.row],
  () => {
    const src = props.row ?? {}
    draft.value = Object.fromEntries(fields.value.map((f) => [f.key, src[f.key] ?? '']))
    localErrors.value = []
  },
  { immediate: true },
)

const allErrors = computed(() => [...localErrors.value, ...props.errors])
const fieldKeys = computed(() => new Set(fields.value.map((f) => f.key)))
// 이 폼의 열 오류인지 (가짜 모드 전체 검사는 sheet를 같이 준다)
const mine = (e) => (!e.sheet || e.sheet === props.sheet) && fieldKeys.value.has(e.field)
function errorsFor(key) {
  return allErrors.value
    .filter((e) => mine(e) && e.field === key)
    .map((e) => validationReason(e.reason))
}
// 다른 시트·다른 열 오류 (예: 스테이션이 끊김)
const otherErrors = computed(() =>
  allErrors.value
    .filter((e) => !mine(e))
    .map((e) =>
      e.sheet && e.sheet !== props.sheet
        ? `[${e.sheet}] ${validationReason(e.reason)}`
        : validationReason(e.reason),
    ),
)

function opts(f) {
  const list = optionsFor(f, props.sheets, draft.value)
  const v = draft.value[f.key]
  // 지금 값이 목록에 없어도(오래된 값) 보이게 한다
  if (f.options && v !== '' && v != null && !list.some((o) => o.value === v))
    return [
      {
        value: v,
        label: `${v} ${t('(목록에 없음)', '(not in list)', '（一覧にありません）', '（不在列表中）')}`,
      },
      ...list,
    ]
  return list
}

function onSubmit() {
  const row = normalizeRow(props.sheet, draft.value)
  localErrors.value = checkRow(props.sheet, row)
  if (localErrors.value.length) return
  emit('submit', row)
}
</script>

<template>
  <section class="pv-card rf" :aria-label="title" data-test="row-form">
    <header class="pv-card-head">
      <h2>{{ title }}</h2>
      <button type="button" class="pv-btn pv-right" :disabled="busy" @click="emit('cancel')">
        {{ t('닫기', 'Close', '閉じる', '关闭') }}
      </button>
    </header>
    <form class="pv-card-body" novalidate @submit.prevent="onSubmit">
      <p v-if="message" class="ad-msg bad" role="alert" data-test="form-message">{{ message }}</p>
      <ul v-if="otherErrors.length" class="other ad-err" data-test="form-other-errors">
        <li v-for="(r, i) in otherErrors" :key="i">{{ r }}</li>
      </ul>
      <div v-for="f in fields" :key="f.key" class="fld">
        <label :for="`rf-${f.key}`">
          {{ fieldLabel(f.label) }}<span v-if="f.required" class="req" aria-hidden="true"> *</span>
          <span class="col mono">{{ f.key }}</span>
        </label>
        <select
          v-if="f.type === 'select'"
          :id="`rf-${f.key}`"
          v-model="draft[f.key]"
          class="ad-select"
          :class="{ bad: errorsFor(f.key).length }"
          :data-field="f.key"
        >
          <option value="">{{ t('고르세요', 'Select', '選択してください', '请选择') }}</option>
          <option v-for="o in opts(f)" :key="o.value" :value="o.value">{{ o.label }}</option>
        </select>
        <textarea
          v-else-if="f.type === 'textarea'"
          :id="`rf-${f.key}`"
          v-model="draft[f.key]"
          class="ad-textarea"
          :class="{ bad: errorsFor(f.key).length }"
          :data-field="f.key"
        />
        <template v-else>
          <input
            :id="`rf-${f.key}`"
            v-model="draft[f.key]"
            class="ad-input"
            :class="{
              bad: errorsFor(f.key).length,
              mono: f.type === 'number' || f.key === keyField,
            }"
            :type="f.type === 'number' ? 'number' : 'text'"
            :step="f.type === 'number' ? 'any' : undefined"
            :readonly="!isNew && f.key === keyField"
            :list="f.suggest ? `rf-list-${f.key}` : undefined"
            :data-field="f.key"
            autocomplete="off"
          />
          <datalist v-if="f.suggest" :id="`rf-list-${f.key}`">
            <option v-for="o in opts(f)" :key="o.value" :value="o.value" />
          </datalist>
        </template>
        <span v-if="!isNew && f.key === keyField" class="hint">{{
          t('ID는 바꿀 수 없습니다', 'ID cannot be changed', 'ID は変更できません', 'ID 无法更改')
        }}</span>
        <span v-for="(r, i) in errorsFor(f.key)" :key="i" class="ad-err" :data-error="f.key">{{
          r
        }}</span>
      </div>
      <footer class="foot">
        <button type="button" class="pv-btn" :disabled="busy" @click="emit('cancel')">
          {{ t('취소', 'Cancel', 'キャンセル', '取消') }}
        </button>
        <button type="submit" class="pv-btn primary" :disabled="busy" data-test="form-save">
          {{
            busy
              ? t('적용하는 중…', 'Applying…', '適用中…', '正在应用…')
              : isNew
                ? t('추가', 'Add', '追加', '添加')
                : t('저장', 'Save', '保存', '保存')
          }}
        </button>
      </footer>
    </form>
  </section>
</template>

<style scoped>
.rf {
  display: flex;
  flex-direction: column;
  min-height: 0;
}
.rf form {
  overflow-y: auto;
  gap: 10px;
}
.fld {
  display: flex;
  flex-direction: column;
  gap: 3px;
}
.fld label {
  display: flex;
  align-items: baseline;
  gap: 6px;
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.fld .col {
  margin-left: auto;
  color: var(--text-3);
  font-size: var(--fs-xs);
}
.req {
  color: var(--critical);
}
.hint {
  color: var(--text-3);
  font-size: var(--fs-xs);
}
.ad-input[readonly] {
  background: var(--surface-2);
  color: var(--text-2);
}
.other {
  margin: 0;
  padding-left: 18px;
}
.foot {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  padding-top: 4px;
}
</style>
