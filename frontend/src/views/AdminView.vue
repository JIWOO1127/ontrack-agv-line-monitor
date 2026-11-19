<script setup>
// 관리 화면 (/admin, ADMIN만. docs/api/master-data-admin.md 6장)
// 탭: 기준정보 · AGV · 설비 · 사용자. 고른 탭은 주소(?tab=)에 남긴다.
// 기준정보와 버전을 여기서 한 번 읽고 탭에 나눠 준다. 탭이 바꾸면(applied) 다시 읽고 "vN 적용됨"을 보여 준다.
// 가짜 모드에는 서버 알림(/topic/master-data)이 없으므로, 적용이 성공하면 3D 쪽(plant 스토어)에 직접 다시 받으라고 알린다.
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { fetchMasterSheets } from '@/api/masterData'
import { fetchVersions } from '@/api/masterAdmin'
import { isFakeMode } from '@/api/mode'
import { usePlantStore } from '@/stores/plant'
import MasterSheetsTab from '@/components/admin/MasterSheetsTab.vue'
import RowsTab from '@/components/admin/RowsTab.vue'
import UsersTab from '@/components/admin/UsersTab.vue'
import '@/components/admin/admin.css'

const TABS = [
  { id: 'master', label: '기준정보' },
  { id: 'agvs', label: 'AGV' },
  { id: 'equipment', label: '설비' },
  { id: 'users', label: '사용자' },
]

const route = useRoute()
const router = useRouter()
const plant = usePlantStore()
const tab = computed(() =>
  TABS.some((t) => t.id === route.query.tab) ? route.query.tab : 'master',
)
function pick(id) {
  if (id !== tab.value) router.replace({ query: { ...route.query, tab: id } })
}

const sheets = ref(null)
const loadError = ref('')
const versions = ref([])
const versionsError = ref('')
const version = computed(() => versions.value[0]?.version ?? null)
const applied = ref('')

async function loadVersions() {
  try {
    versions.value = await fetchVersions()
    versionsError.value = ''
  } catch (e) {
    versions.value = []
    versionsError.value =
      e?.status === 404 || e?.status === 405
        ? '서버에 버전 목록이 아직 없습니다.'
        : `버전 목록을 불러오지 못했습니다: ${e?.message || '알 수 없는 오류'}`
  }
}

async function load() {
  try {
    sheets.value = await fetchMasterSheets()
    loadError.value = ''
  } catch (e) {
    loadError.value = `기준정보를 불러오지 못했습니다: ${e?.message || '알 수 없는 오류'}`
  }
  await loadVersions()
}

async function onApplied(r) {
  const v = r?.version != null ? `v${r.version} 적용됨` : '적용됨'
  applied.value = r?.text ? `${r.text} · ${v}` : v
  if (isFakeMode()) plant.reloadMaster() // 서버 모드는 WebSocket 알림으로 다시 받는다
  await load()
}

onMounted(load)
</script>

<template>
  <div class="ad-page">
    <header class="page-head">
      <h1>관리</h1>
      <nav class="ad-tabs" role="tablist" aria-label="관리 탭">
        <button
          v-for="t in TABS"
          :key="t.id"
          type="button"
          role="tab"
          class="ad-tab"
          :class="{ 'is-active': tab === t.id }"
          :aria-selected="tab === t.id"
          :data-test="`tab-${t.id}`"
          @click="pick(t.id)"
        >
          {{ t.label }}
        </button>
      </nav>
      <span v-if="version != null && tab !== 'users'" class="ver mono" data-test="current-version">
        기준정보 v{{ version }}
      </span>
    </header>

    <p v-if="applied && tab !== 'users'" class="ad-msg" role="status" data-test="applied">
      {{ applied }}
    </p>
    <p v-if="loadError && tab !== 'users'" class="ad-msg bad" role="alert" data-test="load-error">
      {{ loadError }}
      <button type="button" class="pv-btn" @click="load">다시 읽기</button>
    </p>

    <UsersTab v-if="tab === 'users'" />
    <template v-else-if="sheets">
      <MasterSheetsTab
        v-if="tab === 'master'"
        :sheets="sheets"
        :versions="versions"
        :versions-error="versionsError"
        @applied="onApplied"
      />
      <RowsTab v-else :sheet="tab" :sheets="sheets" :version="version" @applied="onApplied" />
    </template>
    <p v-else-if="!loadError" class="ad-dim">기준정보를 읽는 중…</p>
  </div>
</template>

<style scoped>
.ad-page {
  height: calc(100vh - var(--header-h, 48px));
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 12px;
  max-width: 1400px;
  margin: 0 auto;
  padding: 16px 24px 32px;
}
.page-head {
  display: flex;
  align-items: center;
  gap: 20px;
}
.page-head h1 {
  margin: 0;
  font-size: var(--fs-xl);
  font-weight: 600;
}
.ad-tabs {
  display: flex;
  border-bottom: 1px solid var(--line);
}
.ad-tab {
  height: 34px;
  padding: 0 14px;
  border: 0;
  border-bottom: 2px solid transparent;
  background: none;
  color: var(--text-2);
  font: inherit;
  cursor: pointer;
}
.ad-tab:hover {
  color: var(--text);
}
.ad-tab.is-active {
  color: var(--text);
  font-weight: 600;
  border-bottom-color: var(--text);
}
.ad-tab:focus-visible {
  outline: 2px solid var(--text);
  outline-offset: -2px;
}
.ver {
  margin-left: auto;
  color: var(--text-2);
  font-size: var(--fs-sm);
}
.ad-msg .pv-btn {
  margin-left: 8px;
}
</style>
