<script setup>
// 경보·권고 이력 (화면 설계서 §4, S15): 발생·확인(누가)·해제 시각과 해소 시간(해제 − 발생).
// 서버는 열린 것 전부 + 최근 해제 50건만 준다(docs/api/alerts.md). 기간 조회는 11/18 API 뒤.
// 이번 주 제외(서지우): "시스템 조치"·"영향 차량" 열.
import { computed, onMounted, ref } from 'vue'
import { fetchAlertHistory } from '@/api/history'
import {
  ALERT_KIND_LABEL,
  ALERT_STATE_LABEL,
  LEVEL_LABEL,
  label,
  mdhms,
  hms,
} from '@/components/control/format'
import { durText, filterAlerts, resolveSec, resolveSummary, sortAlerts } from '@/domain/history'
import { alertCsv, csvName } from '@/domain/historyExport'
import { downloadText } from '@/components/plans/planTemplate'

// 지금 거른 행 그대로 CSV로 (목업 07 'CSV 내보내기')
const exportCsv = () => downloadText(csvName('경보'), alertCsv(rows.value))

const list = ref([])
const loading = ref(false)
const error = ref('')
const loadedAt = ref(null)
const filter = ref({ state: '', kind: '', text: '' })
const selectedId = ref(null)

async function load() {
  loading.value = true
  try {
    list.value = sortAlerts(await fetchAlertHistory())
    error.value = ''
    loadedAt.value = Date.now()
  } catch (e) {
    error.value = `경보 이력을 불러오지 못했습니다: ${e?.message || '알 수 없는 오류'}`
  } finally {
    loading.value = false
  }
}
onMounted(load)

const rows = computed(() => filterAlerts(list.value, filter.value))
const kinds = computed(() => [...new Set(list.value.map((a) => a.kind).filter(Boolean))])
const summary = computed(() => resolveSummary(rows.value))
const selected = computed(() => list.value.find((a) => a.id === selectedId.value) || null)

const levelClass = (lv) =>
  lv === 'CRITICAL' ? 'is-critical' : lv === 'WARNING' ? 'is-warning' : ''
const isRecommendation = (a) => a.kind === 'LINE_STOP_RISK' || a.kind === 'INSPECTION_IDLE'

function marginText(a) {
  if (a.marginSec != null) return `${a.marginSec}초`
  if (a.marginState === 'CANNOT_CLEAR') return 'BF를 비울 수 없음'
  if (a.marginState === 'NO_RISK') return '찰 일 없음'
  return '—'
}
function toggle(id) {
  selectedId.value = selectedId.value === id ? null : id
}
</script>

