<script setup>
import { onMounted, ref } from 'vue'
import { fetchHealth } from '@/api/health'

const state = ref('loading') // loading | ok | error
const health = ref(null)

async function load() {
  state.value = 'loading'
  try {
    health.value = await fetchHealth()
    state.value = 'ok'
  } catch {
    state.value = 'error'
  }
}

onMounted(load)
</script>

<template>
  <section class="health">
    <h2>연결 상태</h2>
    <p v-if="state === 'loading'">확인 중…</p>
    <p v-else-if="state === 'error'" class="down">API: 연결 실패</p>
    <dl v-else>
      <dt>API</dt>
      <dd class="up">{{ health.status }}</dd>
      <dt>DB</dt>
      <dd :class="health.db === 'UP' ? 'up' : 'down'">{{ health.db }}</dd>
      <dt>DB 시각</dt>
      <dd>{{ health.dbTime ?? '-' }}</dd>
    </dl>
    <button type="button" @click="load">다시 확인</button>
  </section>
</template>

<style scoped>
.health {
  font-family: system-ui, sans-serif;
}
dl {
  display: grid;
  grid-template-columns: max-content 1fr;
  gap: 4px 16px;
}
.up {
  color: #1a7f37;
  font-weight: 600;
}
.down {
  color: #cf222e;
  font-weight: 600;
}
</style>
