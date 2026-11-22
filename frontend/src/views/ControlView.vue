<script setup>
// 관제 화면: 전체 화면 3D + 그 위에 뜨는 서랍·카드 층(ControlOverlay).
// 들어오면 기준정보 → REST 처음 값 → 실시간 연결(plant.start), 나가면 연결을 끊는다(plant.stop).
// 기준정보가 틀리면 빈 바닥 + "기준정보를 확인해 주세요" (관리자에게는 틀린 곳을 더 보여 줌).
// 기준정보가 비었으면(서버 버전 0) 오류가 아니라 "올려 주세요" 안내. 올리면 알림을 받아 새로고침 없이 공장이 나타난다.
// VITE_MASTER_EMPTY_NOTICE=false면 빈 상태 안내를 숨긴다(T3-VVV 시연 영상: 빈 화면에서 시작). 없으면 안내한다.
import { computed, onMounted, onUnmounted, ref } from 'vue'
import FactoryScene from '@/components/scene/FactoryScene.vue'
import ControlOverlay from '@/components/control/ControlOverlay.vue'
import { usePlantStore } from '@/stores/plant'
import { useSessionStore } from '@/stores/session'
import { SHEET_NAME } from '@/domain/master/sheetDefs'
import { useControlLocale } from '@/domain/controlLocale'

const MAX_ERRORS = 8

const plant = usePlantStore()
const session = useSessionStore()
const { t } = useControlLocale()
const startError = ref('')
const emptyNotice = import.meta.env.VITE_MASTER_EMPTY_NOTICE !== 'false'

const masterError = computed(() => plant.masterError)
const errorRows = computed(() => (plant.masterError?.errors || []).slice(0, MAX_ERRORS))
const moreErrors = computed(() =>
  Math.max(0, (plant.masterError?.errors || []).length - MAX_ERRORS),
)
const where = (e) =>
  [
    e.sheet ? t(SHEET_NAME[e.sheet] || e.sheet, e.sheet, e.sheet, e.sheet) : null,
    e.row
      ? t(`${e.row}행`, `Row ${e.row}`, `${e.row} 行`, `第 ${e.row} 行`, `Hàng ${e.row}`)
      : null,
    e.field,
  ]
    .filter(Boolean)
    .join(' · ')

onMounted(async () => {
  try {
    await plant.start()
  } catch (e) {
    startError.value = String(e?.message || e)
  }
})
onUnmounted(() => plant.stop())
</script>

<template>
  <div class="control">
    <FactoryScene class="scene" />
    <ControlOverlay />
    <section v-if="masterError" class="notice" role="alert">
      <h2 class="notice-title">
        {{
          t(
            '기준정보를 확인해 주세요',
            'Check master data',
            'マスターデータを確認してください',
            '请检查主数据',
          )
        }}
      </h2>
      <template v-if="session.isAdmin">
        <p class="notice-text">
          {{
            t(
              masterError.message,
              'Master data validation failed.',
              'マスターデータの検証に失敗しました。',
              '主数据验证失败。',
            )
          }}
        </p>
        <ul v-if="errorRows.length" class="notice-list">
          <li v-for="(e, i) in errorRows" :key="i">
            <span v-if="where(e)" class="notice-where">{{ where(e) }}</span>
            {{ t(e.message, 'Check this value.', 'この値を確認してください。', '请检查此值。') }}
          </li>
        </ul>
        <p v-if="moreErrors" class="notice-text">
          {{
            t(
              `그 밖에 ${moreErrors}개 더 있습니다.`,
              `${moreErrors} more issues.`,
              `ほかに ${moreErrors} 件あります。`,
              `另有 ${moreErrors} 个问题。`,
              `Còn ${moreErrors} vấn đề khác.`,
            )
          }}
        </p>
      </template>
      <p v-else class="notice-text">
        {{
          t(
            '3D 배치를 그릴 수 없습니다. 관리자에게 알려 주세요.',
            'The 3D layout could not be rendered. Contact an administrator.',
            '3D レイアウトを表示できません。管理者に連絡してください。',
            '无法显示 3D 布局，请联系管理员。',
          )
        }}
      </p>
    </section>
    <section v-else-if="plant.masterEmpty && emptyNotice" class="notice notice-empty" role="status">
      <h2 class="notice-title">
        {{
          t(
            '기준정보가 없습니다',
            'No master data',
            'マスターデータがありません',
            '没有主数据',
            'Chưa có dữ liệu chủ',
          )
        }}
      </h2>
      <p v-if="session.isAdmin" class="notice-text">
        {{
          t(
            '기준정보를 올려 주세요(관리 → 기준정보).',
            'Upload master data (Admin → Master data).',
            'マスターデータをアップロードしてください（管理 → マスターデータ）。',
            '请上传主数据（管理 → 主数据）。',
            'Hãy tải lên dữ liệu chủ (Quản trị → Dữ liệu chủ).',
          )
        }}
      </p>
      <p v-else class="notice-text">
        {{
          t(
            '기준정보가 올라오면 공장이 나타납니다. 관리자에게 알려 주세요.',
            'The plant appears once master data is uploaded. Contact an administrator.',
            'マスターデータがアップロードされると工場が表示されます。管理者に連絡してください。',
            '上传主数据后将显示工厂。请联系管理员。',
            'Nhà máy sẽ hiển thị khi dữ liệu chủ được tải lên. Hãy báo cho quản trị viên.',
          )
        }}
      </p>
    </section>
    <p v-else-if="plant.loading && !plant.layout" class="loading">
      {{
        t(
          '기준정보를 불러오는 중입니다',
          'Loading master data',
          'マスターデータを読み込み中',
          '正在加载主数据',
        )
      }}
    </p>
    <p v-if="startError" class="notice notice-small" role="alert">
      {{
        t(
          `실시간 연결을 시작하지 못했습니다: ${startError}`,
          'Could not start the live connection.',
          'リアルタイム接続を開始できませんでした。',
          '无法启动实时连接。',
        )
      }}
    </p>
  </div>
</template>

<style scoped>
.control {
  position: absolute;
  inset: 0;
}
.scene {
  position: absolute;
  inset: 0;
}
.notice {
  position: absolute;
  top: 24px;
  left: 50%;
  transform: translateX(-50%);
  z-index: 5;
  width: min(560px, calc(100% - 32px));
  max-height: calc(100% - 48px);
  overflow: auto;
  margin: 0;
  padding: 12px 16px;
  color: var(--text);
  background: var(--surface);
  border: 1px solid var(--line-strong);
  border-left: 3px solid var(--warning);
  border-radius: var(--radius);
  box-shadow: var(--shadow);
}
.notice-empty {
  border-left-color: var(--line-strong);
}
.notice-small {
  top: auto;
  bottom: 72px;
  font-size: var(--fs-sm);
}
.notice-title {
  margin: 0 0 6px;
  font-size: var(--fs-lg);
  font-weight: 600;
}
.notice-text {
  margin: 4px 0;
  font-size: var(--fs-md);
  color: var(--text-2);
}
.notice-list {
  margin: 6px 0;
  padding-left: 18px;
  font-size: var(--fs-sm);
}
.notice-list li {
  margin: 2px 0;
}
.notice-where {
  margin-right: 6px;
  font-family: var(--font-mono);
  color: var(--text-2);
}
.loading {
  position: absolute;
  top: 24px;
  left: 50%;
  transform: translateX(-50%);
  z-index: 5;
  margin: 0;
  padding: 6px 12px;
  font-size: var(--fs-sm);
  color: var(--text-2);
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius);
}
</style>
