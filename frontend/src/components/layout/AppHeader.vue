<script setup>
// 공통 헤더 (48px, 목업 FE-COM-01·04): 로고·공장 이름 · 메뉴(관제 / 투입 계획 / 이력 / 관리는 ADMIN만) · 바디번호 검색 · 라인 상태·UPH(관제 중) · 데이터 모드 · 수신 상태(AGV·설비) · 시각 · 역할·사용자 · 로그아웃
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { apiMode } from '@/api/mode'
import { ROLE_LABEL, useSessionStore } from '@/stores/session'
import { usePlantStore } from '@/stores/plant'
import { findVehicle, lineSummary, uphSummary } from '@/domain/headerSummary'
import { hms } from '@/components/control/format'
import { agvFeed, ageText, equipFeed } from '@/domain/feedStatus'
import { FAKE_START_OPTIONS, getFakeStart, setFakeStart } from '@/api/fake/runtime'

const session = useSessionStore()
const plant = usePlantStore()
const route = useRoute()
const router = useRouter()

const isFake = apiMode() !== 'server'
// 가짜 모드 시작 시각 (T3-67): 고르면 새로 고쳐서 그 시각부터 미리 돌린 상태로 다시 시작한다
const fakeStart = getFakeStart()
const fakeMenu = ref(false)
const fakeStartLabel = computed(
  () => FAKE_START_OPTIONS.find((o) => o.id === fakeStart)?.label ?? '',
)
function chooseFakeStart(id) {
  fakeMenu.value = false
  if (id === fakeStart) return
  setFakeStart(id)
  window.location.reload()
}
// 기준정보에 공장 이름 칸이 없어 목업 문구를 둔다 (빌드 때 VITE_SITE_NAME으로 바꿀 수 있음)
const SITE_NAME = import.meta.env.VITE_SITE_NAME || 'EVO East 의장 · PV5'

// 실시간 연결 상태. 관제 화면을 떠나면 연결을 닫으므로 그때의 closed는 '꺼짐'(경보 아님)
const conn = computed(() => {
  const s = plant.realtimeStatus
  if (s === 'open') return { cls: '', text: '실시간 연결됨' }
  if (s === 'fake') return { cls: '', text: '가짜 데이터 수신 중' }
  if (s === 'connecting') return { cls: 'is-warning', text: '연결 중' }
  if (route.name !== 'control') return { cls: 'is-off', text: '실시간 꺼짐' }
  return { cls: 'is-critical', text: '연결 끊김' }
})

// 라인 상태 요약: 실시간 값이 들어오는 관제 화면에서만 (다른 화면에서는 연결을 닫아 값이 멈춤)
const LINE_TEXT = { RUN: '가동', STOP: '정지', BLOCKED: '막힘', UNKNOWN: '알 수 없음' }
const live = computed(
  () =>
    route.name === 'control' &&
    (plant.realtimeStatus === 'open' || plant.realtimeStatus === 'fake'),
)
const line = computed(() => lineSummary(plant.zones))
const lineCls = computed(() =>
  line.value.state === 'BLOCKED' ? 'is-critical' : line.value.state === 'STOP' ? 'is-warning' : '',
)

// 바디번호 검색: 찾으면 관제 화면으로 가서 그 차량 카드를 연다.
// 관제 화면을 아직 안 열어 차량 목록이 비었으면, 관제 화면이 목록을 받은 뒤 찾는다(pending).
const query = ref('')
const searchMsg = ref('')
const pending = ref('')
function openVehicle(bodyNo) {
  if (route.name !== 'control') router.push({ name: 'control' })
  plant.select('vehicle', bodyNo)
}
function resolve(text) {
  const r = findVehicle(plant.vehicles, text)
  if (r.bodyNo) {
    searchMsg.value = ''
    openVehicle(r.bodyNo)
    query.value = ''
  } else if (r.candidates) {
    searchMsg.value = `${r.candidates.length}대가 맞습니다. 번호를 더 적어 주세요.`
  } else {
    searchMsg.value = `${text}을(를) 찾을 수 없습니다.`
  }
}
function onSearch() {
  const text = query.value.trim()
  if (!text) return
  if (!Object.keys(plant.vehicles || {}).length) {
    pending.value = text
    searchMsg.value = ''
    if (route.name !== 'control') router.push({ name: 'control' })
    return
  }
  resolve(text)
}
watch(
  () => Object.keys(plant.vehicles || {}).length,
  (n) => {
    if (n && pending.value) {
      const text = pending.value
      pending.value = ''
      resolve(text)
    }
  },
)

const now = ref(new Date())
// UPH: 최근 1시간 출고 / 정격 (1초마다 다시 셈)
const uph = computed(() =>
  uphSummary(plant.vehicles, plant.layout?.SETTINGS?.targetUph, now.value.getTime()),
)
let timer = null
onMounted(() => {
  timer = setInterval(() => (now.value = new Date()), 1000)
})
onUnmounted(() => clearInterval(timer))
const clock = computed(() => hms(now.value.getTime()))

