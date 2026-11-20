<script setup>
// 투입 계획 검증 결과: 요약(계획 ID·행 수) · 틀린 행 표(행·열·이유 전부) · 같은 파일 안내 · [발행]
// 발행 버튼은 부모가 권한(can('planUpload'))을 보고 canRelease로 내려 준다.
import { computed } from 'vue'
import { useControlLocale } from '@/domain/controlLocale'
import './plans.css'

const props = defineProps({
  check: { type: Object, required: true }, // { ok, planId, rowCount, errors:[{row,field,reason}], duplicate, message }
  fileName: { type: String, default: '' },
  canRelease: { type: Boolean, default: false }, // 권한 있음
  releasedAlready: { type: Boolean, default: false }, // 같은 계획이 이미 발행됨
})
const emit = defineEmits(['release', 'clear'])
const { t } = useControlLocale()

const errors = computed(() =>
  (props.check.errors || []).slice().sort((a, b) => (a.row ?? 0) - (b.row ?? 0)),
)
const releasable = computed(() => props.check.ok && !!props.check.planId && !props.releasedAlready)
</script>

<template>
  <section
    class="pv-card"
    :aria-label="t('검증 결과', 'Validation result', '検証結果', '验证结果')"
  >
    <header class="pv-card-head">
      <h2>{{ t('검증 결과', 'Validation result', '検証結果', '验证结果') }}</h2>
      <span v-if="fileName" class="sub">{{ fileName }}</span>
      <span class="pv-badge" :class="check.ok ? 'ok' : 'bad'" data-test="check-state">{{
        check.ok
          ? t('통과', 'Passed', '合格', '通过')
          : t('틀린 행 있음', 'Invalid rows', '不正な行あり', '存在错误行')
      }}</span>
      <button type="button" class="pv-btn pv-right" @click="emit('clear')">
        {{ t('닫기', 'Close', '閉じる', '关闭') }}
      </button>
    </header>
    <div class="pv-card-body">
      <dl class="sum">
        <div>
          <dt>{{ t('계획 ID', 'Plan ID', '計画ID', '计划ID') }}</dt>
          <dd class="mono" data-test="plan-id">{{ check.planId || '—' }}</dd>
        </div>
        <div>
          <dt>{{ t('행', 'Rows', '行', '行') }}</dt>
          <dd class="mono">{{ check.rowCount ?? '—' }}</dd>
        </div>
        <div>
          <dt>{{ t('틀린 곳', 'Errors', 'エラー', '错误') }}</dt>
          <dd class="mono" :class="{ bad: errors.length }">{{ errors.length }}</dd>
        </div>
      </dl>

      <p v-if="check.duplicate" class="note warn" data-test="duplicate">
        {{
          t(
            '이미 올린 파일입니다. 같은 파일을 두 번 올려도 계획은 하나만 있습니다',
            'This file was already uploaded. Uploading it twice still creates only one plan',
            'このファイルはアップロード済みです。同じファイルを再度アップロードしても計画は1件です',
            '该文件已上传。重复上传仍只会有一个计划',
          )
        }}<template v-if="check.planId">
          (<span class="mono">{{ check.planId }}</span
          >)</template
        >.
      </p>
      <p v-if="check.message && !check.ok" class="note bad">{{ check.message }}</p>

      <div v-if="errors.length" class="tbl" data-test="error-table">
        <table>
          <thead>
            <tr>
              <th class="r">{{ t('행', 'Row', '行', '行') }}</th>
              <th>{{ t('열', 'Column', '列', '列') }}</th>
              <th>{{ t('이유', 'Reason', '理由', '原因') }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="(e, i) in errors" :key="i" data-test="error-row">
              <td class="r mono">{{ e.row ?? '—' }}</td>
              <td class="mono">{{ e.field || '—' }}</td>
              <td>{{ e.reason || e.message || '' }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <p v-else-if="check.ok" class="ok-text">
        {{ t('틀린 행이 없습니다.', 'No invalid rows.', '不正な行はありません。', '没有错误行。') }}
      </p>

      <div v-if="canRelease" class="actions">
        <button
          type="button"
          class="pv-btn primary"
          data-test="release"
          :disabled="!releasable"
          @click="emit('release', check.planId)"
        >
          {{ t('발행', 'Release', '発行', '发布') }}
        </button>
        <span v-if="releasedAlready" class="why">{{
          t(
            '이미 발행된 계획입니다',
            'This plan has already been released',
            'この計画は発行済みです',
            '该计划已发布',
          )
        }}</span>
        <span v-else-if="!check.ok" class="why bad">{{
          t(
            '틀린 곳을 고쳐 다시 올리세요(계획 시트는 빨간 칸을 고치고 [검증하기]). 틀린 행이 하나라도 있으면 발행하지 않습니다.',
            'Fix the errors and upload again (correct red cells in the plan sheet and select [Validate]). Plans with any invalid row cannot be released.',
            'エラーを修正して再アップロードしてください（計画シートの赤いセルを修正して［検証］）。不正な行がある計画は発行できません。',
            '请修正错误后重新上传（修正计划表中的红色单元格并点击“验证”）。存在任何错误行时都无法发布。',
          )
        }}</span>
      </div>
    </div>
  </section>
</template>

<style scoped>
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
}
.sum > div:first-child {
  padding-left: 0;
  border-left: 0;
}
.sum dt {
  color: var(--text-2);
  font-size: var(--fs-sm);
}
.sum dd {
  margin: 0;
  font-weight: 600;
}
.sum dd.bad {
  color: var(--critical);
}
.note {
  margin: 0;
  padding: 6px 10px;
  border-left: 3px solid var(--line-strong);
  background: var(--surface-2);
  font-size: var(--fs-sm);
  line-height: 1.5;
}
.note.warn {
  border-left-color: var(--warning);
  background: var(--warning-bg);
}
.note.bad {
  border-left-color: var(--critical);
  background: var(--critical-bg);
}
.tbl {
  max-height: 320px;
  overflow: auto;
  border: 1px solid var(--line);
  border-radius: var(--radius);
}
.ok-text {
  margin: 0;
  color: var(--text-2);
}
.actions {
  display: flex;
  align-items: center;
  gap: 10px;
}
.why {
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.why.bad {
  color: var(--critical);
}
</style>
