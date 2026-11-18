<script setup>
// 운송 작업 이력 (T3-51, 목업 07 '운송 작업'): FMS task 목록.
// 서버는 진행 중 task 전부와 끝난 지 30분 안의 task만 준다(docs/api/tracking.md). 그보다 오래된 기록은 서버 이력 API 뒤.
import { computed, onMounted, ref } from 'vue'
import { fetchTasks } from '@/api/plant'
import {
  LEG_LABEL,
  TASK_STATUS_LABEL,
  TASK_TYPE_LABEL,
  hms,
  label,
  mdhms,
} from '@/components/control/format'
import { assignText, filterTasks, sortTasks, taskCsv, taskSummary } from '@/domain/taskHistory'
import { csvName } from '@/domain/historyExport'
import { downloadText } from '@/components/plans/planTemplate'

const list = ref([])
const loading = ref(false)
const error = ref('')
const loadedAt = ref(null)
const filter = ref({ group: '', type: '', text: '' })

async function load() {
  loading.value = true
  try {
    list.value = sortTasks(await fetchTasks())
    error.value = ''
    loadedAt.value = Date.now()
  } catch (e) {
    error.value = `운송 작업을 불러오지 못했습니다: ${e?.message || '알 수 없는 오류'}`
  } finally {
    loading.value = false
  }
}
onMounted(load)

const rows = computed(() => filterTasks(list.value, filter.value))
const sum = computed(() => taskSummary(list.value))
const types = computed(() => [...new Set(list.value.map((t) => t.type).filter(Boolean))])
const exportCsv = () => downloadText(csvName('운송작업'), taskCsv(rows.value))
</script>

<template>
  <section class="pv-card" aria-label="운송 작업 이력">
    <header class="pv-card-head">
      <h2>운송 작업</h2>
      <span class="sub" data-test="task-sum"
        ><span class="mono">{{ rows.length }}</span
        >건 · 진행 중 <span class="mono">{{ sum.open }}</span> · 완료
        <span class="mono">{{ sum.done }}</span> · 막힘
        <span class="mono">{{ sum.blocked }}</span> · 재배정
        <span class="mono">{{ sum.reassigned }}</span></span
      >
      <span v-if="loadedAt" class="sub pv-right mono">{{ hms(loadedAt) }} 기준</span>
      <button
        type="button"
        class="pv-btn"
        :class="{ 'pv-right': !loadedAt }"
        :disabled="loading"
        data-test="reload"
        @click="load"
      >
        {{ loading ? '읽는 중…' : '새로 고침' }}
      </button>
      <button
        type="button"
        class="pv-btn"
        :disabled="!rows.length"
        data-test="csv"
        @click="exportCsv"
      >
        CSV 내보내기
      </button>
    </header>

    <div class="hs-filters">
      <label
        >상태
        <select v-model="filter.group" data-test="f-group">
          <option value="">전체</option>
          <option value="open">진행 중</option>
          <option value="done">끝남</option>
          <option value="blocked">막힘</option>
        </select>
      </label>
      <label
        >종류
        <select v-model="filter.type" data-test="f-type">
          <option value="">전체</option>
          <option v-for="t in types" :key="t" :value="t">{{ label(TASK_TYPE_LABEL, t) }}</option>
        </select>
      </label>
      <label
        >찾기
        <input
          v-model="filter.text"
          type="search"
          placeholder="task, 차체 번호, AGV, 스테이션"
          data-test="f-text"
      /></label>
    </div>
    <p class="hs-scope">
      진행 중인 작업 전부와 끝난 지 30분 안의 작업입니다. 그보다 오래된 기록은 서버 이력 API가
      생기면 보입니다.
    </p>
    <p v-if="error" class="hs-err" role="alert" data-test="error">{{ error }}</p>

    <div class="hs-tbl">
      <table>
        <thead>
          <tr>
            <th>task</th>
            <th>종류</th>
            <th>차체</th>
            <th>상태</th>
            <th>출발 → 도착</th>
            <th>AGV</th>
            <th>배정</th>
            <th>갱신</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="t in rows" :key="t.taskId" data-test="task-row">
            <td class="mono">
              <b>{{ t.taskId }}</b>
            </td>
            <td>
              {{ label(TASK_TYPE_LABEL, t.type) }}
              <span v-if="t.leg" class="hs-muted">{{ LEG_LABEL[t.leg] }}</span>
            </td>
            <td class="mono">{{ t.bodyNo ?? '—' }}</td>
            <td :class="{ 'hs-bad': t.status === 'BLOCKED' || t.status === 'FAILED' }">
              {{ label(TASK_STATUS_LABEL, t.status) }}
              <div v-if="t.blockCause" class="hs-muted" data-test="task-block">
                {{ t.blockCause }}
              </div>
            </td>
            <td class="mono">{{ t.fromStation || '—' }} → {{ t.toStation || '—' }}</td>
            <td class="mono">{{ t.agvId ?? '—' }}</td>
            <td data-test="task-assign">{{ assignText(t) || '—' }}</td>
            <td class="mono">{{ mdhms(t.updatedAt) }}</td>
          </tr>
          <tr v-if="!rows.length">
            <td colspan="8" class="empty">
              {{
                loading
                  ? '불러오는 중'
                  : list.length
                    ? '조건에 맞는 작업이 없습니다.'
                    : '운송 작업이 없습니다.'
              }}
            </td>
          </tr>
        </tbody>
      </table>
    </div>
  </section>
</template>
