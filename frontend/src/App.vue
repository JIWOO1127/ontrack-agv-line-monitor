<script setup>
import { computed, watchEffect } from 'vue'
import { useRoute } from 'vue-router'
import AppHeader from '@/components/layout/AppHeader.vue'
import { syncDocumentLocale } from '@/router'

const route = useRoute()
// 로그인 화면에는 헤더가 없다. 처음 경로를 고르는 동안(matched 비어 있음)에도 숨긴다.
const showHeader = computed(() => route.matched.length > 0 && !route.meta.public)
watchEffect(() => syncDocumentLocale(route))
</script>

<template>
  <div class="app">
    <AppHeader v-if="showHeader" />
    <main class="app-main" :class="{ 'is-fullscreen': route.meta.fullscreen }">
      <RouterView />
    </main>
  </div>
</template>

<style scoped>
.app {
  display: flex;
  flex-direction: column;
  height: 100%;
}
.app-main {
  position: relative;
  flex: 1;
  min-height: 0;
  overflow: auto;
}
/* 관제 화면은 헤더 아래 전체를 3D가 쓴다 */
.app-main.is-fullscreen {
  overflow: hidden;
}
</style>
