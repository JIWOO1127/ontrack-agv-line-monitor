<script setup>
// 여유시간 분석 큰 그래프 (T3-107). 선·구간 색은 관제 화면 추이와 같은 계산(buildTrend)을 쓴다.
// 정지 위험 구간마다 가장 낮은 지점에 빨간 동그라미 + 번호, 비움 불가 구간은 그래프 맨 아래.
// 동그라미에 마우스(또는 키보드 포커스)를 올리면 검은 말풍선. 표에서 고른 구간(highlightNo)도 말풍선을 띄운다
import { computed, ref } from 'vue'
import { useControlLocale } from '@/domain/controlLocale'
import { uiText } from '@/components/control/displayText'
import { buildTrend, trendScale, Y_MAX, Y_MIN } from '@/components/control/marginTrend'
import { timeTicks } from '@/domain/marginAnalysis'
import { causeText, durText, hms, minMarginText, secText, stopRiskName } from './marginText'

const props = defineProps({
  items: { type: Array, required: true },
  intervals: { type: Array, required: true },
  gaps: { type: Array, required: true },
  fromMs: { type: Number, required: true },
  toMs: { type: Number, required: true },
  highlightNo: { type: Number, default: null },
})

const { t } = useControlLocale()

const W = 1200 // 그림 폭 (viewBox, 가로는 칸에 맞춰 늘어난다)
const PH = 240 // 그림 높이
const TOP = 20 // 위 여백
const TIP_W = 236

const size = computed(() => ({ fromMs: props.fromMs, toMs: props.toMs, width: W, height: PH }))
const trend = computed(() => buildTrend(props.items, size.value))
const scale = computed(() => trendScale(size.value))

const yTicks = [Y_MAX, 124, 0, Y_MIN].map((v) => ({ v, label: secText(v) }))
const xTicks = computed(() =>
  timeTicks(props.fromMs, props.toMs).map((ms) => ({
    x: scale.value.x(ms),
    label: hms(ms).slice(0, 5),
  })),
)
const gapRects = computed(() =>
  props.gaps.map((g) => ({
    x: scale.value.x(g.start),
    w: scale.value.x(g.end) - scale.value.x(g.start),
  })),
)

// 동그라미 위치: 숫자 구간은 최저 여유 높이, 비움 불가는 맨 아래
const dots = computed(() =>
  props.intervals.map((iv) => ({
    ...iv,
    cx: scale.value.x(iv.lowestAt),
    cy: iv.cannotClear ? PH - 10 : scale.value.y(iv.minMarginS),
  })),
)

const hoverNo = ref(null)
const shownNo = computed(() => hoverNo.value ?? props.highlightNo)
const tipLines = (d) => [
  `${stopRiskName(d.no)} · ${hms(d.startAt)}`,
  `${t('최저 여유', 'Lowest margin', '最低余裕', '最低余量', 'Biên thấp nhất')} ${minMarginText(d)} · ${t('길이', 'Length', '長さ', '时长', 'Thời lượng')} ${durText(d.durationS)}`,
  `${t('결정 원인', 'Deciding cause', '決定原因', '决定原因', 'Nguyên nhân quyết định')} ${causeText(d.primaryCause)}`,
]
const tip = computed(() => {
  const d = dots.value.find((x) => x.no === shownNo.value)
  if (!d) return null
  // 오른쪽 끝 가까우면 왼쪽에 띄운다
  const x = d.cx + 14 + TIP_W > W ? d.cx - 14 - TIP_W : d.cx + 14
  const y = Math.max(0, Math.min(PH - 78, d.cy - 39))
  return { x, y, lines: tipLines(d) }
})
</script>

