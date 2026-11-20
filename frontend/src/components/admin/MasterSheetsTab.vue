<script setup>
// 기준정보 탭: 시트 보기 · Excel 내보내기(가짜 모드는 화면에서 만듦) · Excel 올리기 · 버전 목록
// 올리기는 16개 시트를 통째로 반영한다. 실패하면 시트·행·열·이유 표를 보여 주고 아무것도 바뀌지 않는다.
import { computed, ref } from 'vue'
import { exportWorkbook, importWorkbook } from '@/api/masterAdmin'
import { apiMode } from '@/api/mode'
import { SHEET_KEYS, SHEET_NAME } from '@/domain/master/sheetDefs'
import { mdhm } from '@/components/control/format'
import ConfirmDialog from '@/components/plans/ConfirmDialog.vue'
import MasterPreview from './MasterPreview.vue'
import { useControlLocale } from '@/domain/controlLocale'
import '@/components/plans/plans.css'
import './admin.css'

const props = defineProps({
  sheets: { type: Object, default: null },
  versions: { type: Array, default: () => [] },
  versionsError: { type: String, default: '' },
})
const emit = defineEmits(['applied'])
const { t } = useControlLocale()
const validationReason = (ko) => t(ko, 'Validation error', '検証エラー', '验证错误')
const sheetLabel = (key) =>
  ({
    zones: t('구역', 'Zones', '区域', '区域'),
    stations: t('스테이션', 'Stations', 'ステーション', '站点'),
    routes: t('운반 구간', 'Routes', '搬送区間', '运输区段'),
    equipment: t('설비', 'Equipment', '設備', '设备'),
    tags: t('태그', 'Tags', 'タグ', '标签'),
    agvs: 'AGV',
    specs: t('사양', 'Specifications', '仕様', '规格'),
    routing: t('라우팅', 'Routing', 'ルーティング', '路由'),
    kits: t('키트', 'Kits', 'キット', '套件'),
    inventory_policy: t('재고 기준', 'Inventory policy', '在庫基準', '库存策略'),
    codes: t('공통 코드', 'Common codes', '共通コード', '公共代码'),
    settings: t('운영 기준', 'Operating settings', '運用基準', '运行标准'),
    production_plan: t('투입 계획', 'Production plan', '投入計画', '生产计划'),
    nodes: t('노드', 'Nodes', 'ノード', '节点'),
    edges: t('간선', 'Edges', 'エッジ', '边'),
    route_matrix: t('구간 거리표', 'Route matrix', '区間距離表', '区段距离表'),
  })[key] ??
  SHEET_NAME[key] ??
  key

const sourceLabel = (source) =>
  ({
    EDIT: t('화면 수정', 'Screen edit', '画面編集', '界面编辑'),
    IMPORT: t('Excel 올리기', 'Excel upload', 'Excel アップロード', 'Excel 上传'),
    FILE: t('파일', 'File', 'ファイル', '文件'),
  })[source] ?? source

const sheetKeys = computed(() => SHEET_KEYS.filter((k) => props.sheets?.[k]))
const current = ref('agvs')
const body = computed(() => props.sheets?.[current.value] ?? null)
const show = (v) => (v === null || v === undefined || v === '' ? '' : v)

/* ───────── 내보내기 ───────── */
const fakeMode = apiMode() !== 'server'
const exporting = ref(false)
const message = ref('')
const messageBad = ref(false)
function say(t, bad = false) {
  message.value = t
  messageBad.value = bad
}

async function onExport() {
  if (exporting.value) return
  exporting.value = true
  say('')
  try {
    const { blob, filename } = await exportWorkbook()
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = filename
    document.body.appendChild(a)
    a.click()
    a.remove()
    setTimeout(() => URL.revokeObjectURL(url), 1000)
  } catch (e) {
    say(
      `${t('내보내지 못했습니다', 'Could not export', 'エクスポートできませんでした', '无法导出')}: ${e?.message || t('알 수 없는 오류', 'Unknown error', '不明なエラー', '未知错误')}`,
      true,
    )
  } finally {
    exporting.value = false
  }
}

/* ───────── 올리기 ───────── */
const fileInput = ref(null)
const picked = ref(null)
const importing = ref(false)
const importErrors = ref([])

function onPick(e) {
  const f = e.target.files?.[0]
  e.target.value = ''
  if (!f) return
  importErrors.value = []
  say('')
  picked.value = f
}

async function doImport() {
  const f = picked.value
  if (!f || importing.value) return
  importing.value = true
  try {
    const r = await importWorkbook(f)
    emit('applied', {
      ...r,
      text: t(
        `${f.name} 올림`,
        `${f.name} uploaded`,
        `${f.name} をアップロード`,
        `已上传 ${f.name}`,
        `Đã tải lên ${f.name}`,
      ),
    })
    importErrors.value = []
  } catch (e) {
    importErrors.value = e?.status === 400 ? (e.errors ?? []) : []
    if (e?.status === 404 || e?.status === 405)
      say(
        `${t('서버에 아직 올리기 기능이 없습니다', 'Upload is not available on the server yet', 'アップロード機能はまだサーバーにありません', '服务器尚不支持上传')}: ${e.message}`,
        true,
      )
    else
      say(
        `${t('올리지 못했습니다', 'Could not upload', 'アップロードできませんでした', '无法上传')}: ${e?.message || t('알 수 없는 오류', 'Unknown error', '不明なエラー', '未知错误')}. ${t('기준정보는 바뀌지 않았습니다.', 'Master data was not changed.', 'マスターデータは変更されていません。', '主数据未更改。')}`,
        true,
      )
  } finally {
    importing.value = false
    picked.value = null
  }
}
</script>

