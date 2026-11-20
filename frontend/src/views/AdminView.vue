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
import { useControlLocale } from '@/domain/controlLocale'
import '@/components/admin/admin.css'

const TABS = [
  { id: 'master', labels: ['기준정보', 'Master data', 'マスターデータ', '主数据'] },
  { id: 'agvs', labels: ['AGV', 'AGV', 'AGV', 'AGV'] },
  { id: 'equipment', labels: ['설비', 'Equipment', '設備', '设备'] },
  { id: 'users', labels: ['사용자', 'Users', 'ユーザー', '用户'] },
]
const { t } = useControlLocale()
const tabLabel = (item) => t(...item.labels)
const errorDetail = (message) =>
  t(message || '알 수 없는 오류', message || 'Unknown error', 'サーバーエラー', '服务器错误')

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

// 제목 옆 요약 숫자 (목업의 머리 띠). 사용자 탭은 목록이 자기 머리에 숫자를 가진다.
const SUBTITLE = {
  master: [
    '3D 배치 · 설비 · AGV · 사양 · 라우팅 · 운영 기준을 정하는 표',
    'Tables that define 3D layout, equipment, AGVs, specifications, routing and operating rules',
    '3D配置・設備・AGV・仕様・ルーティング・運用基準を定める表',
    '定义3D布局、设备、AGV、规格、路由和运行标准的表格',
    'Các bảng xác định bố cục 3D, thiết bị, AGV, quy cách, lộ trình và tiêu chuẩn vận hành',
  ],
  agvs: [
    'AGV 기준정보 · 등록·수정·삭제는 새 버전이 된다',
    'AGV master data · adding, editing or deleting creates a new version',
    'AGVマスターデータ・登録・修正・削除は新しいバージョンになります',
    'AGV 主数据 · 添加、修改、删除都会生成新版本',
    'Dữ liệu gốc AGV · thêm, sửa, xóa sẽ tạo phiên bản mới',
  ],
  equipment: [
    '설비 기준정보 · 신호·사이클·키트 재고 기준',
    'Equipment master data · signals, cycle times and kit stock rules',
    '設備マスターデータ・信号・サイクル・キット在庫基準',
    '设备主数据 · 信号、节拍、套件库存标准',
    'Dữ liệu gốc thiết bị · tín hiệu, chu kỳ, tiêu chuẩn tồn kho bộ kit',
  ],
  users: [
    '관제 요원 계정 발급과 중지',
    'Issue and suspend operator accounts',
    '管制担当者アカウントの発行と停止',
    '创建和停用监控员账号',
    'Cấp và tạm dừng tài khoản nhân viên giám sát',
  ],
}
const rowsOf = (k) => sheets.value?.[k]?.rows ?? []
const summary = computed(() => {
  if (!sheets.value) return []
  if (tab.value === 'master')
    return [
      [t('시트', 'Sheets', 'シート', '工作表', 'Trang tính'), Object.keys(sheets.value).length],
      [t('구역', 'Zones', 'エリア', '区域', 'Khu vực'), rowsOf('zones').length],
      [t('설비', 'Equipment', '設備', '设备', 'Thiết bị'), rowsOf('equipment').length],
      ['AGV', rowsOf('agvs').length],
    ]
  if (tab.value === 'agvs') {
    const rows = rowsOf('agvs')
    const body = rows.filter((r) => r.agv_kind === '차체').length
    return [
      [
        t('등록', 'Registered', '登録', '已登记', 'Đã đăng ký'),
        t(
          `${rows.length}대`,
          `${rows.length} units`,
          `${rows.length} 台`,
          `${rows.length} 台`,
          `${rows.length} xe`,
        ),
      ],
      [t('부품 AGV', 'Parts AGV', '部品AGV', '零部件AGV', 'AGV linh kiện'), rows.length - body],
      [t('차체 AGV', 'Body AGV', '車体AGV', '车身AGV', 'AGV thân xe'), body],
    ]
  }
  if (tab.value === 'equipment') {
    const n = rowsOf('equipment').length
    return [
      [
        t('설비', 'Equipment', '設備', '设备', 'Thiết bị'),
        t(`${n}대`, `${n} units`, `${n} 台`, `${n} 台`, `${n} thiết bị`),
      ],
    ]
  }
  return []
})

