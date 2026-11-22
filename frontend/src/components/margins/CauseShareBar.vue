<script setup>
// 정지 위험 결정 원인 비율 (T3-107): 100% 가로 막대 + 원인별 색·이름·%·횟수. 0회 원인은 숨긴다
import { computed } from 'vue'
import { useControlLocale } from '@/domain/controlLocale'
import { CAUSE_COLOR, CAUSE_ORDER, causeText, countText } from './marginText'

const props = defineProps({
  shares: { type: Array, required: true }, // causeShares() 결과
})
const { t } = useControlLocale()

const rows = computed(() =>
  props.shares.map((s) => ({
    ...s,
    name: causeText(s.cause),
    color: CAUSE_COLOR[s.cause] ?? CAUSE_COLOR.UNKNOWN,
    pct: `${Math.round(s.ratio * 100)}%`,
  })),
)
const barLabel = computed(() => rows.value.map((r) => `${r.name} ${r.pct}`).join(', '))
const allCauses = computed(() => CAUSE_ORDER.map(causeText).join(' · '))
</script>

<template>
  <section
    class="cs"
    :aria-label="
      t(
        '정지 위험 결정 원인 비율',
        'Stop-risk deciding causes',
        '停止リスク決定原因の比率',
        '停线风险决定原因占比',
        'Tỷ lệ nguyên nhân quyết định',
      )
    "
  >
    <h2>
      {{
        t(
          '정지 위험 결정 원인 비율',
          'Stop-risk deciding causes',
          '停止リスク決定原因の比率',
          '停线风险决定原因占比',
          'Tỷ lệ nguyên nhân quyết định',
        )
      }}
    </h2>
    <template v-if="rows.length">
      <div class="cs-bar" role="img" :aria-label="barLabel">
        <div
          v-for="r in rows"
          :key="r.cause"
          :style="{ width: `${r.ratio * 100}%`, background: r.color }"
        ></div>
      </div>
      <ul class="cs-list">
        <li v-for="r in rows" :key="r.cause" data-test="cause-row">
          <span class="cs-swatch" :style="{ background: r.color }" aria-hidden="true"></span>
          <span class="cs-name">{{ r.name }}</span>
          <strong class="num">{{ r.pct }}</strong>
          <span class="cs-count">{{ countText(r.count) }}</span>
        </li>
      </ul>
    </template>
    <p v-else class="cs-empty">
      {{
        t('정지 위험 없음', 'No stop risk', '停止リスクなし', '无停线风险', 'Không có nguy cơ dừng')
      }}
    </p>
    <p class="cs-note">
      {{ t('원인 7종', '7 causes', '原因7種', '7 种原因', '7 nguyên nhân') }}: {{ allCauses }} ({{
        t('0회는 숨김', 'hidden when 0', '0回は非表示', '0 次不显示', 'ẩn khi bằng 0')
      }})
    </p>
  </section>
</template>

<style scoped>
.cs {
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius);
  padding: 16px 18px;
}
h2 {
  margin: 0 0 14px;
  font-size: var(--fs-lg);
}
.cs-bar {
  display: flex;
  height: 28px;
  border-radius: var(--radius);
  overflow: hidden;
}
.cs-list {
  list-style: none;
  margin: 14px 0 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 10px;
  font-size: 14px;
}
.cs-list li {
  display: flex;
  align-items: center;
  gap: 10px;
}
.cs-swatch {
  width: 12px;
  height: 12px;
  border-radius: 2px;
}
.cs-name {
  flex: 1;
}
.cs-count {
  width: 48px;
  text-align: right;
  color: var(--text-2);
}
.cs-empty {
  margin: 0;
  color: var(--text-2);
}
.cs-note {
  margin: 14px 0 0;
  font-size: var(--fs-sm);
  color: var(--text-2);
}
</style>