<template>
  <svg
    class="mc"
    :viewBox="`-56 0 ${W + 76} ${PH + TOP + 32}`"
    role="img"
    :aria-label="
      t(
        `BF 여유시간 그래프, 정지 위험 구간 ${intervals.length}개`,
        `BF margin chart, ${intervals.length} stop-risk periods`,
        `BF余裕時間グラフ、停止リスク区間 ${intervals.length} 件`,
        `BF 余量图，停线风险区间 ${intervals.length} 个`,
        `Biểu đồ biên BF, ${intervals.length} khoảng nguy cơ dừng`,
      )
    "
  >
    <g :transform="`translate(0,${TOP})`">
      <!-- 상태 구간(비움 불가·판단 불가·만차 위험 없음) -->
      <g v-for="(b, i) in trend.bands" :key="`b${i}`">
        <rect
          data-test="chart-band"
          :data-state="b.state"
          :class="`st-${b.state}`"
          :x="b.x"
          y="0"
          :width="b.w"
          :height="PH"
        />
        <text
          v-if="b.state === 'NO_RISK' && b.w > 90"
          class="band-label"
          :x="b.x + b.w / 2"
          y="16"
          text-anchor="middle"
        >
          {{ uiText('만차 위험 없음') }}
        </text>
      </g>
      <!-- 기록 없는 시간 -->
      <g v-for="(g, i) in gapRects" :key="`g${i}`">
        <rect data-test="chart-gap" class="gap" :x="g.x" y="0" :width="g.w" :height="PH" />
        <text v-if="g.w > 56" class="gap-label" :x="g.x + g.w / 2" y="16" text-anchor="middle">
          {{ uiText('기록 없음') }}
        </text>
      </g>
      <!-- 눈금 -->
      <g v-for="(x, i) in xTicks" :key="`x${i}`">
        <line class="grid" :x1="x.x" :x2="x.x" y1="0" :y2="PH" />
        <text class="tick" :x="x.x" :y="PH + 20" text-anchor="middle">{{ x.label }}</text>
      </g>
      <text
        v-for="y in yTicks"
        :key="`y${y.v}`"
        class="tick"
        x="-8"
        :y="scale.y(y.v) + 4"
        text-anchor="end"
      >
        {{ y.label }}
      </text>
      <!-- 0초 아래(정지 위험 영역)는 아주 연한 빨강, 기준선 124초(주의)·0초(정지 위험) -->
      <rect
        class="below-zero"
        x="0"
        :y="trend.refs.critical"
        :width="W"
        :height="PH - trend.refs.critical"
      />
      <line class="ref is-warn" x1="0" :x2="W" :y1="trend.refs.warning" :y2="trend.refs.warning" />
      <line
        class="ref is-crit"
        x1="0"
        :x2="W"
        :y1="trend.refs.critical"
        :y2="trend.refs.critical"
      />
      <!-- 여유시간 선 (빈칸에서 끊김) -->
      <polyline
        v-for="(s, i) in trend.segments"
        :key="`s${i}`"
        data-test="chart-line"
        class="trend"
        :points="
          (s.length > 1
            ? s
            : [
                { ...s[0], x: s[0].x - 1 },
                { ...s[0], x: s[0].x + 1 },
              ]
          )
            .map((p) => `${p.x},${p.y}`)
            .join(' ')
        "
      />
      <!-- 정지 위험 구간: 빨간 동그라미 + 번호 -->
      <g
        v-for="d in dots"
        :key="`d${d.no}`"
        data-test="risk-dot"
        :data-no="d.no"
        class="dot"
        :class="{ 'is-active': d.no === shownNo }"
        tabindex="0"
        :aria-label="tipLines(d).join(', ')"
        @mouseenter="hoverNo = d.no"
        @mouseleave="hoverNo = null"
        @focus="hoverNo = d.no"
        @blur="hoverNo = null"
      >
        <circle class="dot-hit" :cx="d.cx" :cy="d.cy" r="14" />
        <circle class="dot-ring" :cx="d.cx" :cy="d.cy" :r="d.no === shownNo ? 11 : 9" />
        <circle class="dot-core" :cx="d.cx" :cy="d.cy" r="3" />
        <text class="dot-no" :x="d.cx" :y="d.cy - 15" text-anchor="middle">{{ d.no }}</text>
      </g>
      <!-- 말풍선 -->
      <g
        v-if="tip"
        data-test="risk-tooltip"
        class="tip"
        :transform="`translate(${tip.x},${tip.y})`"
      >
        <rect :width="TIP_W" height="78" rx="4" />
        <text
          v-for="(l, i) in tip.lines"
          :key="i"
          x="12"
          :y="22 + i * 20"
          :class="{ 'tip-head': i === 0 }"
        >
          {{ l }}
        </text>
      </g>
    </g>
  </svg>
</template>

<style scoped>
.mc {
  display: block;
  width: 100%;
  height: auto;
  font-family: var(--font-sans);
}
.st-CANNOT_CLEAR {
  fill: var(--critical-bg);
}
.st-UNKNOWN {
  fill: var(--unknown);
  fill-opacity: 0.25;
}
.st-NO_RISK {
  fill: var(--surface-3);
}
.band-label,
.gap-label,
.tick {
  font-size: 12px;
  fill: var(--text-2);
}
.gap {
  fill: var(--surface);
  stroke: var(--line);
  stroke-dasharray: 3 3;
}
.grid {
  stroke: var(--surface-3);
  stroke-width: 1;
}
.below-zero {
  fill: var(--critical);
  fill-opacity: 0.05;
}
.ref {
  stroke-width: 1.5;
  stroke-dasharray: 6 4;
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
  stroke-width: 2;
  stroke-linejoin: round;
  stroke-linecap: round;
}
.dot {
  cursor: pointer;
  outline: none;
}
.dot-hit {
  fill: transparent;
}
.dot-ring {
  fill: none;
  stroke: var(--critical);
  stroke-width: 2.5;
}
.dot.is-active .dot-ring {
  stroke-width: 3.5;
}
.dot:focus-visible .dot-ring {
  stroke: var(--select);
}
.dot-core {
  fill: var(--critical);
}
.dot-no {
  font-size: 12px;
  font-weight: 700;
  fill: var(--critical);
}
.tip rect {
  fill: var(--text);
}
.tip text {
  font-size: 12px;
  fill: var(--line);
}
.tip .tip-head {
  fill: var(--text-inverse);
  font-weight: 700;
}
</style>
