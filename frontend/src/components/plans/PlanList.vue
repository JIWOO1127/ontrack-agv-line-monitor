<script setup>
// 계획 목록과 진행률 (B14): 계획 ID · 버전 · 상태 · 투입/완료 진행 · 올린 시각 · 발행 시각
// 검증만 된(VALIDATED) 계획은 권한이 있으면 여기서도 [발행]할 수 있다.
import { computed } from 'vue'
import { PLAN_STATUS_LABEL, label, mdhm, pct } from '../control/format'
import { planListCsv, planCsvName } from './planListCsv'
import { downloadText } from './planTemplate'
import './plans.css'

const props = defineProps({
  plans: { type: Array, default: () => [] }, // PlanItem[]
  loading: { type: Boolean, default: false },
  error: { type: String, default: '' },
  canRelease: { type: Boolean, default: false },
})
const emit = defineEmits(['release', 'reload'])

// 진행률(투입·완료)은 서버가 보낼 때만 칸을 보인다 (이번 통합에서 뺌, docs/api/plans.md 1)
const hasProgress = computed(() => props.plans.some((p) => p.released != null || p.done != null))
// 최근에 올린 것이 위
const rows = computed(() =>
  props.plans.slice().sort((a, b) => (b.createdAt ?? 0) - (a.createdAt ?? 0)),
)
const download = () => downloadText(planCsvName(), planListCsv(props.plans))
</script>

<template>
  <section class="pv-card" aria-label="계획 목록">
    <header class="pv-card-head">
      <h2>계획 목록</h2>
      <span class="sub"
        ><span class="mono">{{ plans.length }}</span
        >건</span
      >
      <button
        type="button"
        class="pv-btn pv-right"
        :disabled="!plans.length"
        title="목록을 CSV 파일로 내려받기"
        data-test="list-csv"
        @click="download"
      >
        CSV 내려받기
      </button>
      <button type="button" class="pv-btn" :disabled="loading" @click="emit('reload')">
        {{ loading ? '읽는 중…' : '새로 읽기' }}
      </button>
    </header>
    <p v-if="error" class="err">{{ error }}</p>
    <div class="tbl">
      <table>
        <thead>
          <tr>
            <th>계획 ID</th>
            <th>상태</th>
            <th>대수</th>
            <template v-if="hasProgress">
              <th>투입</th>
              <th>완료</th>
            </template>
            <th>올림</th>
            <th>발행</th>
            <th />
          </tr>
        </thead>
        <tbody>
          <tr v-for="p in rows" :key="`${p.planId}-${p.version}`" data-test="plan-row">
            <td class="mono">
              <b>{{ p.planId }}</b>
              <span v-if="p.version > 1" class="pv-badge ver" title="같은 계획 ID로 다시 올림"
                >v{{ p.version }}</span
              >
            </td>
            <td>{{ label(PLAN_STATUS_LABEL, p.status) }}</td>
            <td class="mono" data-test="plan-total">
              {{ p.total ?? '—'
              }}<span v-if="p.rowCount != null" class="ov-muted"> ({{ p.rowCount }}줄)</span>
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
                발행
              </button>
            </td>
          </tr>
          <tr v-if="!rows.length">
            <td colspan="7" class="empty">
              {{ loading ? '불러오는 중' : '올린 계획이 없습니다.' }}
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
