<script setup>
// 기준정보 2D 배치 평면 (목업 FE-MST-04): 구역 상자 · 차체/부품 통로(간선) · 정차·충전·대기 노드.
// 좌표는 기준정보 그대로(m, y 아래로). 3D와 같은 buildLayout 결과를 읽는다.
import { computed } from 'vue'
import { useControlLocale } from '@/domain/controlLocale'
const { t } = useControlLocale()

const props = defineProps({
  layout: { type: Object, default: null },
})

const W = computed(() => props.layout?.FACTORY?.width || 100)
const D = computed(() => props.layout?.FACTORY?.depth || 60)
const zones = computed(() => props.layout?.ZONES || [])
const nodeById = computed(() => props.layout?.nodeById || {})
const edges = computed(() =>
  (props.layout?.EDGES || [])
    .map(([a, b], i) => ({ i, a: nodeById.value[a], b: nodeById.value[b] }))
    .filter((e) => e.a && e.b),
)
// 통로 위 지나는 점(aisle)은 그리지 않고, 멈추는 곳만 동그라미
const stops = computed(() =>
  (props.layout?.NODES || []).filter((n) => n.kind && n.kind !== 'aisle'),
)
const fontSize = computed(() => Math.max(1.2, Math.min(W.value, D.value) / 40))
</script>

<template>
  <figure class="lp" data-test="layout-plan">
    <svg
      v-if="layout"
      :viewBox="`-1 -1 ${W + 2} ${D + 2}`"
      preserveAspectRatio="xMidYMid meet"
      role="img"
      :aria-label="t('공장 배치 평면', 'Factory layout plan', '工場配置図', '工厂布局图')"
    >
      <rect class="floor" x="0" y="0" :width="W" :height="D" />
      <g v-for="z in zones" :key="z.id" data-test="plan-zone">
        <rect class="zone" :x="z.x" :y="z.y" :width="z.w" :height="z.d" />
        <text
          class="zid"
          :x="z.x + z.w / 2"
          :y="z.y + z.d / 2"
          :font-size="fontSize"
          text-anchor="middle"
          dominant-baseline="middle"
        >
          {{ z.id }}
        </text>
      </g>
      <line
        v-for="e in edges"
        :key="e.i"
        :class="['edge', e.a.network === 'BODY' ? 'body' : 'part']"
        :x1="e.a.x"
        :y1="e.a.y"
        :x2="e.b.x"
        :y2="e.b.y"
        data-test="plan-edge"
      />
      <circle
        v-for="n in stops"
        :key="n.id"
        :class="['stop', n.network === 'BODY' ? 'body' : 'part']"
        :cx="n.x"
        :cy="n.y"
        :r="fontSize * 0.45"
        data-test="plan-stop"
      >
        <title>{{ n.label || n.id }}</title>
      </circle>
    </svg>
    <div v-else class="empty">
      {{
        t(
          '배치를 만들 수 없습니다',
          'Layout cannot be rendered',
          '配置を表示できません',
          '无法显示布局',
        )
      }}
    </div>
    <figcaption class="legend">
      <span><i class="ln body" />{{ t('차체 통로', 'Body route', '車体通路', '车身通道') }}</span>
      <span
        ><i class="ln part" />{{ t('부품 통로', 'Parts route', '部品通路', '零部件通道') }}</span
      >
      <span
        ><i class="dot" />{{
          t('정차·충전·대기', 'Stop · charge · wait', '停車・充電・待機', '停车·充电·等待')
        }}</span
      >
    </figcaption>
  </figure>
</template>

<style scoped>
.lp {
  margin: 0;
  display: flex;
  flex-direction: column;
  gap: 6px;
}
svg {
  width: 100%;
  height: auto;
  max-height: 420px;
  background: var(--surface-2);
}
.floor {
  fill: var(--surface-2);
}
.zone {
  fill: var(--surface);
  stroke: var(--line-strong);
  stroke-width: 0.15;
}
.zid {
  fill: var(--text-2);
  font-family: var(--font-mono);
}
.edge {
  stroke-width: 0.35;
  stroke-linecap: round;
}
.edge.body,
.stop.body {
  stroke: var(--agv-body);
}
.edge.part,
.stop.part {
  stroke: var(--agv-part);
}
.stop {
  fill: var(--surface);
  stroke-width: 0.3;
}
.empty {
  padding: 24px;
  color: var(--text-3);
  text-align: center;
}
.legend {
  display: flex;
  gap: 16px;
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.legend span {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.ln {
  width: 18px;
  height: 3px;
}
.ln.body {
  background: var(--agv-body);
}
.ln.part {
  background: var(--agv-part);
}
.dot {
  width: 8px;
  height: 8px;
  border: 1.5px solid var(--text-2);
  border-radius: 50%;
}
</style>