async function loadVersions() {
  try {
    versions.value = await fetchVersions()
    versionsError.value = ''
  } catch (e) {
    versions.value = []
    versionsError.value =
      e?.status === 404 || e?.status === 405
        ? t(
            '서버에 버전 목록이 아직 없습니다.',
            'No version list is available on the server yet.',
            'サーバーにはまだバージョン一覧がありません。',
            '服务器上还没有版本列表。',
          )
        : `${t('버전 목록을 불러오지 못했습니다', 'Could not load the version list', 'バージョン一覧を読み込めませんでした', '无法加载版本列表')}: ${errorDetail(e?.message)}`
  }
}

async function load() {
  try {
    sheets.value = await fetchMasterSheets()
    loadError.value = ''
  } catch (e) {
    loadError.value = `${t('기준정보를 불러오지 못했습니다', 'Could not load master data', 'マスターデータを読み込めませんでした', '无法加载主数据')}: ${errorDetail(e?.message)}`
  }
  await loadVersions()
}

async function onApplied(r) {
  const v =
    r?.version != null
      ? t(
          `v${r.version} 적용됨`,
          `v${r.version} applied`,
          `v${r.version} を適用しました`,
          `已应用 v${r.version}`,
          `Đã áp dụng v${r.version}`,
        )
      : t('적용됨', 'Applied', '適用しました', '已应用')
  applied.value = r?.text ? `${r.text} · ${v}` : v
  if (isFakeMode()) plant.reloadMaster() // 서버 모드는 WebSocket 알림으로 다시 받는다
  await load()
}

onMounted(load)
</script>

<template>
  <div class="ad-page">
    <header class="aa-head">
      <div class="aa-title">
        <h1>{{ t('관리', 'Admin', '管理', '管理') }}</h1>
        <span class="aa-sub">{{ t(...SUBTITLE[tab]) }}</span>
      </div>
      <dl v-if="summary.length" class="aa-sum" data-test="admin-summary">
        <div v-for="[k, v] in summary" :key="k">
          <dt>{{ k }}</dt>
          <dd class="mono">{{ v }}</dd>
        </div>
      </dl>
      <span v-if="version != null && tab !== 'users'" class="ver mono" data-test="current-version">
        {{ t('기준정보', 'Master data', 'マスターデータ', '主数据') }} v{{ version }}
      </span>
    </header>
    <nav
      class="aa-tabs"
      role="tablist"
      :aria-label="t('관리 탭', 'Admin tabs', '管理タブ', '管理选项卡')"
    >
      <button
        v-for="item in TABS"
        :key="item.id"
        type="button"
        role="tab"
        class="aa-tab"
        :class="{ 'is-active': tab === item.id }"
        :aria-selected="tab === item.id"
        :data-test="`tab-${item.id}`"
        @click="pick(item.id)"
      >
        {{ tabLabel(item) }}
      </button>
    </nav>

    <p v-if="applied && tab !== 'users'" class="aa-msg" role="status" data-test="applied">
      {{ applied }}
    </p>
    <p v-if="loadError && tab !== 'users'" class="aa-msg bad" role="alert" data-test="load-error">
      {{ loadError }}
      <button type="button" class="aa-link" @click="load">
        {{ t('다시 읽기', 'Reload', '再読み込み', '重新加载') }}
      </button>
    </p>

    <div class="aa-content">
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
      <p v-else-if="!loadError" class="ad-dim aa-wait">
        {{
          t(
            '기준정보를 읽는 중…',
            'Loading master data…',
            'マスターデータを読み込み中…',
            '正在加载主数据…',
          )
        }}
      </p>
    </div>
  </div>
</template>

<style scoped>
/* 목업(관리 화면): 화면 전체 폭, 흰 머리 띠 + 탭 줄, 본문은 연한 바탕 */
.ad-page {
  height: calc(100vh - var(--header-h, 48px));
  display: flex;
  flex-direction: column;
  overflow: hidden;
  background: var(--surface-2);
  color: var(--text);
}
.aa-content {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: auto;
}
.aa-wait {
  margin: 16px;
}
.ver {
  margin-left: auto;
  color: var(--text-2);
  font-size: var(--fs-sm);
}
</style>
