<script setup>
// 정지 위험 여유시간 추이, 최근 30분 (T3-101, GET /api/line-margins · docs/api/line-margins.md)
// 빈칸(행 없음)은 선을 잇지 않는다. 숫자가 아닌 상태(비움 불가·판단 불가·만차 위험 없음)는 점이 아니라 구간 색.
// 124초(주의)·0초(위험) 기준선. 높이는 한 줄(48px)로 작게, 기록이 없으면 '기록 없음' 한 줄만. 10초에 한 번만 다시 묻는다
import { computed, ref } from 'vue'
import { fetchLineMargins } from '@/api/lineMargins'
import { uiText } from './displayText'
import { buildTrend } from './marginTrend'
import { usePolling } from './usePolling'

const props = defineProps({
  clock: { type: Function, default: () => Date.now() }, // 시험에서 시각 고정용
})

const WINDOW_MS = 30 * 60_000
const REFRESH_MS = 10_000
const VW = 300 // viewBox 너비 (가로는 칸 폭에 맞춰 늘어난다)
const VH = 48

const items = ref([])
const range = ref({ fromMs: 0, toMs: WINDOW_MS })
const error = ref('')
const loaded = ref(false)

const { alive } = usePolling(async () => {
  const toMs = props.clock()
  const fromMs = toMs - WINDOW_MS
  try {
    const rows = await fetchLineMargins(fromMs, toMs)
    if (!alive()) return
    items.value = rows
    range.value = { fromMs, toMs }
    error.value = ''
  } catch (e) {
    if (!alive()) return
    error.value = e?.message || uiText('알 수 없는 오류')
  } finally {
    loaded.value = true
  }
}, REFRESH_MS)

const trend = computed(() => buildTrend(items.value, { ...range.value, width: VW, height: VH }))
const pct = (y) => `${(y / VH) * 100}%`
const LEGEND = [
  { state: 'CANNOT_CLEAR', text: '비움 불가' },
  { state: 'UNKNOWN', text: '판단 불가' },
  { state: 'NO_RISK', text: '만차 위험 없음' },
]
</script>

<template>
  <section class="lm" data-test="margin-trend" :aria-label="uiText('여유 추이 · 최근 30분')">
    <div class="lm-head">
      <span class="ov-label">{{ uiText('여유 추이 · 최근 30분') }}</span>
      <span v-if="items.length && !error" class="lm-legend ov-faint">
        <span v-for="l in LEGEND" :key="l.state" class="lm-key">
          <i class="lm-swatch" :class="`st-${l.state}`" aria-hidden="true"></i>{{ uiText(l.text) }}
        </span>
      </span>
    </div>
    <p v-if="error" class="lm-msg is-critical" role="alert" data-test="trend-error">
      {{ uiText('불러오지 못함') }}: {{ error }}
    </p>
    <p v-else-if="loaded && !items.length" class="lm-msg ov-faint" data-test="trend-empty">
      {{ uiText('기록 없음') }}
    </p>
    <div v-else-if="items.length" class="lm-plot">
      <svg
        :viewBox="`0 0 ${VW} ${VH}`"
        preserveAspectRatio="none"
        role="img"
        :aria-label="uiText('여유 추이 · 최근 30분')"
      >
        <rect
          v-for="(b, i) in trend.bands"
          :key="`b${i}`"
          data-test="trend-band"
          :data-state="b.state"
          :class="`st-${b.state}`"
          :x="b.x"
          y="0"
          :width="b.w"
          :height="VH"
        />
        <line
          data-test="ref-warning"
          class="ref is-warn"
          x1="0"
          :x2="VW"
          :y1="trend.refs.warning"
          :y2="trend.refs.warning"
        />
        <line
          data-test="ref-critical"
          class="ref is-crit"
          x1="0"
          :x2="VW"
          :y1="trend.refs.critical"
          :y2="trend.refs.critical"
        />
        <!-- 점 하나뿐인 조각은 아주 짧은 선(둥근 끝)으로 점처럼 보인다 -->
        <polyline
          v-for="(s, i) in trend.segments"
          :key="`s${i}`"
          data-test="trend-line"
          class="trend"
          :points="
            (s.length > 1
              ? s
              : [
                  { ...s[0], x: s[0].x - 0.5 },
                  { ...s[0], x: s[0].x + 0.5 },
                ]
            )
              .map((p) => `${p.x},${p.y}`)
              .join(' ')
          "
        />
      </svg>
      <span class="lm-ref ov-faint" :style="{ top: pct(trend.refs.warning) }"
        >124{{ uiText('초') }}</span
      >
      <span class="lm-ref ov-faint" :style="{ top: pct(trend.refs.critical) }"
        >0{{ uiText('초') }}</span
      >
    </div>
  </section>
</template>

<style scoped>
.lm {
  padding: 4px 12px 2px;
}
.lm-head {
  display: flex;
  align-items: baseline;
  gap: 8px;
  flex-wrap: wrap;
}
.lm-legend {
  display: flex;
  gap: 8px;
  margin-left: auto;
  font-size: var(--fs-xs);
}
.lm-key {
  display: inline-flex;
  align-items: center;
  gap: 3px;
}
.lm-swatch {
  display: inline-block;
  width: 10px;
  height: 8px;
  border: 1px solid var(--line-strong);
}
.lm-msg {
  margin: 2px 0;
  font-size: var(--fs-sm);
}
.lm-plot {
  position: relative;
  height: 48px;
  margin: 2px 40px 2px 0; /* 오른쪽은 기준선 글자 자리 */
  border: 1px solid var(--line);
}
.lm-plot svg {
  display: block;
  width: 100%;
  height: 100%;
}
.lm-ref {
  position: absolute;
  left: 100%;
  margin-left: 3px;
  transform: translateY(-50%);
  font-size: var(--fs-xs);
  line-height: 1;
  white-space: nowrap;
}
/* 상태 구간: 단색(그라데이션 없음, §8) */
.st-CANNOT_CLEAR {
  fill: var(--critical-bg);
  background: var(--critical-bg);
}
.st-UNKNOWN {
  fill: var(--unknown);
  fill-opacity: 0.25;
  background: var(--unknown);
}
.lm-swatch.st-UNKNOWN {
  opacity: 0.4;
}
.st-NO_RISK {
  fill: var(--line);
  background: var(--line);
}
.ref {
  stroke-width: 1;
  stroke-dasharray: 4 3;
  vector-effect: non-scaling-stroke;
}
.ref.is-warn {
  stroke: var(--warning);
}
.ref.is-crit {
  stroke: var(--critical);
}
.trend {
  fill: none;
  stroke: var(--text);
  stroke-width: 1.5;
  stroke-linecap: round;
  stroke-linejoin: round;
  vector-effect: non-scaling-stroke;
}
</style>
