<script setup>
// 기준정보 미리보기 (T3-40, 목업 FE-MST-01·04)
// - 핵심 수치 (지금 → 올린 값)
// - JSON 파일 올리기: 지금 기준정보에 올린 시트만 덮어 검사·배치를 미리 본다. 반영은 하지 않는다
//   (서버 반영은 Excel 올리기. Excel 미리보기는 서버 검증 전용 API가 생기면 붙인다)
// - 2D 배치 평면: 올린 것(적용 전) / 지금
import { computed, ref, shallowRef } from 'vue'
import { buildLayout } from '@/domain/master/adapter'
import { validateMaster } from '@/domain/master/validate'
import { SHEET_NAME } from '@/domain/master/sheetDefs'
import { OPTIONAL_SHEETS } from '@/api/masterData'
import { masterStats, mergeSheets, nodeBreakdown, parseSheetFiles } from '@/domain/master/preview'
import { applyMasterJson, canApplyJson } from '@/api/masterAdmin'
import LayoutPlan from './LayoutPlan.vue'
import { useControlLocale } from '@/domain/controlLocale'

const props = defineProps({
  sheets: { type: Object, default: null },
})
const emit = defineEmits(['applied'])
const { t } = useControlLocale()
const statLabel = (ko) =>
  ({
    구역: t('구역', 'Zones', '区域', '区域'),
    노드: t('노드', 'Nodes', 'ノード', '节点'),
    간선: t('간선', 'Edges', 'エッジ', '边'),
    AGV: 'AGV',
    설비: t('설비', 'Equipment', '設備', '设备'),
    스테이션: t('스테이션', 'Stations', 'ステーション', '站点'),
    라우팅: t('라우팅', 'Routing', 'ルーティング', '路由'),
    '차체 AGV': t('차체 AGV', 'Body AGVs', '車体 AGV', '车身 AGV'),
    '부품 AGV': t('부품 AGV', 'Parts AGVs', '部品 AGV', '零部件 AGV'),
    사양: t('사양', 'Specifications', '仕様', '规格'),
  })[ko] ?? ko
const validationReason = (ko) => t(ko, 'Validation error', '検証エラー', '验证错误')
const skippedReason = (ko) =>
  t(
    ko,
    'Unsupported or invalid JSON file',
    '未対応または無効な JSON ファイル',
    '不支持或无效的 JSON 文件',
  )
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

// ---- 적용 (가짜 모드 시연, T3-50). 서버 모드는 Excel 올리기로만 반영
const applicable = canApplyJson()
const applying = ref(false)
const applyError = ref('')
async function onApply() {
  const u = upload.value
  if (!applicable || !u?.keys.length || u.errors.length || applying.value) return
  applying.value = true
  applyError.value = ''
  try {
    const r = await applyMasterJson(u.sheets, u.keys)
    upload.value = null
    emit('applied', {
      ...r,
      text: t(
        `JSON 적용 (${u.keys.map((k) => SHEET_NAME[k] ?? k).join(', ')})`,
        `JSON applied (${u.keys.join(', ')})`,
        `JSON を適用 (${u.keys.map(sheetLabel).join(', ')})`,
        `已应用 JSON（${u.keys.map(sheetLabel).join(', ')}）`,
        `Đã áp dụng JSON (${u.keys.map(sheetLabel).join(', ')})`,
      ),
    })
  } catch (e) {
    applyError.value = `${t('적용하지 못했습니다', 'Could not apply', '適用できませんでした', '无法应用')}: ${
      e?.errors?.length
        ? e.errors.map((x) => x.reason).join(' / ')
        : e?.message || t('알 수 없는 오류', 'Unknown error', '不明なエラー', '未知错误')
    }`
  } finally {
    applying.value = false
  }
}

function layoutOf(sheets) {
  try {
    return sheets ? buildLayout(sheets) : null
  } catch {
    return null
  }
}
const curLayout = computed(() => layoutOf(props.sheets))
const curStats = computed(() => masterStats(curLayout.value, props.sheets))

// ---- 올린 JSON
const fileInput = ref(null)
const upload = shallowRef(null) // { keys, sheets(합친 것), layout, errors, warnings, skipped }
const reading = ref(false)

// files: File 목록 (테스트는 { name, text() } 모양이면 됨)
async function readFiles(files) {
  if (!files.length) return
  reading.value = true
  try {
    const texts = await Promise.all(
      files.map(async (f) => ({ name: f.name, text: await f.text() })),
    )
    const { sheets: up, skipped } = parseSheetFiles(texts)
    const keys = Object.keys(up)
    const merged = mergeSheets(props.sheets, up)
    const { errors, warnings } = keys.length
      ? validateMaster(merged, { optional: OPTIONAL_SHEETS, strict: false })
      : { errors: [], warnings: [] }
    upload.value = {
      keys,
      sheets: merged,
      layout: keys.length ? layoutOf(merged) : null,
      errors,
      warnings,
      skipped,
    }
  } finally {
    reading.value = false
  }
}
function onPick(e) {
  const files = [...(e.target.files || [])]
  e.target.value = ''
  return readFiles(files)
}
function clearUpload() {
  upload.value = null
}
defineExpose({ readFiles })