<template>
  <div class="ms">
    <p
      v-if="message"
      class="ad-msg"
      :class="{ bad: messageBad }"
      role="status"
      data-test="ms-message"
    >
      {{ message }}
    </p>

    <div class="ms-grid">
      <MasterPreview :sheets="sheets" @applied="(r) => emit('applied', r)" />

      <section class="aa-section ms-excel" aria-label="Excel">
        <header>
          <h2>Excel</h2>
          <span class="sub">{{
            t(
              '16개 시트를 통째로 내려받고 올립니다. 올리면 전체를 검사하고, 틀린 곳이 하나라도 있으면 반영하지 않습니다.',
              'Download or upload all 16 sheets together. The upload is rejected if any validation error is found.',
              '16シートをまとめてダウンロード・アップロードします。検証エラーが1件でもある場合は反映しません。',
              '一次下载或上传全部16个工作表。只要有一处验证错误就不会应用。',
            )
          }}</span>
        </header>
        <div class="aa-section-body">
          <div class="ad-tools">
            <button
              type="button"
              class="aa-btn"
              data-test="export"
              :disabled="exporting"
              :title="
                fakeMode
                  ? t(
                      '지금 화면의 기준정보로 Excel 파일을 만듭니다',
                      'Create an Excel file from the current screen data',
                      '現在の画面データから Excel ファイルを作成します',
                      '根据当前界面数据创建 Excel 文件',
                    )
                  : ''
              "
              @click="onExport"
            >
              {{
                exporting
                  ? t('만드는 중…', 'Creating…', '作成中…', '正在创建…')
                  : t('Excel 내보내기', 'Export Excel', 'Excel をエクスポート', '导出 Excel')
              }}
            </button>
            <button
              type="button"
              class="aa-btn primary"
              data-test="import"
              :disabled="importing"
              @click="fileInput?.click()"
            >
              {{
                importing
                  ? t('검사하는 중…', 'Validating…', '検証中…', '正在验证…')
                  : t('Excel 올리기', 'Excel upload', 'Excel アップロード', 'Excel 上传')
              }}
            </button>
            <input
              ref="fileInput"
              type="file"
              accept=".xlsx,application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
              hidden
              data-test="import-file"
              @change="onPick"
            />
            <span v-if="fakeMode" class="ad-dim">{{
              t(
                '가짜 모드: 내보내기는 지금 기준정보로 만듦, 올리기는 버전만 올림',
                'Demo mode: export uses current data; upload only increments the version',
                'デモモード：現在データをエクスポートし、アップロードはバージョンのみ更新',
                '演示模式：导出当前数据，上传仅更新版本',
              )
            }}</span>
          </div>
          <div v-if="importErrors.length" data-test="import-errors">
            <p class="ad-err">
              {{
                t(
                  `틀린 곳 ${importErrors.length}개 (반영하지 않음)`,
                  `${importErrors.length} errors (not applied)`,
                  `${importErrors.length} 件のエラー（未反映）`,
                  `${importErrors.length} 个错误（未应用）`,
                  `${importErrors.length} lỗi (không áp dụng)`,
                )
              }}
            </p>
            <div class="ad-scroll errs">
              <table>
                <thead>
                  <tr>
                    <th scope="col">{{ t('시트', 'Sheet', 'シート', '工作表') }}</th>
                    <th scope="col" class="r">{{ t('행', 'Row', '行', '行') }}</th>
                    <th scope="col">{{ t('열', 'Column', '列', '列') }}</th>
                    <th scope="col">{{ t('이유', 'Reason', '理由', '原因') }}</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="(e, i) in importErrors" :key="i">
                    <td>{{ e.sheet ? sheetLabel(e.sheet) : '—' }}</td>
                    <td class="r mono">{{ e.row ?? '—' }}</td>
                    <td class="mono">{{ e.field || '—' }}</td>
                    <td class="wrap">{{ validationReason(e.reason) }}</td>
                  </tr>
                </tbody>
              </table>
            </div>
          </div>
        </div>
      </section>

      <div class="cols ms-cols">
        <section
          class="aa-section ad-card"
          :aria-label="t('시트 보기', 'View sheets', 'シート表示', '查看工作表')"
        >
          <header>
            <h2>{{ t('시트', 'Sheet', 'シート', '工作表') }}</h2>
            <select
              v-model="current"
              class="ad-select"
              :aria-label="t('시트 고르기', 'Select sheet', 'シートを選択', '选择工作表')"
              data-test="sheet-select"
            >
              <option v-for="k in sheetKeys" :key="k" :value="k">
                {{ sheetLabel(k) }} ({{ k }})
              </option>
            </select>
            <span v-if="body" class="sub">{{
              t(
                `${body.rows.length}행`,
                `${body.rows.length} rows`,
                `${body.rows.length} 行`,
                `${body.rows.length} 行`,
                `${body.rows.length} hàng`,
              )
            }}</span>
            <span class="sub aa-right">{{
              t(
                '보기 전용 · AGV·설비는 각 탭에서 고칩니다',
                'Read only · Edit AGVs and equipment in their tabs',
                '表示専用・AGV と設備は各タブで編集',
                '只读 · 请在相应选项卡编辑 AGV 和设备',
              )
            }}</span>
          </header>
          <div class="ad-scroll">
            <table v-if="body" data-test="sheet-table">
              <thead>
                <tr>
                  <th v-for="c in body.columns" :key="c" scope="col" class="mono">{{ c }}</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="(r, i) in body.rows" :key="i">
                  <td v-for="c in body.columns" :key="c">{{ show(r[c]) }}</td>
                </tr>
              </tbody>
            </table>
          </div>
        </section>

        <section
          class="aa-section ad-card"
          :aria-label="t('버전', 'Versions', 'バージョン', '版本')"
          data-test="versions"
        >
          <header>
            <h2>{{ t('버전', 'Versions', 'バージョン', '版本') }}</h2>
            <span v-if="versions.length" class="sub"
              >{{ t('지금', 'Current', '現在', '当前') }} v{{ versions[0].version }}</span
            >
          </header>
          <p v-if="versionsError" class="ad-msg bad vmsg">{{ versionsError }}</p>
          <div class="ad-scroll">
            <table>
              <thead>
                <tr>
                  <th scope="col" class="r">{{ t('버전', 'Versions', 'バージョン', '版本') }}</th>
                  <th scope="col">{{ t('시각', 'Time', '時刻', '时间') }}</th>
                  <th scope="col">{{ t('방법', 'Method', '方法', '方式') }}</th>
                  <th scope="col">{{ t('내용', 'Details', '内容', '内容') }}</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="v in versions" :key="v.version" data-test="version-row">
                  <td class="r mono">v{{ v.version }}</td>
                  <td class="mono">{{ v.appliedAt ? mdhm(v.appliedAt) : '—' }}</td>
                  <td>{{ sourceLabel(v.source) }}</td>
                  <td class="wrap">
                    {{ v.summary }}
                    <span v-if="v.appliedBy" class="ad-dim mono">· {{ v.appliedBy }}</span>
                  </td>
                </tr>
                <tr v-if="!versions.length && !versionsError">
                  <td colspan="4" class="dim">
                    {{ t('버전이 없습니다', 'No versions', 'バージョンがありません', '没有版本') }}
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </section>
      </div>
    </div>

    <ConfirmDialog
      :open="!!picked"
      :title="t('Excel 올리기', 'Upload Excel', 'Excel をアップロード', '上传 Excel')"
      :confirm-text="t('올리기', 'Upload', 'アップロード', '上传')"
      :busy="importing"
      @confirm="doImport"
      @cancel="picked = null"
    >
      <p class="dlg-text">
        <b>{{ picked?.name }}</b
        >{{
          t(
            '로 기준정보 전체를 바꿉니다.',
            ' replaces all master data.',
            ' ですべてのマスターデータを置き換えます。',
            ' 将替换全部主数据。',
          )
        }}
      </p>
      <p class="dlg-text sub">
        {{
          t(
            '검사를 통과하면 새 버전이 되고 FMS·시뮬레이터·화면이 다시 읽습니다. 진행 중인 작업은 옛 값으로 끝납니다.',
            'After validation, a new version is created and FMS, simulators, and screens reload it. Running tasks finish with the old values.',
            '検証に合格すると新しいバージョンになり、FMS・シミュレーター・画面が再読み込みします。進行中の作業は旧データで完了します。',
            '验证通过后会创建新版本，FMS、模拟器和界面将重新加载。正在进行的任务仍使用旧值完成。',
          )
        }}
      </p>
    </ConfirmDialog>
  </div>
</template>

<style scoped>
.ms {
  display: flex;
  flex-direction: column;
  padding: 0 0 24px;
}
.ms > .ad-msg {
  margin: 12px 16px 0;
}
/* 기준정보 탭: 한 열로 크게 쌓는다 (핵심 수치 → JSON → 지금 배치 → Excel → 시트·버전) */
.ms-grid {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 12px 16px 0;
}
.cols {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 380px;
  gap: 12px;
  align-items: start;
}
.errs {
  max-height: 240px;
  min-height: 0;
}
.vmsg {
  margin: 10px 14px 0;
}
.dlg-text {
  margin: 0 0 6px;
}
.dlg-text.sub {
  color: var(--text-2);
  font-size: var(--fs-sm);
}
@media (max-width: 1000px) {
  .cols {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
