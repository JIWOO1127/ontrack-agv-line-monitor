<script setup>
import { uiText } from '../control/displayText'
// 충전소 카드: 충전 자리별 AGV(배터리·충전 중), 충전하러 오는 AGV, 충전기·충전 기준(기준정보)
// 계산은 domain/chargers.js. AGV를 누르면 AGV 카드
import { computed } from 'vue'
import { AGV_KIND_LABEL, label } from '../control/format'
import OvIcon from '../control/OvIcon.vue'
import '../control/overlay.css'

const props = defineProps({
  info: { type: Object, required: true }, // chargerInfo() 결과
})
const emit = defineEmits(['close', 'select', 'camera'])

const used = computed(() => props.info.slots.filter((s) => s.agv).length)
</script>

<template>
  <aside
    class="ov-card ov-panel"
    :aria-label="`${uiText('충전소')} ${info.zoneId} ${uiText('상세')}`"
  >
    <div class="ov-card-head">
      <span class="mono ov-card-id">{{ info.zoneId }}</span>
      <span class="ov-muted">{{ info.name }}</span>
      <button
        type="button"
        class="ov-btn icon ov-close"
        :aria-label="uiText('닫기')"
        :title="uiText('닫기 (Esc)')"
        @click="emit('close')"
      >
        <OvIcon name="close" :size="14" />
      </button>
    </div>
    <dl class="ov-props">
      <dt>{{ uiText('대상') }}</dt>
      <dd data-test="charger-kind">
        {{ info.agvKind ? label(AGV_KIND_LABEL, info.agvKind) : '—' }}
      </dd>
      <dt>{{ uiText('사용') }}</dt>
      <dd data-test="charger-used">
        <span class="mono">{{ used }}/{{ info.slots.length }}</span
        >{{ uiText('자리') }}
      </dd>
      <dt>{{ uiText('충전 기준') }}</dt>
      <dd data-test="charger-rule">
        <template v-if="info.batteryLow != null || info.batteryFull != null">
          <span class="mono">{{ info.batteryLow ?? '—' }}%</span> {{ uiText('이하 진입 →') }}
          <span class="mono">{{ info.batteryFull ?? '—' }}%</span> {{ uiText('완료') }}
        </template>
        <span v-else class="ov-muted">{{ uiText('기준정보 없음') }}</span>
        <span v-if="info.chargeRate != null" class="ov-muted">
          {{ uiText('· 초당') }} <span class="mono">{{ info.chargeRate }}</span
          >%p</span
        >
      </dd>
      <template v-for="c in info.chargers" :key="c.id">
        <dt>{{ uiText('충전기') }}</dt>
        <dd>
          <span class="mono">{{ c.id }}</span> {{ c.name }} · <span class="mono">{{ c.qty }}</span
          >{{ uiText('기') }}
        </dd>
      </template>
    </dl>

    <div class="ov-sec-title">
      <span>{{ uiText('충전 자리') }}</span>
    </div>
    <div v-if="!info.slots.length" class="ov-empty">
      {{ uiText('기준정보에 충전 스테이션 없음') }}
    </div>
    <component
      :is="s.agv ? 'button' : 'div'"
      v-for="s in info.slots"
      :key="s.stationId"
      :type="s.agv ? 'button' : undefined"
      class="slot"
      :class="{ static: !s.agv }"
      data-test="charger-slot"
      @click="s.agv && emit('select', 'agv', s.agv.agvId)"
    >
      <span class="nm">{{ s.name }}</span>
      <template v-if="s.agv">
        <span class="mono">{{ s.agv.agvId }}</span>
        <span class="mono" :class="{ 'is-warning': s.agv.low }">{{
          s.agv.battery != null ? `${s.agv.battery}%` : '—'
        }}</span>
        <b>{{ s.agv.charging ? uiText('충전 중') : uiText('서 있음') }}</b>
      </template>
      <span v-else class="ov-muted">{{ uiText('비어 있음') }}</span>
    </component>

    <template v-if="info.coming.length">
      <div class="ov-sec-title">
        <span
          >{{ uiText('오는 중') }} <span class="mono">{{ info.coming.length }}</span></span
        >
      </div>
      <button
        v-for="c in info.coming"
        :key="c.taskId"
        type="button"
        class="slot"
        data-test="charger-coming"
        :disabled="!c.agvId"
        @click="c.agvId && emit('select', 'agv', c.agvId)"
      >
        <span class="mono nm">{{ c.agvId || uiText('AGV 배정 전') }}</span>
        <span class="mono">{{ c.battery != null ? `${c.battery}%` : '—' }}</span>
        <span class="mono ov-muted">{{ c.taskId }}</span>
      </button>
    </template>

    <div class="ov-card-foot">
      <span v-if="!info.chargingKnown" class="ov-faint" data-test="charging-guess">{{
        uiText('충전 중 = 충전 자리에 서 있는 AGV (서버 충전 신호 전)')
      }}</span>
      <span v-else />
      <button
        type="button"
        class="ov-btn primary"
        data-test="act-focus"
        @click="emit('camera', 'focus')"
      >
        <OvIcon name="focus" :size="13" /> {{ uiText('3D에서 보기') }}
      </button>
    </div>
  </aside>
</template>

<style scoped>
.slot {
  display: grid;
  grid-template-columns: 1fr auto auto auto;
  gap: 10px;
  align-items: center;
  width: 100%;
  padding: 7px 12px;
  border: 0;
  border-bottom: 1px solid var(--line);
  background: var(--surface);
  text-align: left;
  cursor: pointer;
}
.slot.static {
  grid-template-columns: 1fr auto;
  cursor: default;
}
.slot:not(.static):hover {
  background: var(--surface-2);
}
</style>
