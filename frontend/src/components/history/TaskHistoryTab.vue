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
import { useControlLocale } from '@/domain/controlLocale'

const { t } = useControlLocale()
const taskType = (type) =>
  ({
    BODY_TRANSFER: t('차체 운반', 'Body transfer', '車体搬送', '车身运输'),
    KIT_SUPPLY: t('키트 공급', 'Kit supply', 'キット供給', '套件供应'),
    CHARGE: t('충전', 'Charging', '充電', '充电'),
  })[type] || label(TASK_TYPE_LABEL, type)
const taskStatus = (status) =>
  ({
    PLANNED: t('예정', 'Planned', '予定', '计划中'),
    REQUESTED: t('요청됨', 'Requested', '依頼済み', '已请求'),
    ASSIGNED: t('배정됨', 'Assigned', '割当済み', '已分配'),
    TO_PICKUP: t('픽업 이동', 'To pickup', '受取へ移動', '前往取货'),
    LOADING: t('적재', 'Loading', '積載', '装载'),
    TO_DROPOFF: t('운송', 'Transporting', '搬送中', '运输中'),
    UNLOADING: t('하역', 'Unloading', '荷降ろし', '卸载'),
    COMPLETED: t('완료', 'Completed', '完了', '完成'),
    BLOCKED: t('진행 불가', 'Blocked', '進行不可', '无法进行'),
    FAILED: t('실패', 'Failed', '失敗', '失败'),
    CANCELLED: t('취소', 'Cancelled', 'キャンセル', '取消'),
  })[status] || label(TASK_STATUS_LABEL, status)
const legLabel = (leg) =>
  ({
    1: t('BF → 셀', 'BF → Cell', 'BF → セル', 'BF → 单元'),
    2: t('셀 → 검사', 'Cell → Inspection', 'セル → 検査', '单元 → 检查'),
  })[leg] || LEG_LABEL[leg]