const agv = computed(() => agvFeed(plant.agvs, now.value.getTime()))
const eq = computed(() => equipFeed(plant.equipments))
const TONE_CLS = { warning: 'is-warning', critical: 'is-critical', unknown: 'is-off' }

const busy = ref(false)
async function onLogout() {
  if (busy.value) return
  busy.value = true
  try {
    await session.logout()
  } catch {
    // 서버 로그아웃이 실패해도 화면에서는 나간다
  } finally {
    busy.value = false
    router.push({ name: 'login' })
  }
}
</script>

<template>
  <header class="hdr">
    <div class="hdr-left">
      <RouterLink to="/" class="brand">OnTrack</RouterLink>
      <span class="site" data-test="site">{{ SITE_NAME }}</span>
      <nav class="tabs" aria-label="메뉴">
        <RouterLink to="/" class="tab" exact-active-class="is-active">관제</RouterLink>
        <RouterLink to="/plans" class="tab" active-class="is-active">투입 계획</RouterLink>
        <RouterLink to="/history" class="tab" active-class="is-active" data-test="nav-history"
          >이력</RouterLink
        >
        <RouterLink to="/report" class="tab" active-class="is-active" data-test="nav-report"
          >보고서</RouterLink
        >
        <RouterLink
          v-if="session.can('admin')"
          to="/admin"
          class="tab"
          active-class="is-active"
          data-test="nav-admin"
          >관리</RouterLink
        >
      </nav>
      <form class="search" role="search" @submit.prevent="onSearch">
        <input
          v-model="query"
          type="search"
          class="search-input"
          placeholder="바디번호 (예: 0003)"
          aria-label="바디번호 검색"
          data-test="search"
          @input="searchMsg = ''"
        />
        <span v-if="searchMsg" class="search-msg" role="status" data-test="search-msg">{{
          searchMsg
        }}</span>
      </form>
    </div>

    <div class="hdr-right">
      <div v-if="isFake" class="fake">
        <button
          type="button"
          class="badge"
          :aria-expanded="fakeMenu"
          :title="`서버 없이 예시 데이터로 움직입니다 (VITE_API_MODE=fake) · ${fakeStartLabel}`"
          data-test="fake-badge"
          @click="fakeMenu = !fakeMenu"
        >
          가짜 데이터<template v-if="fakeStart !== '5m'"> · {{ fakeStartLabel }}</template> ▾
        </button>
        <div v-if="fakeMenu" class="fake-menu" role="menu" data-test="fake-menu">
          <p class="fake-hint">시작 시각을 고르면 그때부터 지금까지 미리 돌려 다시 시작합니다</p>
          <button
            v-for="o in FAKE_START_OPTIONS"
            :key="o.id"
            type="button"
            role="menuitemradio"
            :aria-checked="o.id === fakeStart"
            :class="{ on: o.id === fakeStart }"
            :data-test="`fake-start-${o.id}`"
            @click="chooseFakeStart(o.id)"
          >
            {{ o.label }}
          </button>
        </div>
      </div>
      <span v-if="live && line.state" class="item line" :class="lineCls" data-test="line">
        라인 <b>{{ LINE_TEXT[line.state] }}</b>
        <template v-if="line.bfCapacity != null">
          · BF <span class="num">{{ line.bfUsed ?? '—' }}/{{ line.bfCapacity }}</span></template
        >
        <span
          data-test="uph"
          title="최근 1시간 출고 대수 / 정격 시간당 생산 (화면을 연 뒤 받은 값 기준)"
        >
          · UPH
          <span class="num"
            >{{ uph.actual }}<template v-if="uph.target != null">/{{ uph.target }}</template></span
          ></span
        >
      </span>
      <template v-if="live">
        <span
          class="item conn"
          :class="TONE_CLS[agv.tone]"
          data-test="feed-agv"
          :title="`${conn.text} · AGV 마지막 수신 (5초 이상 지연, 10초 이상 끊김)`"
        >
          <span class="dot" aria-hidden="true" />
          AGV <span class="mono">{{ ageText(agv.ageS) }}</span>
        </span>
        <span
          class="item conn"
          :class="TONE_CLS[eq.tone]"
          data-test="feed-eq"
          title="설비는 상태가 바뀔 때만 보내므로 통신 끊김 대수로 봅니다"
        >
          <span class="dot" aria-hidden="true" />
          설비
          <span class="mono">{{ eq.lost ? `끊김 ${eq.lost}` : eq.total ? '정상' : '—' }}</span>
        </span>
      </template>
      <span v-else class="item conn" :class="conn.cls" data-test="conn">
        <span class="dot" aria-hidden="true" />
        {{ conn.text }}
      </span>
      <span class="item mono clock" data-test="clock">{{ clock }}</span>
      <span v-if="session.user" class="item user">
        <span class="role" :title="ROLE_LABEL[session.role] ?? session.role">{{
          session.role
        }}</span>
        <span class="name">{{ session.user.name }}</span>
      </span>
      <button type="button" class="logout" :disabled="busy" @click="onLogout">로그아웃</button>
    </div>
  </header>
