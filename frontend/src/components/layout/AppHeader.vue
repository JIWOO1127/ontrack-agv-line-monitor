<script setup>
// 공통 헤더 (48px, 목업 FE-COM-01·04): 로고·공장 이름·기준정보 버전(ADMIN) · 메뉴(관제 / 투입 계획 / 이력(미확인 경보 수) / 관리는 ADMIN만) · 바디번호 검색 · 데이터 모드 · 라인 상태·UPH(관제 중) · 수신 상태(AGV·설비) · 시각 · 역할·사용자 · 로그아웃
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { apiMode } from '@/api/mode'
import { ROLE_LABEL, useSessionStore } from '@/stores/session'
import { usePlantStore } from '@/stores/plant'
import { findVehicle, isFullBodyNo, lineSummary, uphSummary } from '@/domain/headerSummary'
import { hms } from '@/components/control/format'
import { agvFeed, ageText, equipFeed } from '@/domain/feedStatus'
import { useControlLocale } from '@/domain/controlLocale'
import AlertAudioControls from '@/components/control/AlertAudioControls.vue'
import DisplayLanguageSettings from './DisplayLanguageSettings.vue'
import { FAKE_START_OPTIONS, getFakeStart, setFakeStart } from '@/api/fake/runtime'
import { fetchVersions } from '@/api/masterAdmin'
import { needsAck } from '@/components/control/summary'

const session = useSessionStore()
const plant = usePlantStore()
const route = useRoute()
const router = useRouter()
const { language, restoreLanguage, t } = useControlLocale()

const isFake = apiMode() !== 'server'
// 가짜 모드 시작 시각 (T3-67): 고르면 새로 고쳐서 그 시각부터 미리 돌린 상태로 다시 시작한다
const fakeStart = getFakeStart()
const fakeMenu = ref(false)
// 시작 시각 이름 (runtime.js의 label은 한국어 원문)
const FAKE_START_TEXT = {
  '5m': [
    '5분 전부터 (기본)',
    'From 5 min ago (default)',
    '5 分前から（既定）',
    '从 5 分钟前开始（默认）',
    'Từ 5 phút trước (mặc định)',
  ],
  '1h': ['1시간 전부터', 'From 1 hour ago', '1 時間前から', '从 1 小时前开始', 'Từ 1 giờ trước'],
  '2h': ['2시간 전부터', 'From 2 hours ago', '2 時間前から', '从 2 小时前开始', 'Từ 2 giờ trước'],
  shift: [
    '오늘 근무 시작부터',
    'From start of today’s shift',
    '本日の勤務開始から',
    '从今天班次开始',
    'Từ đầu ca hôm nay',
  ],
}
const fakeOptionLabel = (o) => (FAKE_START_TEXT[o.id] ? t(...FAKE_START_TEXT[o.id]) : o.label)
const fakeStartLabel = computed(() => {
  const o = FAKE_START_OPTIONS.find((x) => x.id === fakeStart)
  return o ? fakeOptionLabel(o) : ''
})
function chooseFakeStart(id) {
  fakeMenu.value = false
  if (id === fakeStart) return
  setFakeStart(id)
  window.location.reload()
}
// 기준정보에 공장 이름 칸이 없어 목업 문구를 둔다 (빌드 때 VITE_SITE_NAME으로 바꿀 수 있음)
const siteName = computed(
  () =>
    import.meta.env.VITE_SITE_NAME ||
    t('HMGMA 의장 · PV5', 'HMGMA Assembly · PV5', 'HMGMA 組立 · PV5', 'HMGMA 总装 · PV5'),
)

// 지금 적용된 기준정보 버전: 버전 목록 API가 ADMIN 전용이라 ADMIN일 때만 읽는다(모르면 배지를 숨긴다)
const masterVersion = ref(null)
async function loadMasterVersion() {
  if (!session.can('admin')) {
    masterVersion.value = null
    return
  }
  try {
    masterVersion.value = (await fetchVersions())[0]?.version ?? null
  } catch {
    masterVersion.value = null
  }
}
watch(() => session.can('admin'), loadMasterVersion, { immediate: true })

// 이력 탭 배지: 아직 아무도 확인하지 않은 경보 수 (실시간으로 받은 경보 기준)
const unackCount = computed(() => plant.openAlerts.filter(needsAck).length)