<template>
  <div class="hs-split">
    <section class="pv-card" aria-label="경보·권고 이력">
      <header class="pv-card-head">
        <h2>경보·권고</h2>
        <span class="sub"
          ><span class="mono">{{ rows.length }}</span
          >건 · 해제 <span class="mono">{{ summary.count }}</span
          >건 · 평균 해소
          <span class="mono" data-test="avg-resolve">{{ durText(summary.avgSec) }}</span> · 최대
          <span class="mono">{{ durText(summary.maxSec) }}</span></span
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
          <select v-model="filter.state" data-test="f-state">
            <option value="">전체</option>
            <option v-for="(t, k) in ALERT_STATE_LABEL" :key="k" :value="k">{{ t }}</option>
          </select>
        </label>
        <label
          >종류
          <select v-model="filter.kind" data-test="f-kind">
            <option value="">전체</option>
            <option v-for="k in kinds" :key="k" :value="k">{{ label(ALERT_KIND_LABEL, k) }}</option>
          </select>
        </label>
        <label
          >대상 <input v-model="filter.text" type="search" placeholder="BF, Q-CV1, AGV-B01"
        /></label>
      </div>
      <p class="hs-scope">
        열린 경보 전부와 최근 해제된 50건 안에서 찾습니다. 기간 조회는 준비 중입니다.
      </p>
      <p v-if="error" class="hs-err" role="alert" data-test="error">{{ error }}</p>

      <div class="hs-tbl">
        <table>
          <thead>
            <tr>
              <th>단계</th>
              <th>종류</th>
              <th>대상</th>
              <th>상태</th>
              <th>발생</th>
              <th>확인</th>
              <th>해제</th>
              <th>해소 시간</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="a in rows"
              :key="a.id"
              class="hs-row"
              :class="{ 'is-selected': a.id === selectedId }"
              tabindex="0"
              data-test="alert-row"
              @click="toggle(a.id)"
              @keydown.enter="toggle(a.id)"
            >
              <td>
                <span class="hs-level" :class="levelClass(a.level)">{{
                  label(LEVEL_LABEL, a.level)
                }}</span>
              </td>
              <td>{{ label(ALERT_KIND_LABEL, a.kind) }}</td>
              <td class="mono">{{ a.target ?? '—' }}</td>
              <td :class="{ 'hs-bad': a.state === 'OPEN' }">
                {{ label(ALERT_STATE_LABEL, a.state) }}
              </td>
              <td class="mono">{{ mdhms(a.openedAt) }}</td>
              <td>
                <template v-if="a.ackedAt != null"
                  ><span class="mono">{{ hms(a.ackedAt) }}</span>
                  <span class="hs-muted">{{ a.ackedBy ?? '' }}</span></template
                >
                <span v-else class="hs-muted">—</span>
              </td>
              <td class="mono">{{ a.clearedAt != null ? mdhms(a.clearedAt) : '—' }}</td>
              <td class="mono" data-test="resolve">
                <template v-if="a.state === 'CLEARED'">{{ durText(resolveSec(a)) }}</template>
                <span v-else class="hs-muted">진행 중</span>
              </td>
            </tr>
            <tr v-if="!rows.length">
              <td colspan="8" class="empty">
                {{
                  loading
                    ? '불러오는 중'
                    : list.length
                      ? '조건에 맞는 경보가 없습니다.'
                      : '경보 기록이 없습니다.'
                }}
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <div v-if="selected" class="hs-detail">
      <aside class="ov-panel hs-panel" aria-label="경보 상세" data-test="alert-detail">
        <header class="pv-card-head">
          <h2>{{ label(ALERT_KIND_LABEL, selected.kind) }}</h2>
          <button
            type="button"
            class="pv-btn small pv-right"
            aria-label="상세 닫기"
            @click="selectedId = null"
          >
            닫기
          </button>
        </header>
        <dl>
          <dt>번호</dt>
          <dd class="mono">{{ selected.id }}</dd>
          <dt>대상</dt>
          <dd class="mono">{{ selected.target ?? '—' }}</dd>
          <dt>단계</dt>
          <dd>{{ label(LEVEL_LABEL, selected.level) }}</dd>
          <dt>상태</dt>
          <dd>{{ label(ALERT_STATE_LABEL, selected.state) }}</dd>
          <dt>발생</dt>
          <dd class="mono">{{ mdhms(selected.openedAt) }}</dd>
          <dt>마지막 변경</dt>
          <dd class="mono">{{ mdhms(selected.updatedAt) }}</dd>
          <dt>확인</dt>
          <dd>
            <span class="mono">{{ mdhms(selected.ackedAt) }}</span>
            {{ selected.ackedBy ?? '' }}
          </dd>
          <dt>해제</dt>
          <dd class="mono">{{ mdhms(selected.clearedAt) }}</dd>
          <dt>해소 시간</dt>
          <dd class="mono">{{ durText(resolveSec(selected)) }}</dd>
          <template v-if="isRecommendation(selected)">
            <dt>여유</dt>
            <dd class="mono">{{ marginText(selected) }}</dd>
          </template>
        </dl>
        <template v-if="selected.causes.length">
          <h3>원인 후보</h3>
          <ul>
            <li v-for="(c, i) in selected.causes" :key="i">{{ c }}</li>
          </ul>
        </template>
        <template v-if="selected.suggestions.length">
          <h3>조치 제안</h3>
          <ul>
            <li v-for="(c, i) in selected.suggestions" :key="i">{{ c }}</li>
          </ul>
        </template>
      </aside>
    </div>
  </div>
</template>
