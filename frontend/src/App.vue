<script setup>
import HealthStatus from '@/components/HealthStatus.vue'
import StatusBoard from '@/components/StatusBoard.vue'
</script>

<template>
  <main>
    <h1>SFaaS 3조</h1>
    <p>뼈대 확인용 화면입니다. 화면 → API → DB가 연결되면 아래가 모두 UP으로 보입니다.</p>
    <HealthStatus />
    <StatusBoard />
  </main>
</template>