// 실시간 연결 상태. 관제 화면을 떠나면 연결을 닫으므로 그때의 closed는 '꺼짐'(경보 아님)
const conn = computed(() => {
  const s = plant.realtimeStatus
  if (s === 'open')
    return { cls: '', text: t('실시간 연결됨', 'Live', 'リアルタイム接続中', '实时已连接') }
  if (s === 'fake')
    return {
      cls: '',
      text: t('가짜 데이터 수신 중', 'Demo feed', 'デモデータ受信中', '正在接收演示数据'),
    }
  if (s === 'connecting')
    return { cls: 'is-warning', text: t('연결 중', 'Connecting', '接続中', '正在连接') }
  if (route.name !== 'control')
    return {
      cls: 'is-off',
      text: t('실시간 꺼짐', 'Live feed off', 'リアルタイム停止中', '实时数据已关闭'),
    }
  return { cls: 'is-critical', text: t('연결 끊김', 'Disconnected', '接続切断', '连接已断开') }
})

// 라인 상태 요약: 실시간 값이 들어오는 관제 화면에서만 (다른 화면에서는 연결을 닫아 값이 멈춤)
const LINE_TEXT = {
  RUN: ['가동', 'Running', '稼働中', '运行中'],
  STOP: ['정지', 'Stopped', '停止', '已停止'],
  BLOCKED: ['막힘', 'Blocked', '滞留', '堵塞'],
  UNKNOWN: ['알 수 없음', 'Unknown', '不明', '未知'],
}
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
const searchResult = ref(null)
const searchMsg = computed(() => {
  const result = searchResult.value
  if (!result) return ''
  if (result.count)
    return t(
      `${result.count}대가 맞습니다. 번호를 더 적어 주세요.`,
      `${result.count} matches. Enter more digits.`,
      `${result.count} 台が一致しました。番号をさらに入力してください。`,
      `找到 ${result.count} 辆匹配车辆，请输入更多数字。`,
      `Có ${result.count} xe phù hợp. Hãy nhập thêm chữ số.`,
    )
  return t(
    `${result.query}을(를) 찾을 수 없습니다.`,
    `No vehicle found for ${result.query}.`,
    `${result.query} の車両が見つかりません。`,
    `找不到编号为 ${result.query} 的车辆。`,
    `Không tìm thấy xe ${result.query}.`,
  )
})
const pending = ref('')
function openVehicle(bodyNo) {
  if (route.name !== 'control') router.push({ name: 'control' })
  plant.select('vehicle', bodyNo)
}
function resolve(text) {
  const r = findVehicle(plant.vehicles, text)
  if (r.bodyNo) {
    searchResult.value = null
    openVehicle(r.bodyNo)
    query.value = ''
  } else if (r.candidates) {
    searchResult.value = { count: r.candidates.length }
  } else {
    searchResult.value = { query: text }
  }
}
// 바코드 스캔(T3-102): 스캐너는 키보드처럼 "차체 번호 + Enter"를 넣는다. 번호 전체면 그 차의 이력 화면을 연다.
// 관제 목록에 없는 차(오래전에 출고)도 이력에는 있으므로 목록 확인 없이 보낸다. 없는 번호면 이력 화면이 안내한다.
function openHistory(text) {
  const known = findVehicle(plant.vehicles, text).bodyNo
  searchResult.value = null
  query.value = ''
  router.push({ name: 'history', query: { tab: 'vehicles', body: known || text.toUpperCase() } })
}
function onSearch() {
  const text = query.value.trim()
  if (!text) return
  if (isFullBodyNo(text)) return openHistory(text)
  if (!Object.keys(plant.vehicles || {}).length) {
    pending.value = text
    searchResult.value = null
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
  void restoreLanguage()
  timer = setInterval(() => (now.value = new Date()), 1000)
})
onUnmounted(() => clearInterval(timer))
const clock = computed(() => hms(now.value.getTime()))

