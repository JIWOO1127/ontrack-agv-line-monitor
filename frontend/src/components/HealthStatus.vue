<script setup>
import { onMounted, ref } from 'vue'
import { fetchHealth } from '@/api/health'
import { useControlLocale } from '@/domain/controlLocale'

const { t } = useControlLocale()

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
    <h2>{{ t('연결 상태', 'Connection status', '接続状態', '连接状态') }}</h2>
    <p v-if="state === 'loading'">{{ t('확인 중…', 'Checking…', '確認中…', '正在检查…') }}</p>
    <p v-else-if="state === 'error'" class="down">
      {{ t('API: 연결 실패', 'API connection failed', 'API接続に失敗しました', 'API连接失败') }}
    </p>
    <dl v-else>
      <dt>API</dt>
      <dd class="up">{{ health.status }}</dd>
      <dt>DB</dt>
      <dd :class="health.db === 'UP' ? 'up' : 'down'">{{ health.db }}</dd>
      <dt>{{ t('DB 시각', 'Database time', 'データベース時刻', '数据库时间') }}</dt>
      <dd>{{ health.dbTime ?? '-' }}</dd>
    </dl>
    <button type="button" @click="load">
      {{ t('다시 확인', 'Check again', '再確認', '重新检查') }}
    </button>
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