</template>

<style scoped>
.search {
  position: relative;
  display: flex;
  align-items: center;
}
.search-input {
  width: 180px;
  height: 28px;
  padding: 0 8px;
  border: 1px solid var(--line-strong);
  border-radius: 3px;
  background: var(--surface);
  color: var(--text);
  font: inherit;
  font-size: var(--fs-md);
}
.search-input:focus-visible {
  outline: 2px solid var(--text);
  outline-offset: 1px;
}
.search-msg {
  position: absolute;
  top: calc(100% + 6px);
  left: 0;
  padding: 4px 8px;
  border: 1px solid var(--line-strong);
  border-radius: 3px;
  background: var(--surface);
  color: var(--text);
  font-size: var(--fs-sm);
  white-space: nowrap;
  box-shadow: var(--shadow);
}
.line.is-warning b {
  color: var(--warning);
}
.line.is-critical b {
  color: var(--critical);
}
.hdr {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex: none;
  height: var(--header-h);
  padding: 0 var(--gap);
  background: var(--surface);
  border-bottom: 1px solid var(--line);
  position: relative;
  z-index: 20;
}
.hdr-left,
.hdr-right {
  display: flex;
  align-items: center;
  gap: 16px;
  min-width: 0;
}
.brand {
  font-weight: 700;
  font-size: var(--fs-lg);
  color: var(--text);
  text-decoration: none;
  letter-spacing: 0.02em;
}
.site {
  color: var(--text-2);
  font-size: var(--fs-sm);
  white-space: nowrap;
}
.tabs {
  display: flex;
  height: var(--header-h);
}
.tab {
  display: flex;
  align-items: center;
  padding: 0 14px;
  color: var(--text-2);
  text-decoration: none;
  border-bottom: 2px solid transparent;
}
.tab:hover {
  color: var(--text);
}
.tab.is-active {
  color: var(--text);
  font-weight: 600;
  border-bottom-color: var(--text);
}
.item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--text-2);
  white-space: nowrap;
}
.fake {
  position: relative;
}
.fake-menu {
  position: absolute;
  top: calc(100% + 6px);
  left: 0;
  z-index: 50;
  display: flex;
  flex-direction: column;
  min-width: 220px;
  padding: 6px;
  border: 1px solid var(--line-strong);
  border-radius: var(--radius);
  background: var(--surface);
  box-shadow: 0 4px 14px rgb(0 0 0 / 12%);
}
.fake-hint {
  margin: 2px 6px 6px;
  color: var(--text-3);
  font-size: var(--fs-xs);
  line-height: 1.4;
}
.fake-menu button {
  padding: 6px 8px;
  border: 0;
  background: transparent;
  color: var(--text);
  font: inherit;
  font-size: var(--fs-sm);
  text-align: left;
  cursor: pointer;
}
.fake-menu button:hover {
  background: var(--surface-2);
}
.fake-menu button.on {
  font-weight: 600;
}
.fake-menu button.on::before {
  content: '✓ ';
}
button.badge {
  font: inherit;
  font-size: var(--fs-sm);
  cursor: pointer;
}
.badge {
  padding: 2px 8px;
  border: 1px solid var(--line-strong);
  border-radius: var(--radius);
  font-size: var(--fs-sm);
  color: var(--text-2);
  background: var(--surface-2);
}
.dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--text-3);
}
.conn.is-warning {
  color: var(--warning);
}
.conn.is-warning .dot {
  background: var(--warning);
}
.conn.is-critical {
  color: var(--critical);
  font-weight: 600;
}
.conn.is-critical .dot {
  background: var(--critical);
}
.conn.is-off .dot {
  background: transparent;
  border: 1px solid var(--text-3);
}
.clock {
  color: var(--text);
  font-size: var(--fs-lg);
}
.user .name {
  color: var(--text);
}
.user .role {
  padding: 0 6px;
  border: 1px solid var(--line-strong);
  border-radius: var(--radius);
  font-family: var(--font-mono);
  font-size: var(--fs-sm);
  line-height: 18px;
  color: var(--text-2);
}
.logout {
  padding: 0;
  border: 0;
  background: none;
  color: var(--text);
  text-decoration: underline;
  text-underline-offset: 3px;
  cursor: pointer;
}
.logout:hover {
  color: var(--text-2);
}
@media (max-width: 1100px) {
  .clock,
  .site {
    display: none;
  }
}
</style>