const agv = computed(() => agvFeed(plant.agvs, now.value.getTime()))
const eq = computed(() => equipFeed(plant.equipments))
const agvAge = computed(() => {
  const seconds = agv.value.ageS
  if (seconds == null || seconds < 60) return ageText(seconds)
  const minutes = Math.floor(seconds / 60)
  return t(
    `${minutes}분+`,
    `${minutes} min+`,
    `${minutes} 分以上`,
    `${minutes} 分钟以上`,
    `${minutes} phút+`,
  )
})
const equipmentFeed = computed(() => {
  const { lost, total } = eq.value
  if (lost)
    return t(
      `끊김 ${lost}`,
      `${lost} offline`,
      `切断 ${lost} 台`,
      `断开 ${lost} 台`,
      `${lost} mất kết nối`,
    )
  return total ? t('정상', 'OK', '正常', '正常') : '—'
})
const roleText = computed(() => {
  if (session.role === 'ADMIN') return t(ROLE_LABEL.ADMIN, 'Administrator', '管理者', '管理员')
  if (session.role === 'OPERATOR') return t(ROLE_LABEL.OPERATOR, 'Operator', '監視担当者', '监控员')
  return session.role
})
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
      <span class="sep" aria-hidden="true" />
      <span class="site" data-test="site">{{ siteName }}</span>
      <RouterLink
        v-if="masterVersion != null && session.can('admin')"
        to="/admin"
        class="mbadge"
        data-test="master-version"
        :title="
          t(
            `지금 적용된 기준정보 v${masterVersion} — 눌러서 기준정보 화면`,
            `Applied master data v${masterVersion} — click to open master data`,
            `適用中のマスターデータ v${masterVersion} — クリックでマスターデータ画面`,
            `当前应用的主数据 v${masterVersion} — 点击打开主数据页面`,
            `Dữ liệu gốc đang áp dụng v${masterVersion} — bấm để mở màn hình dữ liệu gốc`,
          )
        "
      >
        <span class="mbadge-k">{{
          t('기준정보', 'Master data', 'マスターデータ', '主数据', 'Dữ liệu gốc')
        }}</span>
        <span class="mbadge-v">v{{ masterVersion }}</span>
      </RouterLink>
      <nav class="tabs" :aria-label="t('메뉴', 'Navigation', 'メニュー', '导航')">
        <RouterLink to="/" class="tab" exact-active-class="is-active">{{
          t('관제', 'Control', '監視', '监控')
        }}</RouterLink>
        <RouterLink to="/plans" class="tab" active-class="is-active">{{
          t('투입 계획', 'Plans', '投入計画', '投产计划')
        }}</RouterLink>
        <RouterLink to="/history" class="tab" active-class="is-active" data-test="nav-history"
          >{{ t('이력', 'History', '履歴', '历史记录')
          }}<span
            v-if="unackCount"
            class="tab-badge mono"
            data-test="nav-history-unack"
            :title="
              t(
                `미확인 경보 ${unackCount}건`,
                `${unackCount} unacknowledged alerts`,
                `未確認アラート ${unackCount} 件`,
                `${unackCount} 条未确认警报`,
                `${unackCount} cảnh báo chưa xác nhận`,
              )
            "
            >{{ unackCount > 99 ? '99+' : unackCount }}</span
          ></RouterLink
        >
        <RouterLink to="/margins" class="tab" active-class="is-active" data-test="nav-margins">{{
          t(
            '여유시간 분석',
            'Margin analysis',
            '余裕時間分析',
            '余量分析',
            'Phân tích biên thời gian',
          )
        }}</RouterLink>
        <RouterLink to="/report" class="tab" active-class="is-active" data-test="nav-report">{{
          t('보고서', 'Report', 'レポート', '报告', 'Báo cáo')
        }}</RouterLink>
        <RouterLink
          v-if="session.can('admin')"
          to="/admin"
          class="tab"
          active-class="is-active"
          data-test="nav-admin"
          >{{ t('관리', 'Admin', '管理', '管理') }}</RouterLink
        >
      </nav>
      <form class="search" role="search" @submit.prevent="onSearch">
        <label class="search-box">
          <svg class="search-ico" width="14" height="14" viewBox="0 0 16 16" aria-hidden="true">
            <circle cx="7" cy="7" r="4.5" fill="none" stroke="currentColor" stroke-width="1.5" />
            <path d="M10.5 10.5 14 14" stroke="currentColor" stroke-width="1.5" fill="none" />
          </svg>
          <input
            v-model="query"
            type="search"
            class="search-input"
            :placeholder="
              t(
                '바디번호 (예: 0003)',
                'Body number (e.g. 0003)',
                '車体番号（例：0003）',
                '车身编号（如 0003）',
              )
            "
            :aria-label="
              t('바디번호 검색', 'Search by body number', '車体番号で検索', '按车身编号搜索')
            "
            data-test="search"
            @input="searchMsg = ''"
          />
        </label>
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
          :title="`${t('서버 없이 예시 데이터로 움직입니다 (VITE_API_MODE=fake)', 'Example data without a server (VITE_API_MODE=fake)', 'サーバーを使わずにサンプルデータを表示します（VITE_API_MODE=fake）', '无需服务器，使用示例数据（VITE_API_MODE=fake）')} · ${fakeStartLabel}`"
          data-test="fake-badge"
          @click="fakeMenu = !fakeMenu"
        >
          {{ t('가짜 데이터', 'Demo', 'デモデータ', '演示数据')
          }}<template v-if="fakeStart !== '5m'"> · {{ fakeStartLabel }}</template> ▾
        </button>
        <div v-if="fakeMenu" class="fake-menu" role="menu" data-test="fake-menu">
          <p class="fake-hint">
            {{
              t(
                '시작 시각을 고르면 그때부터 지금까지 미리 돌려 다시 시작합니다',
                'Pick a start time to replay from then until now and restart.',
                '開始時刻を選ぶと、その時刻から現在まで先に進めて再開します。',
                '选择开始时间后，将从该时间预演到现在并重新开始。',
                'Chọn thời điểm bắt đầu để chạy lại từ lúc đó đến hiện tại rồi khởi động lại.',
              )
            }}
          </p>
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
            {{ fakeOptionLabel(o) }}
          </button>
        </div>
      </div>
      <span v-if="live && line.state" class="item line" :class="lineCls" data-test="line">
        <span class="lbl">{{ t('라인', 'Line', 'ライン', '生产线') }}</span>
        <b class="line-state">{{ t(...LINE_TEXT[line.state]) }}</b>
        <span
          data-test="uph"
          :title="
            t(
              '최근 1시간 출고 대수 / 정격 시간당 생산 (화면을 연 뒤 받은 값 기준)',
              'Units shipped in the past hour / hourly production target',
              '直近 1 時間の出荷台数 / 時間当たりの生産目標',
              '最近 1 小时出库数量 / 每小时产量目标',
            )
          "
        >
          <span class="num"
            >{{ uph.actual }}<template v-if="uph.target != null">/{{ uph.target }}</template></span
          >
          <span class="lbl">UPH</span></span
        >
        <span
          v-if="line.bfCapacity != null"
          class="buf"
          :title="
            t(
              'BF 분기 버퍼 사용 칸',
              'BF branch buffer slots in use',
              'BF分岐バッファの使用枠',
              'BF分支缓冲占用格数',
              'Số ô đệm nhánh BF đang dùng',
            )
          "
        >
          <span class="lbl">BF</span>
          <span class="num">{{ line.bfUsed ?? '—' }}/{{ line.bfCapacity }}</span>
        </span>
      </span>
      <span v-if="live && line.state" class="sep" aria-hidden="true" />
      <template v-if="live">
        <span
          class="item conn"
          :class="TONE_CLS[agv.tone]"
          data-test="feed-agv"
          :title="`${conn.text} · ${t('AGV 마지막 수신 (5초 이상 지연, 10초 이상 끊김)', 'Last AGV update (delayed at 5 s, lost at 10 s)', 'AGV 最終受信（5 秒で遅延、10 秒で切断）', 'AGV 最后接收（5 秒为延迟，10 秒为断开）')}`"
        >
          <span class="dot" aria-hidden="true" />
          <span class="lbl">AGV·MQTT</span> <span class="mono">{{ agvAge }}</span>
        </span>
        <span
          class="item conn"
          :class="TONE_CLS[eq.tone]"
          data-test="feed-eq"
          :title="
            t(
              '설비는 상태가 바뀔 때만 보내므로 통신 끊김 대수로 봅니다',
              'Equipment reports state changes. The count shows devices offline.',
              '設備は状態が変わったときに送信します。切断した設備数を示します。',
              '设备在状态变化时上报，此处显示离线设备数量。',
            )
          "
        >
          <span class="dot" aria-hidden="true" />
          <span class="lbl">{{
            t('설비·MQTT', 'Equipment · MQTT', '設備・MQTT', '设备·MQTT', 'Thiết bị · MQTT')
          }}</span>
          <span class="mono">{{ equipmentFeed }}</span>
        </span>
      </template>
      <span v-else class="item conn" :class="conn.cls" data-test="conn">
        <span class="dot" aria-hidden="true" />
        {{ conn.text }}
      </span>
      <span class="sep" aria-hidden="true" />
      <span class="item mono clock" data-test="clock">{{ clock }}</span>
      <span class="sep" aria-hidden="true" />
      <span v-if="session.user" class="item user">
        <span class="role" :title="roleText">{{
          language === 'ko' ? session.role : roleText
        }}</span>
        <span class="name">{{ session.user.name }}</span>
      </span>
      <AlertAudioControls v-if="route.name === 'control'" />
      <DisplayLanguageSettings />
      <button type="button" class="logout" :disabled="busy" @click="onLogout">
        {{ t('로그아웃', 'Log out', 'ログアウト', '退出登录') }}
      </button>
    </div>
  </header>
