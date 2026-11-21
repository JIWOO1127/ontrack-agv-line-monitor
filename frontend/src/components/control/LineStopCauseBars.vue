<script setup>
// 정지 위험 원인별 집계, 오늘 KST (T3-101, GET /api/line-stop-causes · docs/api/line-margins.md)
// 정지 위험(여유 < 0 또는 비움 불가에 닿은 경보) → 주의만, 각 목록은 서버 정렬(건수 내림차순) 그대로.
// 막대는 최대 4줄(다른 칸을 밀어내지 않게), 넘치면 머리에 '외 N'. 두 목록이 비면 '기록 없음' 한 줄만. 1분에 한 번
import { computed, ref } from 'vue'
import { fetchLineStopCauses } from '@/api/lineMargins'
import { kstDayRange } from '@/api/kstTime'
import { uiText } from './displayText'
import { barRatios, primaryCauseLabel } from './marginTrend'
import { usePolling } from './usePolling'

const props = defineProps({
  clock: { type: Function, default: () => Date.now() },
})

const MAX_ROWS = 4
const REFRESH_MS = 60_000
const GROUP_LABEL = { stop_risk: '정지 위험', warning_only: '주의만' }

const data = ref({ stopRisk: [], warningOnly: [] })
const error = ref('')
const loaded = ref(false)

const { alive } = usePolling(async () => {
  const [fromMs, toMs] = kstDayRange(props.clock())
  try {
    const r = await fetchLineStopCauses(fromMs, toMs)
    if (!alive()) return
    data.value = r
    error.value = ''
  } catch (e) {
    if (!alive()) return
    error.value = e?.message || uiText('알 수 없는 오류')
  } finally {
    loaded.value = true
  }
}, REFRESH_MS)

const allRows = computed(() => [
  ...data.value.stopRisk.map((r) => ({ ...r, group: 'stop_risk' })),
  ...data.value.warningOnly.map((r) => ({ ...r, group: 'warning_only' })),
])
const ratio = computed(() => barRatios([data.value.stopRisk, data.value.warningOnly]))
const rows = computed(() =>
  allRows.value.slice(0, MAX_ROWS).map((r) => ({
    ...r,
    name: primaryCauseLabel(r.primaryCause) ?? r.primaryCause,
    width: `${Math.round(ratio.value(r) * 100)}%`,
  })),
)
const more = computed(() => Math.max(0, allRows.value.length - MAX_ROWS))
</script>

<template>
  <section class="lc" data-test="cause-bars" :aria-label="uiText('오늘 정지 위험 원인별 건수')">
    <div class="lc-head">
      <span class="ov-label">{{ uiText('오늘 정지 위험 원인별 건수') }}</span>
      <span v-if="more && !error" class="ov-faint lc-more" data-test="causes-more"
        >{{ uiText('외') }} {{ more }}</span
      >
    </div>
    <p v-if="error" class="lc-msg is-critical" role="alert" data-test="causes-error">
      {{ uiText('불러오지 못함') }}: {{ error }}
    </p>
    <p v-else-if="loaded && !rows.length" class="lc-msg ov-faint" data-test="causes-empty">
      {{ uiText('기록 없음') }}
    </p>
    <ul v-else-if="rows.length" class="lc-list">
      <li
        v-for="r in rows"
        :key="`${r.group}-${r.primaryCause}`"
        class="lc-row"
        data-test="cause-row"
        :data-group="r.group"
      >
        <span class="lc-group" :class="r.group === 'stop_risk' ? 'is-critical' : 'is-warning'">{{
          uiText(GROUP_LABEL[r.group])
        }}</span>
        <span class="lc-name">{{ uiText(r.name) }}</span>
        <span class="lc-bar" aria-hidden="true"
          ><i class="lc-fill" :class="`g-${r.group}`" :style="{ width: r.width }"></i
        ></span>
        <b class="lc-count mono">{{ r.count }}</b>
      </li>
    </ul>
  </section>
</template>

<style scoped>
.lc {
  padding: 2px 12px 4px;
}
.lc-head {
  display: flex;
  align-items: baseline;
  gap: 8px;
}
.lc-more {
  margin-left: auto;
  font-size: var(--fs-xs);
}
.lc-msg {
  margin: 2px 0;
  font-size: var(--fs-sm);
}
.lc-list {
  margin: 2px 0 0;
  padding: 0;
  list-style: none;
}
.lc-row {
  display: grid;
  grid-template-columns: 4.5em 8.5em 1fr 2em;
  align-items: center;
  gap: 6px;
  font-size: var(--fs-sm);
  line-height: 1.5;
}
.lc-group {
  font-size: var(--fs-xs);
}
.lc-name {
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}
.lc-bar {
  height: 8px;
  background: var(--line);
}
.lc-fill {
  display: block;
  height: 100%;
}
.lc-fill.g-stop_risk {
  background: var(--critical);
}
.lc-fill.g-warning_only {
  background: var(--warning);
}
.lc-count {
  text-align: right;
}
</style>
