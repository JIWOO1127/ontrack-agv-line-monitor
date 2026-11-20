<script setup>
// 계획 목록과 진행률 (B14): 계획 ID · 버전 · 상태 · 투입/완료 진행 · 올린 시각 · 발행 시각
// 검증만 된(VALIDATED) 계획은 권한이 있으면 여기서도 [발행]할 수 있다.
import { computed } from 'vue'
import { PLAN_STATUS_LABEL, label, mdhm, pct } from '../control/format'
import { planListCsv, planCsvName } from './planListCsv'
import { downloadText } from './planTemplate'
import { useControlLocale } from '@/domain/controlLocale'
import './plans.css'

const props = defineProps({
  plans: { type: Array, default: () => [] }, // PlanItem[]
  loading: { type: Boolean, default: false },
  error: { type: String, default: '' },
  canRelease: { type: Boolean, default: false },
})
const emit = defineEmits(['release', 'reload'])
const { t } = useControlLocale()
const statusLabel = (status) => {
  const labels = {
    VALIDATED: ['검증 완료', 'Validated', '検証済み', '验证完成'],
    RELEASED: ['발행', 'Released', '発行済み', '已发布'],
    IN_PROGRESS: ['진행 중', 'In progress', '進行中', '进行中'],
    DONE: ['완료', 'Done', '完了', '完成'],
  }
  return labels[status] ? t(...labels[status]) : label(PLAN_STATUS_LABEL, status)
}

// 진행률(투입·완료)은 서버가 보낼 때만 칸을 보인다 (이번 통합에서 뺌, docs/api/plans.md 1)
const hasProgress = computed(() => props.plans.some((p) => p.released != null || p.done != null))
// 최근에 올린 것이 위
const rows = computed(() =>
  props.plans.slice().sort((a, b) => (b.createdAt ?? 0) - (a.createdAt ?? 0)),
)
const download = () => downloadText(planCsvName(), planListCsv(props.plans))
</script>

<template>
  <section class="pv-card" :aria-label="t('계획 목록', 'Plan list', '計画一覧', '计划列表')">
    <header class="pv-card-head">
      <h2>{{ t('계획 목록', 'Plan list', '計画一覧', '计划列表') }}</h2>
      <span class="sub"
        ><span class="mono">{{ plans.length }}</span
        >{{ t('건', ' total', '件', '项') }}</span
      >
      <button
        type="button"
        class="pv-btn pv-right"
        :disabled="!plans.length"
        :title="
          t(
            '목록을 CSV 파일로 내려받기',
            'Download the list as CSV',
            '一覧をCSVでダウンロード',
            '将列表下载为CSV',
          )
        "
        data-test="list-csv"
        @click="download"
      >
        {{ t('CSV 내려받기', 'Download CSV', 'CSVダウンロード', '下载CSV') }}
      </button>
      <button type="button" class="pv-btn" :disabled="loading" @click="emit('reload')">
        {{
          loading
            ? t('읽는 중…', 'Loading…', '読込中…', '正在加载…')
            : t('새로 읽기', 'Reload', '再読込', '重新加载')
        }}
      </button>
    </header>
    <p v-if="error" class="err">{{ error }}</p>
    <div class="tbl">
      <table>
        <thead>
          <tr>
            <th>{{ t('계획 ID', 'Plan ID', '計画ID', '计划ID') }}</th>
            <th>{{ t('상태', 'Status', '状態', '状态') }}</th>
            <th>{{ t('대수', 'Vehicles', '台数', '车辆数') }}</th>
            <template v-if="hasProgress">
              <th>{{ t('투입', 'Input', '投入', '投入') }}</th>
              <th>{{ t('완료', 'Done', '完了', '完成') }}</th>
            </template>
            <th>{{ t('올림', 'Uploaded', 'アップロード', '上传') }}</th>
            <th>{{ t('발행', 'Released', '発行', '发布') }}</th>
            <th />
          </tr>
        </thead>
        <tbody>
          <tr v-for="p in rows" :key="`${p.planId}-${p.version}`" data-test="plan-row">
            <td class="mono">
              <b>{{ p.planId }}</b>
              <span
                v-if="p.version > 1"
                class="pv-badge ver"
                :title="
                  t(
                    '같은 계획 ID로 다시 올림',
                    'Uploaded again with the same plan ID',
                    '同じ計画IDで再アップロード',
                    '使用同一计划ID重新上传',
                  )
                "
                >v{{ p.version }}</span
              >
            </td>
            <td>{{ statusLabel(p.status) }}</td>
            <td class="mono" data-test="plan-total">
              {{ p.total ?? '—'
              }}<span v-if="p.rowCount != null" class="ov-muted">
                ({{ p.rowCount }}{{ t('줄', ' rows', '行', '行') }})</span
              >
            </td>
            <template v-if="hasProgress">
              <td class="mono">
                <span class="pv-prog"><i :style="{ width: `${pct(p.released, p.total)}%` }" /></span
                >{{ p.released ?? 0 }}/{{ p.total ?? 0 }}
              </td>
              <td class="mono">
                <span class="pv-prog"><i :style="{ width: `${pct(p.done, p.total)}%` }" /></span
                >{{ p.done ?? 0 }}/{{ p.total ?? 0 }}
              </td>
            </template>
            <td class="mono">{{ mdhm(p.createdAt) }}</td>
            <td class="mono">{{ mdhm(p.releasedAt) }}</td>
            <td class="r">
              <button
                v-if="canRelease && p.status === 'VALIDATED'"
                type="button"
                class="pv-btn small"
                data-test="list-release"
                @click="emit('release', p.planId)"
              >
                {{ t('발행', 'Release', '発行', '发布') }}
              </button>
            </td>
          </tr>
          <tr v-if="!rows.length">
            <td colspan="7" class="empty">
              {{
                loading
                  ? t('불러오는 중', 'Loading', '読込中', '正在加载')
                  : t(
                      '올린 계획이 없습니다.',
                      'No plans have been uploaded.',
                      'アップロードされた計画はありません。',
                      '没有已上传的计划。',
                    )
              }}
            </td>
          </tr>
        </tbody>
      </table>
    </div>
  </section>
</template>

<style scoped>
.tbl {
  max-height: 440px;
  overflow: auto;
}
.ver {
  margin-left: 6px;
}
.small {
  height: 24px;
  padding: 0 10px;
  font-size: var(--fs-sm);
}
.empty {
  height: 64px;
  text-align: center !important;
  color: var(--text-3);
}
.err {
  margin: 0;
  padding: 6px 14px;
  background: var(--critical-bg);
  color: var(--critical);
  font-size: var(--fs-sm);
}
</style>