</template>

<style scoped>
.search {
  position: relative;
  display: flex;
  align-items: center;
  flex: 0 1 220px;
  min-width: 96px;
}
.search-box {
  display: flex;
  align-items: center;
  gap: 6px;
  width: 100%;
  height: 30px;
  padding: 0 8px;
  border: 1px solid var(--line-strong);
  border-radius: 3px;
  background: var(--surface-2);
  color: var(--text-2);
}
.search-box:focus-within {
  border-color: var(--text);
  background: var(--surface);
}
.search-ico {
  flex: none;
}
.search-input {
  flex: 1;
  min-width: 0;
  height: 100%;
  padding: 0;
  border: 0;
  outline: 0;
  background: none;
  color: var(--text);
  font: inherit;
  font-size: var(--fs-sm);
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
.line {
  gap: 4px;
}
.line .line-state {
  font-weight: 600;
  color: var(--text);
}
.line .buf {
  margin-left: 6px;
}
.line.is-warning .line-state {
  color: var(--warning);
}
.line.is-critical .line-state {
  color: var(--critical);
}
.lbl {
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.sep {
  flex: none;
  width: 1px;
  height: 18px;
  background: var(--line);
}
/* 지금 기준정보 버전 배지 */
.mbadge {
  display: inline-flex;
  align-items: center;
  height: 20px;
  border: 1px solid var(--line-strong);
  border-radius: 2px;
  font-size: var(--fs-xs);
  text-decoration: none;
  color: var(--text-2);
  overflow: hidden;
}
.mbadge-k {
  padding: 0 5px;
  background: var(--surface-2);
  border-right: 1px solid var(--line);
  line-height: 18px;
}
.mbadge-v {
  padding: 0 5px;
  color: var(--text);
  font-weight: 600;
  line-height: 18px;
}
.mbadge:hover {
  border-color: var(--text);
}
.mbadge:focus-visible {
  outline: 2px solid var(--text);
  outline-offset: 1px;
}
.tab-badge {
  min-width: 18px;
  height: 18px;
  margin-left: 6px;
  padding: 0 5px;
  border-radius: 9px;
  background: var(--critical);
  color: var(--text-inverse);
  font-size: var(--fs-xs);
  font-weight: 600;
  line-height: 18px;
  text-align: center;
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
  gap: 12px;
  min-width: 0;
}
/* 글자는 줄바꿈하지 않는다. 폭이 모자라면 검색창·공장 이름이 먼저 줄고, 그다음 덜 중요한 요소를 숨긴다 */
.hdr-left {
  flex: 1 1 0;
}
.hdr-right {
  flex: none;
}
:where(.hdr-left, .hdr-right) > * {
  flex: none;
  white-space: nowrap;
}
.brand {
  font-weight: 700;
  font-size: var(--fs-lg);
  color: var(--text);
  text-decoration: none;
  letter-spacing: 0.02em;
}
.site {
  flex: 0 1 auto;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  color: var(--text);
  font-weight: 500;
  white-space: nowrap;
}
.tabs {
  display: flex;
  height: var(--header-h);
}
.tab {
  display: flex;
  align-items: center;
  padding: 0 12px;
  color: var(--text-2);
  text-decoration: none;
  border-bottom: 2px solid transparent;
  margin-bottom: -1px; /* 선택 밑줄이 헤더 아래 선을 덮는다 */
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
  color: var(--text-2);
  font-size: var(--fs-sm);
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
  padding: 0 2px;
  border: 0;
  background: none;
  color: var(--text-2);
  font-size: var(--fs-sm);
  text-decoration: underline;
  text-underline-offset: 3px;
  cursor: pointer;
}
.logout:hover {
  color: var(--text);
}
/* 좁아질수록 덜 중요한 것부터 숨긴다 (줄바꿈·겹침 방지) */
@media (max-width: 1700px) {
  .site,
  .conn .lbl,
  .user .name {
    display: none;
  }
}
@media (max-width: 1600px) {
  .buf,
  .mbadge-k {
    display: none;
  }
}
@media (max-width: 1480px) {
  .hdr-left,
  .hdr-right {
    gap: 9px;
  }
  .tab {
    padding: 0 9px;
  }
  .search {
    min-width: 64px;
  }
}
@media (max-width: 1360px) {
  .clock,
  .lbl {
    display: none;
  }
}
</style>