const upStats = computed(() =>
  upload.value?.layout ? masterStats(upload.value.layout, upload.value.sheets) : null,
)
const rows = computed(() =>
  curStats.value.map((s, i) => ({ ...s, next: upStats.value ? upStats.value[i].value : null })),
)
function nodeText(layout) {
  const n = nodeBreakdown(layout)
  const z = layout?.ZONES?.length ?? 0
  const e = layout?.EDGES?.length ?? 0
  return t(
    `구역 ${z} · 노드 ${n.total} (차체 ${n.body} · 부품 ${n.part}) · 간선 ${e}`,
    `Zones ${z} · Nodes ${n.total} (body ${n.body} · parts ${n.part}) · Edges ${e}`,
    `区域 ${z}・ノード ${n.total}（車体 ${n.body}・部品 ${n.part}）・エッジ ${e}`,
    `区域 ${z} · 节点 ${n.total}（车身 ${n.body} · 零部件 ${n.part}）· 边 ${e}`,
    `Khu vực ${z} · Nút ${n.total} (thân xe ${n.body} · linh kiện ${n.part}) · Cạnh ${e}`,
  )
}
</script>

<template>
  <section
    class="pv-card"
    :aria-label="t('핵심 수치', 'Key figures', '主要数値', '关键指标')"
    data-test="master-stats"
  >
    <header class="pv-card-head">
      <h2>{{ t('핵심 수치', 'Key figures', '主要数値', '关键指标') }}</h2>
      <span class="sub"
        >{{ t('지금 3D가 쓰는 값', 'Current 3D values', '現在の 3D 値', '当前 3D 使用的值')
        }}<template v-if="upStats">
          →
          {{
            t(
              '올린 기준정보',
              'uploaded master data',
              'アップロードしたマスターデータ',
              '上传的主数据',
            )
          }}</template
        ></span
      >
    </header>
    <div class="stats">
      <div v-for="s in rows" :key="s.key" class="stat" :data-test="`stat-${s.key}`">
        <div class="lbl">{{ statLabel(s.label) }}</div>
        <div class="val mono">{{ s.value }}</div>
        <div
          v-if="s.next != null"
          class="next mono"
          :class="{ changed: s.next !== s.value }"
          data-test="stat-next"
        >
          → {{ s.next }}
        </div>
      </div>
    </div>
  </section>

  <section
    class="pv-card"
    :aria-label="t('JSON 미리보기', 'JSON preview', 'JSON プレビュー', 'JSON 预览')"
    data-test="json-preview"
  >
    <header class="pv-card-head">
      <h2>
        {{ t('JSON으로 미리보기', 'Preview with JSON', 'JSON でプレビュー', '使用 JSON 预览') }}
      </h2>
      <span class="sub"
        >{{
          t(
            '팀 기준정보 형식(zones.json …)으로 올린 시트만 바꿔 검사·배치를 미리 봅니다.',
            'Preview validation and layout by replacing only uploaded sheets in the team master-data format (zones.json …).',
            'チームのマスターデータ形式（zones.json …）で、アップロードしたシートのみ置換して検証・配置をプレビューします。',
            '使用团队主数据格式（zones.json …），仅替换上传的工作表以预览验证和布局。',
          )
        }}
        <template v-if="applicable">{{
          t(
            '가짜 모드에서는 [적용]으로 3D까지 바꿔 볼 수 있습니다(새로 고치면 원래대로).',
            'In demo mode, Apply also updates 3D until refresh.',
            'デモモードでは［適用］で 3D も更新できます（再読み込みで元に戻ります）。',
            '演示模式下可通过“应用”更新 3D（刷新后恢复）。',
          )
        }}</template
        ><template v-else
          ><b>{{ t('반영하지 않습니다', 'Not applied', '反映しません', '不会应用') }}</b> ({{
            t(
              '반영은 Excel 올리기',
              'use Excel upload to apply',
              '反映は Excel アップロード',
              '请使用 Excel 上传应用',
            )
          }})</template
        ></span
      >
    </header>
    <div class="pv-card-body">
      <div class="ad-tools">
        <button
          type="button"
          class="pv-btn"
          data-test="json-pick"
          :disabled="reading"
          @click="fileInput?.click()"
        >
          {{
            reading
              ? t('읽는 중…', 'Reading…', '読み込み中…', '正在读取…')
              : t(
                  'JSON 파일 고르기 (여러 개)',
                  'Choose JSON files',
                  'JSON ファイルを選択（複数可）',
                  '选择 JSON 文件（可多选）',
                )
          }}
        </button>
        <input
          ref="fileInput"
          type="file"
          accept=".json,application/json"
          multiple
          hidden
          data-test="json-file"
          @change="onPick"
        />
        <button
          v-if="applicable && upload?.keys.length"
          type="button"
          class="pv-btn primary"
          data-test="json-apply"
          :disabled="!!upload.errors.length || applying"
          :title="
            upload.errors.length
              ? t(
                  '틀린 곳을 고쳐야 적용할 수 있습니다',
                  'Fix validation errors before applying',
                  '検証エラーを修正してから適用してください',
                  '请修复验证错误后再应用',
                )
              : ''
          "
          @click="onApply"
        >
          {{
            applying
              ? t('적용하는 중…', 'Applying…', '適用中…', '正在应用…')
              : t('적용', 'Apply', '適用', '应用')
          }}
        </button>
        <button
          v-if="upload"
          type="button"
          class="pv-btn"
          data-test="json-clear"
          @click="clearUpload"
        >
          {{ t('올린 것 버리기', 'Discard upload', 'アップロードを破棄', '放弃上传内容') }}
        </button>
      </div>
      <p v-if="applyError" class="ad-err" role="alert" data-test="json-apply-error">
        {{ applyError }}
      </p>
      <template v-if="upload">
        <p class="ad-dim" data-test="json-summary">
          {{
            t(
              `올린 시트 ${upload.keys.length}개`,
              `${upload.keys.length} uploaded sheets`,
              `アップロード済み ${upload.keys.length} シート`,
              `已上传 ${upload.keys.length} 个工作表`,
              `Đã tải lên ${upload.keys.length} trang`,
            )
          }}<template v-if="upload.keys.length">
            ({{ upload.keys.map(sheetLabel).join(', ') }})</template
          >
          ·
          {{
            t('나머지는 지금 값', 'others use current values', 'その他は現在値', '其余使用当前值')
          }}
        </p>
        <ul v-if="upload.skipped.length" class="skip" data-test="json-skipped">
          <li v-for="s in upload.skipped" :key="s.name">
            <span class="mono">{{ s.name }}</span> — {{ skippedReason(s.reason) }}
          </li>
        </ul>
        <p v-if="upload.keys.length && !upload.errors.length" class="ok" data-test="json-ok">
          {{
            t(
              `검사 통과 (경고 ${upload.warnings.length}개)`,
              `Validation passed (${upload.warnings.length} warnings)`,
              `検証合格（警告 ${upload.warnings.length} 件）`,
              `验证通过（${upload.warnings.length} 个警告）`,
              `Kiểm tra đạt (${upload.warnings.length} cảnh báo)`,
            )
          }}
        </p>
        <div v-if="upload.errors.length" data-test="json-errors">
          <p class="ad-err">
            {{
              t(
                `틀린 곳 ${upload.errors.length}개`,
                `${upload.errors.length} errors`,
                `${upload.errors.length} 件のエラー`,
                `${upload.errors.length} 个错误`,
                `${upload.errors.length} lỗi`,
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
                <tr v-for="(e, i) in upload.errors" :key="i">
                  <td>{{ e.sheet ? sheetLabel(e.sheet) : '—' }}</td>
                  <td class="r mono">{{ e.row ?? '—' }}</td>
                  <td class="mono">{{ e.field || '—' }}</td>
                  <td class="wrap">{{ validationReason(e.message) }}</td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>
      </template>
    </div>
  </section>

  <div class="plans">
    <section
      v-if="upload?.keys.length"
      class="pv-card"
      :aria-label="t('올린 배치', 'Uploaded layout', 'アップロードした配置', '上传的布局')"
      data-test="plan-upload"
    >
      <header class="pv-card-head">
        <h2>
          {{
            t(
              '올린 기준정보 배치 (적용 전)',
              'Uploaded master-data layout (before apply)',
              'アップロードしたマスターデータ配置（適用前）',
              '上传的主数据布局（应用前）',
            )
          }}
        </h2>
        <span class="sub">{{ nodeText(upload.layout) }}</span>
      </header>
      <div class="pv-card-body"><LayoutPlan :layout="upload.layout" /></div>
    </section>
    <section
      class="pv-card"
      :aria-label="t('지금 배치', 'Current layout', '現在の配置', '当前布局')"
      data-test="plan-current"
    >
      <header class="pv-card-head">
        <h2>{{ t('지금 배치', 'Current layout', '現在の配置', '当前布局') }}</h2>
        <span class="sub">{{ nodeText(curLayout) }}</span>
      </header>
      <div class="pv-card-body"><LayoutPlan :layout="curLayout" /></div>
    </section>
  </div>
</template>

<style scoped>
.stats {
  display: grid;
  grid-template-columns: repeat(7, minmax(0, 1fr));
}
.stat {
  padding: 10px 14px;
  border-left: 1px solid var(--line);
}
.stat:first-child {
  border-left: 0;
}
.lbl {
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.val {
  margin-top: 4px;
  font-size: 22px;
  font-weight: 600;
}
.next {
  font-size: var(--fs-sm);
  color: var(--text-3);
}
.next.changed {
  color: var(--warning);
  font-weight: 600;
}
.plans {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(420px, 1fr));
  gap: 12px;
}
.skip {
  margin: 4px 0;
  padding-left: 18px;
  color: var(--warning);
  font-size: var(--fs-sm);
}
.ok {
  margin: 6px 0 0;
  color: var(--text-2);
  font-size: var(--fs-sm);
}
@media (max-width: 900px) {
  .stats {
    grid-template-columns: repeat(4, minmax(0, 1fr));
  }
}
</style>
