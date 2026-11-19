<script setup>
// 관제 화면: 전체 화면 3D + 그 위에 뜨는 서랍·카드 층(ControlOverlay).
// 들어오면 기준정보 → REST 처음 값 → 실시간 연결(plant.start), 나가면 연결을 끊는다(plant.stop).
// 기준정보가 틀리면 빈 바닥 + "기준정보를 확인해 주세요" (관리자에게는 틀린 곳을 더 보여 줌).
// 기준정보가 비었으면(서버 버전 0) 오류가 아니라 "올려 주세요" 안내. 올리면 알림을 받아 새로고침 없이 공장이 나타난다.
import { computed, onMounted, onUnmounted, ref } from 'vue'
import FactoryScene from '@/components/scene/FactoryScene.vue'
import ControlOverlay from '@/components/control/ControlOverlay.vue'
import { usePlantStore } from '@/stores/plant'
import { useSessionStore } from '@/stores/session'
import { SHEET_NAME } from '@/domain/master/sheetDefs'

const MAX_ERRORS = 8

const plant = usePlantStore()
const session = useSessionStore()
const startError = ref('')

const masterError = computed(() => plant.masterError)
const errorRows = computed(() => (plant.masterError?.errors || []).slice(0, MAX_ERRORS))
const moreErrors = computed(() =>
  Math.max(0, (plant.masterError?.errors || []).length - MAX_ERRORS),
)
const where = (e) =>
  [e.sheet ? SHEET_NAME[e.sheet] || e.sheet : null, e.row ? `${e.row}행` : null, e.field]
    .filter(Boolean)
    .join(' · ')

onMounted(async () => {
  try {
    await plant.start()
  } catch (e) {
    startError.value = `실시간 연결을 시작하지 못했습니다: ${e?.message || e}`
  }
})
onUnmounted(() => plant.stop())
</script>

<template>
  <div class="control">
    <FactoryScene class="scene" />
    <ControlOverlay />
    <section v-if="masterError" class="notice" role="alert">
      <h2 class="notice-title">기준정보를 확인해 주세요</h2>
      <template v-if="session.isAdmin">
        <p class="notice-text">{{ masterError.message }}</p>
        <ul v-if="errorRows.length" class="notice-list">
          <li v-for="(e, i) in errorRows" :key="i">
            <span v-if="where(e)" class="notice-where">{{ where(e) }}</span>
            {{ e.message }}
          </li>
        </ul>
        <p v-if="moreErrors" class="notice-text">그 밖에 {{ moreErrors }}개 더 있습니다.</p>
      </template>
      <p v-else class="notice-text">3D 배치를 그릴 수 없습니다. 관리자에게 알려 주세요.</p>
    </section>
    <section v-else-if="plant.masterEmpty" class="notice notice-empty" role="status">
      <h2 class="notice-title">기준정보가 없습니다</h2>
      <p v-if="session.isAdmin" class="notice-text">기준정보를 올려 주세요(관리 → 기준정보).</p>
      <p v-else class="notice-text">
        기준정보가 올라오면 공장이 나타납니다. 관리자에게 알려 주세요.
      </p>
    </section>
    <p v-else-if="plant.loading && !plant.layout" class="loading">기준정보를 불러오는 중입니다</p>
    <p v-if="startError" class="notice notice-small" role="alert">{{ startError }}</p>
  </div>
</template>

<style scoped>
.control {
  position: absolute;
  inset: 0;
}
.scene {
  position: absolute;
  inset: 0;
}
.notice {
  position: absolute;
  top: 24px;
  left: 50%;
  transform: translateX(-50%);
  z-index: 5;
  width: min(560px, calc(100% - 32px));
  max-height: calc(100% - 48px);
  overflow: auto;
  margin: 0;
  padding: 12px 16px;
  color: var(--text);
  background: var(--surface);
  border: 1px solid var(--line-strong);
  border-left: 3px solid var(--warning);
  border-radius: var(--radius);
  box-shadow: var(--shadow);
}
.notice-empty {
  border-left-color: var(--line-strong);
}
.notice-small {
  top: auto;
  bottom: 72px;
  font-size: var(--fs-sm);
}
.notice-title {
  margin: 0 0 6px;
  font-size: var(--fs-lg);
  font-weight: 600;
}
.notice-text {
  margin: 4px 0;
  font-size: var(--fs-md);
  color: var(--text-2);
}
.notice-list {
  margin: 6px 0;
  padding-left: 18px;
  font-size: var(--fs-sm);
}
.notice-list li {
  margin: 2px 0;
}
.notice-where {
  margin-right: 6px;
  font-family: var(--font-mono);
  color: var(--text-2);
}
.loading {
  position: absolute;
  top: 24px;
  left: 50%;
  transform: translateX(-50%);
  z-index: 5;
  margin: 0;
  padding: 6px 12px;
  font-size: var(--fs-sm);
  color: var(--text-2);
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius);
}
</style>
