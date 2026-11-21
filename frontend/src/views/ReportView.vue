<script setup>
// /report 화면 진입점. 공통 틀과 종류별 본문은 views/report/ 에 있다 (종류는 쿼리 ?type=).
import ReportShell from './report/ReportShell.vue'

defineProps({ type: { type: String, default: '' } })
</script>

<template>
  <ReportShell :type="type" />
</template>