const assignment = (task) => {
  const reason = task.assignment?.reason
  const labels = {
    NEAREST: t('가장 가까움', 'Nearest', '最寄り', '最近'),
    REASSIGN_CELL_FAULT: t(
      '셀 고장 재배정',
      'Reassigned after cell fault',
      'セル故障による再割当',
      '单元故障重新分配',
    ),
    REASSIGN_AGV_LOST: t(
      '통신 끊김 재배정',
      'Reassigned after communication loss',
      '通信切断による再割当',
      '通信中断重新分配',
    ),
    MANUAL: t('수동 배정', 'Manual assignment', '手動割当', '手动分配'),
  }
  const text = labels[reason] || assignText(task)
  return task.assignment?.prevAgvId
    ? `${text} (${task.assignment.prevAgvId} → ${task.assignment.agvId ?? '?'})`
    : text
}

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
    error.value = `${t('운송 작업을 불러오지 못했습니다', 'Could not load transport tasks', '搬送作業を読み込めませんでした', '无法加载运输任务')}: ${e?.message || t('알 수 없는 오류', 'Unknown error', '不明なエラー', '未知错误')}`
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
  <section
    class="pv-card"
    :aria-label="t('운송 작업 이력', 'Transport task history', '搬送作業履歴', '运输任务历史')"
  >
    <header class="pv-card-head">
      <h2>{{ t('운송 작업', 'Transport tasks', '搬送作業', '运输任务') }}</h2>
      <span class="sub" data-test="task-sum"
        ><span class="mono">{{ rows.length }}</span
        >{{ t('건', ' total', '件', '项') }} · {{ t('진행 중', 'In progress', '進行中', '进行中') }}
        <span class="mono">{{ sum.open }}</span> · {{ t('완료', 'Done', '完了', '完成') }}
        <span class="mono">{{ sum.done }}</span> · {{ t('막힘', 'Blocked', 'ブロック', '阻塞') }}
        <span class="mono">{{ sum.blocked }}</span> ·
        {{ t('재배정', 'Reassigned', '再割当', '重新分配') }}
        <span class="mono">{{ sum.reassigned }}</span></span
      >
      <span v-if="loadedAt" class="sub pv-right mono"
        >{{ hms(loadedAt) }} {{ t('기준', 'as of', '時点', '截至') }}</span
      >
      <button
        type="button"
        class="pv-btn"
        :class="{ 'pv-right': !loadedAt }"
        :disabled="loading"
        data-test="reload"
        @click="load"
      >
        {{
          loading
            ? t('읽는 중…', 'Loading…', '読込中…', '正在加载…')
            : t('새로 고침', 'Refresh', '更新', '刷新')
        }}
      </button>
      <button
        type="button"
        class="pv-btn"
        :disabled="!rows.length"
        data-test="csv"
        @click="exportCsv"
      >
        {{ t('CSV 내보내기', 'Export CSV', 'CSV出力', '导出CSV') }}
      </button>
    </header>

    <div class="hs-filters">
      <label
        >{{ t('상태', 'Status', '状態', '状态') }}
        <select v-model="filter.group" data-test="f-group">
          <option value="">{{ t('전체', 'All', 'すべて', '全部') }}</option>
          <option value="open">{{ t('진행 중', 'In progress', '進行中', '进行中') }}</option>
          <option value="done">{{ t('끝남', 'Finished', '完了', '已完成') }}</option>
          <option value="blocked">{{ t('막힘', 'Blocked', 'ブロック', '阻塞') }}</option>
        </select>
      </label>
      <label
        >{{ t('종류', 'Type', '種類', '类型') }}
        <select v-model="filter.type" data-test="f-type">
          <option value="">{{ t('전체', 'All', 'すべて', '全部') }}</option>
          <option v-for="type in types" :key="type" :value="type">{{ taskType(type) }}</option>
        </select>
      </label>
      <label
        >{{ t('찾기', 'Search', '検索', '搜索') }}
        <input
          v-model="filter.text"
          type="search"
          :placeholder="
            t(
              'task, 차체 번호, AGV, 스테이션',
              'task, body number, AGV, station',
              'task、車体番号、AGV、ステーション',
              '任务、车身编号、AGV、站点',
            )
          "
          data-test="f-text"
      /></label>
    </div>
    <p class="hs-scope">
      {{
        t(
          '진행 중인 작업 전부와 끝난 지 30분 안의 작업입니다. 그보다 오래된 기록은 서버 이력 API가 생기면 보입니다.',
          'Shows all active tasks and tasks completed within 30 minutes. Older records will appear when the server history API is available.',
          '進行中の全作業と完了後30分以内の作業を表示します。それ以前の履歴はサーバー履歴APIの準備後に表示されます。',
          '显示所有进行中的任务及完成后30分钟内的任务。更早记录将在服务器历史API就绪后显示。',
        )
      }}
    </p>
    <p v-if="error" class="hs-err" role="alert" data-test="error">{{ error }}</p>

    <div class="hs-tbl">
      <table>
        <thead>
          <tr>
            <th>task</th>
            <th>{{ t('종류', 'Type', '種類', '类型') }}</th>
            <th>{{ t('차체', 'Body', '車体', '车身') }}</th>
            <th>{{ t('상태', 'Status', '状態', '状态') }}</th>
            <th>{{ t('출발 → 도착', 'From → To', '出発 → 到着', '出发 → 到达') }}</th>
            <th>AGV</th>
            <th>{{ t('배정', 'Assignment', '割当', '分配') }}</th>
            <th>{{ t('갱신', 'Updated', '更新', '更新') }}</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="t in rows" :key="t.taskId" data-test="task-row">
            <td class="mono">
              <b>{{ t.taskId }}</b>
            </td>
            <td>
              {{ taskType(t.type) }}
              <span v-if="t.leg" class="hs-muted">{{ legLabel(t.leg) }}</span>
            </td>
            <td class="mono">{{ t.bodyNo ?? '—' }}</td>
            <td :class="{ 'hs-bad': t.status === 'BLOCKED' || t.status === 'FAILED' }">
              {{ taskStatus(t.status) }}
              <div v-if="t.blockCause" class="hs-muted" data-test="task-block">
                {{ t.blockCause }}
              </div>
            </td>
            <td class="mono">{{ t.fromStation || '—' }} → {{ t.toStation || '—' }}</td>
            <td class="mono">{{ t.agvId ?? '—' }}</td>
            <td data-test="task-assign">{{ assignment(t) || '—' }}</td>
            <td class="mono">{{ mdhms(t.updatedAt) }}</td>
          </tr>
          <tr v-if="!rows.length">
            <td colspan="8" class="empty">
              {{
                loading
                  ? t('불러오는 중', 'Loading', '読込中', '正在加载')
                  : list.length
                    ? t(
                        '조건에 맞는 작업이 없습니다.',
                        'No tasks match the filters.',
                        '条件に一致する作業はありません。',
                        '没有符合条件的任务。',
                      )
                    : t(
                        '운송 작업이 없습니다.',
                        'No transport tasks.',
                        '搬送作業はありません。',
                        '没有运输任务。',
                      )
              }}
            </td>
          </tr>
        </tbody>
      </table>
    </div>
  </section>
</template>
