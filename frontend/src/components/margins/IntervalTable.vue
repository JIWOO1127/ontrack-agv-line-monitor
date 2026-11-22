<script setup>
// 정지 위험 구간 목록 (T3-107): 최근 것이 위. 행을 누르면(또는 Enter) select(번호) → 그래프의 그 동그라미 강조
import { computed } from 'vue'
import { useControlLocale } from '@/domain/controlLocale'
import { causeText, durText, hms, minMarginText } from './marginText'

const props = defineProps({
  intervals: { type: Array, required: true },
  activeNo: { type: Number, default: null },
})
const emit = defineEmits(['select'])
const { t } = useControlLocale()

const rows = computed(() => [...props.intervals].sort((a, b) => b.startAt - a.startAt))
const title = () =>
  t(
    '정지 위험 구간 (최근 것이 위)',
    'Stop-risk periods (latest first)',
    '停止リスク区間（新しい順）',
    '停线风险区间（最新在上）',
    'Các khoảng nguy cơ dừng (mới nhất trước)',
  )
</script>

<template>
  <section class="it" :aria-label="title()">
    <h2>{{ title() }}</h2>
    <table v-if="rows.length">
      <thead>
        <tr>
          <th>#</th>
          <th>{{ t('시각', 'Time', '時刻', '时间', 'Thời điểm') }}</th>
          <th>{{ t('길이', 'Length', '長さ', '时长', 'Thời lượng') }}</th>
          <th>{{ t('최저 여유', 'Lowest margin', '最低余裕', '最低余量', 'Biên thấp nhất') }}</th>
          <th>
            {{ t('결정 원인', 'Deciding cause', '決定原因', '决定原因', 'Nguyên nhân quyết định') }}
          </th>
        </tr>
      </thead>
      <tbody>
        <tr
          v-for="r in rows"
          :key="r.no"
          data-test="interval-row"
          :data-no="r.no"
          :class="{ 'is-active': r.no === activeNo }"
          tabindex="0"
          @click="emit('select', r.no)"
          @keydown.enter="emit('select', r.no)"
        >
          <td class="it-no">{{ r.no }}</td>
          <td class="num">{{ hms(r.startAt) }}</td>
          <td>{{ durText(r.durationS) }}</td>
          <td class="it-min">{{ minMarginText(r) }}</td>
          <td>{{ causeText(r.primaryCause) }}</td>
        </tr>
      </tbody>
    </table>
    <p v-else class="it-hint">
      {{
        t('정지 위험 없음', 'No stop risk', '停止リスクなし', '无停线风险', 'Không có nguy cơ dừng')
      }}
    </p>
    <p v-if="rows.length" class="it-hint">
      {{
        t(
          '시각은 구간 시작 · 행을 누르면 그래프의 그 지점으로 이동',
          'Time is the period start · click a row to jump to it on the chart',
          '時刻は区間の開始 · 行を押すとグラフの該当箇所へ移動',
          '时间为区间开始 · 点击行跳到图中位置',
          'Thời điểm là lúc bắt đầu · bấm vào hàng để xem trên biểu đồ',
        )
      }}
    </p>
  </section>
</template>

<style scoped>
.it {
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius);
  padding: 16px 18px;
  overflow-x: auto;
}
h2 {
  margin: 0 0 10px;
  font-size: var(--fs-lg);
}
table {
  width: 100%;
  border-collapse: collapse;
  font-size: var(--fs-md);
}
thead tr {
  background: var(--surface-2);
  text-align: left;
}
th,
td {
  padding: 8px;
}
tbody tr {
  border-top: 1px solid var(--surface-3);
  cursor: pointer;
}
tbody tr:hover,
tbody tr.is-active {
  background: var(--critical-bg);
}
tbody tr:focus-visible {
  outline: 2px solid var(--select);
  outline-offset: -2px;
}
.it-no,
.it-min {
  color: var(--critical);
  font-weight: 700;
}
.it-hint {
  margin: 10px 0 0;
  font-size: var(--fs-sm);
  color: var(--text-2);
}
</style>
