<script setup>
import { uiText } from './displayText'
// 관제 3D 범례 (목업 FE-MAP-04): AGV 종류 · 운송 화물 · 설비·경보 색.
// 색은 3D와 같은 곳(scene/colors.js, 기준정보 부품군 PART_FAMILIES)에서 읽는다.
import { computed } from 'vue'
import { AGV_KIND, COLORS, equipColor } from '../scene/colors'
import OvIcon from './OvIcon.vue'

const props = defineProps({
  layout: { type: Object, default: null }, // buildLayout 결과 (PART_FAMILIES)
  open: { type: Boolean, default: true },
})
const emit = defineEmits(['toggle'])

const agvs = Object.values(AGV_KIND)
// 운송 화물: 기준정보 부품군 순서 그대로 + 라인 위 차체(무채색)
const cargos = computed(() => [
  ...Object.values(props.layout?.PART_FAMILIES || {}).map((f) => ({
    label: f.label,
    color: f.color,
  })),
  { label: '라인 위 차체 (무채색)', color: COLORS.bodyOnLine },
])
const states = [
  { label: '정상 (가동·대기)', color: equipColor('RUN'), line: true },
  { label: '컨베이어 가동 (채움·흐름)', color: COLORS.conveyorRun, line: true },
  // 라인 막힘 경보(LINE_BLOCKED)가 열린 구역은 배너와 같은 빨강 (T3-81, sceneLayout.zoneStates)
  { label: '결품·정지·설비 막힘', color: equipColor('STOP') },
  { label: '고장 · 라인 막힘 (경보)', color: equipColor('DOWN') },
  { label: '통신 끊김·모름', color: equipColor('UNKNOWN') },
  { label: 'AGV 위험 (빨간 바닥 고리, 미확인이면 퍼짐)', color: COLORS.critical },
  { label: 'AGV 주의 (주황 바닥 고리)', color: COLORS.warning },
]
</script>

<template>
  <section class="lg ov-panel" :aria-label="uiText('범례')" data-test="legend">
    <button
      type="button"
      class="lg-head"
      :aria-expanded="open"
      data-test="legend-toggle"
      @click="emit('toggle')"
    >
      <span>{{ uiText('범례') }}</span>
      <OvIcon :name="open ? 'chev-up' : 'chev-down'" :size="12" />
    </button>
    <div v-if="open" class="lg-body">
      <h4>AGV</h4>
      <ul>
        <li v-for="a in agvs" :key="a.label">
          <i class="sw" :style="{ background: a.color }" />{{ uiText(a.label) }}
        </li>
      </ul>
      <h4>{{ uiText('운송 화물') }}</h4>
      <ul data-test="legend-cargo">
        <li v-for="c in cargos" :key="c.label">
          <i class="sw" :style="{ background: c.color }" />{{ uiText(c.label) }}
        </li>
      </ul>
      <h4>{{ uiText('설비 · 경보') }}</h4>
      <ul>
        <li v-for="s in states" :key="s.label">
          <i class="sw" :class="{ line: s.line }" :style="{ background: s.color }" />{{
            uiText(s.label)
          }}
        </li>
      </ul>
      <p class="note">
        {{ uiText('공장 설비는 모두 흰색. 색은 이상일 때만') }}<br />{{
          uiText('구역 라벨 ①② = 셀 설비 상태')
        }}
      </p>
    </div>
  </section>
</template>

<style scoped>
.lg {
  width: 188px;
  font-size: var(--fs-sm);
  overflow: hidden;
}
.lg-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
  height: 28px;
  padding: 0 10px;
  border: 0;
  background: var(--surface);
  color: var(--text);
  font-size: var(--fs-sm);
  cursor: pointer;
}
.lg-body {
  padding: 4px 10px 10px;
  border-top: 1px solid var(--line);
}
h4 {
  margin: 8px 0 4px;
  font-size: var(--fs-sm);
  font-weight: 400;
  color: var(--text-3);
}
ul {
  margin: 0;
  padding: 0;
  list-style: none;
}
li {
  display: flex;
  align-items: center;
  gap: 8px;
  line-height: 20px;
  color: var(--text-2);
}
.sw {
  flex: none;
  width: 14px;
  height: 8px;
  border-radius: 1px;
}
.sw.line {
  border: 1px solid var(--line-strong);
}
.note {
  margin: 8px 0 0;
  color: var(--text-3);
  line-height: 1.5;
}
</style>
