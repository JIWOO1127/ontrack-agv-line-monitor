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
import { filterAlerts, resolveSec, resolveSummary, sortAlerts } from '@/domain/history'
import { alertCsv, csvName } from '@/domain/historyExport'
import { downloadText } from '@/components/plans/planTemplate'
import { useControlLocale } from '@/domain/controlLocale'
import { localizeAlertNote } from '@/components/control/displayText'

const { t } = useControlLocale()
const levelLabel = (level) =>
  ({
    INFO: t('알림', 'Info', '情報', '信息'),
    WARNING: t('주의', 'Warning', '警告', '警告'),
    CRITICAL: t('위험', 'Critical', '重大', '严重'),
  })[level] || label(LEVEL_LABEL, level)
const stateLabel = (state) =>
  ({
    OPEN: t('미확인', 'Open', '未確認', '未确认'),
    ACKED: t('확인함', 'Acknowledged', '確認済み', '已确认'),
    CLEARED: t('해제', 'Cleared', '解除', '已解除'),
  })[state] || label(ALERT_STATE_LABEL, state)
const kindLabel = (kind) =>
  ({
    LINE_BLOCKED: t('라인 막힘', 'Line blocked', 'ライン詰まり', '产线阻塞'),
    EQUIP_FAULT: t('설비 고장', 'Equipment fault', '設備故障', '设备故障'),
    INV_TRIP: t('인버터 트립', 'Inverter trip', 'インバータートリップ', '变频器跳闸'),
    COMM_LOST: t('통신 끊김', 'Communication lost', '通信切断', '通信中断'),
    LINE_STOP_RISK: t('라인 정지 위험', 'Line-stop risk', 'ライン停止リスク', '产线停线风险'),
    INSPECTION_IDLE: t('검사 대기 위험', 'Inspection idle risk', '検査待機リスク', '检测等待风险'),
  })[kind] || label(ALERT_KIND_LABEL, kind)
const durationText = (seconds) => {
  if (typeof seconds !== 'number' || !Number.isFinite(seconds)) return '—'
  const value = Math.floor(seconds)
  const pad = (number) => String(number).padStart(2, '0')
  if (value < 60) return `${value}${t('초', ' s', '秒', '秒')}`
  if (value < 3600)
    return `${Math.floor(value / 60)}${t('분 ', ' min ', '分 ', '分')}${pad(value % 60)}${t('초', ' s', '秒', '秒')}`
  return `${Math.floor(value / 3600)}${t('시간 ', ' h ', '時間 ', '小时')}${pad(Math.floor((value % 3600) / 60))}${t('분', ' min', '分', '分')}`
}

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
    error.value = `${t('경보 이력을 불러오지 못했습니다', 'Could not load alert history', 'アラート履歴を読み込めませんでした', '无法加载警报历史')}: ${e?.message || t('알 수 없는 오류', 'Unknown error', '不明なエラー', '未知错误')}`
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
  if (a.marginSec != null) return `${a.marginSec}${t('초', ' s', '秒', '秒')}`
  if (a.marginState === 'CANNOT_CLEAR')
    return t('BF를 비울 수 없음', 'Cannot clear BF', 'BFを空にできません', '无法清空BF')
  if (a.marginState === 'NO_RISK') return t('찰 일 없음', 'No risk', 'リスクなし', '无风险')
  if (a.marginState === 'UNKNOWN')
    return t('관리자 확인 필요', 'Admin check needed', '管理者の確認が必要', '需管理员确认')
  return '—'
}
function toggle(id) {
  selectedId.value = selectedId.value === id ? null : id
}
</script>

<template>
  <div class="hs-split">
    <section
      class="pv-card"
      :aria-label="
        t(
          '경보·권고 이력',
          'Alert and recommendation history',
          'アラート・推奨履歴',
          '警报与建议历史',
        )
      "
    >
      <header class="pv-card-head">
        <h2>{{ t('경보·권고', 'Alerts and recommendations', 'アラート・推奨', '警报与建议') }}</h2>
        <span class="sub"
          ><span class="mono">{{ rows.length }}</span
          >{{ t('건', ' total', '件', '条') }} · {{ t('해제', 'Cleared', '解除', '已解除') }}
          <span class="mono">{{ summary.count }}</span
          >{{ t('건', ' total', '件', '条') }} ·
          {{ t('평균 해소', 'Average resolution', '平均解消', '平均解决') }}
          <span class="mono" data-test="avg-resolve">{{ durationText(summary.avgSec) }}</span> ·
          {{ t('최대', 'Maximum', '最大', '最大') }}
          <span class="mono">{{ durationText(summary.maxSec) }}</span></span
        >
        <span v-if="loadedAt" class="sub mono"
          >{{ hms(loadedAt) }} {{ t('기준', 'as of', '時点', '截至') }}</span
        >
      </header>

      <div class="hs-filters">
        <label
          >{{ t('상태', 'Status', '状態', '状态') }}
          <select v-model="filter.state" data-test="f-state">
            <option value="">{{ t('전체', 'All', 'すべて', '全部') }}</option>
            <option v-for="(_text, k) in ALERT_STATE_LABEL" :key="k" :value="k">
              {{ stateLabel(k) }}
            </option>
          </select>
        </label>
        <label
          >{{ t('종류', 'Type', '種類', '类型') }}
          <select v-model="filter.kind" data-test="f-kind">
            <option value="">{{ t('전체', 'All', 'すべて', '全部') }}</option>
            <option v-for="k in kinds" :key="k" :value="k">{{ kindLabel(k) }}</option>
          </select>
        </label>
        <label
          >{{ t('대상', 'Target', '対象', '对象') }}
          <input v-model="filter.text" type="search" placeholder="BF, Q-CV1, AGV-B01"
        /></label>
        <button
          type="button"
          class="pv-btn pv-right"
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
      </div>
      <p class="hs-scope">
        {{
          t(
            '열린 경보 전부와 최근 해제된 50건 안에서 찾습니다. 기간 조회는 준비 중입니다.',
            'Searches all open alerts and the 50 most recently cleared alerts. Date-range search is being prepared.',
            'すべての未解決アラートと直近50件の解除済みアラートを検索します。期間検索は準備中です。',
            '在全部未关闭警报和最近50条已解除警报中搜索。时间范围查询正在准备中。',
          )
        }}
      </p>
      <p v-if="error" class="hs-err" role="alert" data-test="error">{{ error }}</p>

      <div class="hs-tbl">
        <table>
          <thead>
            <tr>
              <th>{{ t('단계', 'Level', 'レベル', '级别') }}</th>
              <th>{{ t('종류', 'Type', '種類', '类型') }}</th>
              <th>{{ t('대상', 'Target', '対象', '对象') }}</th>
              <th>{{ t('상태', 'Status', '状態', '状态') }}</th>
              <th>{{ t('발생', 'Opened', '発生', '发生') }}</th>
              <th>{{ t('확인', 'Acknowledged', '確認', '确认') }}</th>
              <th>{{ t('해제', 'Cleared', '解除', '解除') }}</th>
              <th>{{ t('해소 시간', 'Resolution time', '解消時間', '解决时间') }}</th>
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
                <span class="hs-level" :class="levelClass(a.level)">{{ levelLabel(a.level) }}</span>
              </td>
              <td>{{ kindLabel(a.kind) }}</td>
              <td class="mono">{{ a.target ?? '—' }}</td>
              <td :class="{ 'hs-bad': a.state === 'OPEN' }">
                {{ stateLabel(a.state) }}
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
                <template v-if="a.state === 'CLEARED'">{{ durationText(resolveSec(a)) }}</template>
                <span v-else class="hs-muted">{{
                  t('진행 중', 'In progress', '進行中', '进行中')
                }}</span>
              </td>
            </tr>
            <tr v-if="!rows.length">
              <td colspan="8" class="empty">
                {{
                  loading
                    ? t('불러오는 중', 'Loading', '読込中', '正在加载')
                    : list.length
                      ? t(
                          '조건에 맞는 경보가 없습니다.',
                          'No alerts match the filters.',
                          '条件に一致するアラートはありません。',
                          '没有符合条件的警报。',
                        )
                      : t(
                          '경보 기록이 없습니다.',
                          'No alert history.',
                          'アラート履歴はありません。',
                          '没有警报记录。',
                        )
                }}
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <div v-if="selected" class="hs-detail">
      <aside
        class="ov-panel hs-panel"
        :aria-label="t('경보 상세', 'Alert details', 'アラート詳細', '警报详情')"
        data-test="alert-detail"
      >
        <header class="pv-card-head">
          <h2>{{ kindLabel(selected.kind) }}</h2>
          <button
            type="button"
            class="pv-btn small pv-right"
            :aria-label="t('상세 닫기', 'Close details', '詳細を閉じる', '关闭详情')"
            @click="selectedId = null"
          >
            {{ t('닫기', 'Close', '閉じる', '关闭') }}
          </button>
        </header>
        <dl>
          <dt>{{ t('번호', 'Number', '番号', '编号') }}</dt>
          <dd class="mono">{{ selected.id }}</dd>
          <dt>{{ t('대상', 'Target', '対象', '对象') }}</dt>
          <dd class="mono">{{ selected.target ?? '—' }}</dd>
          <dt>{{ t('단계', 'Level', 'レベル', '级别') }}</dt>
          <dd>{{ levelLabel(selected.level) }}</dd>
          <dt>{{ t('상태', 'Status', '状態', '状态') }}</dt>
          <dd>{{ stateLabel(selected.state) }}</dd>
          <dt>{{ t('발생', 'Opened', '発生', '发生') }}</dt>
          <dd class="mono">{{ mdhms(selected.openedAt) }}</dd>
          <dt>{{ t('마지막 변경', 'Last updated', '最終変更', '最后更新') }}</dt>
          <dd class="mono">{{ mdhms(selected.updatedAt) }}</dd>
          <dt>{{ t('확인', 'Acknowledged', '確認', '确认') }}</dt>
          <dd>
            <span class="mono">{{ mdhms(selected.ackedAt) }}</span>
            {{ selected.ackedBy ?? '' }}
          </dd>
          <dt>{{ t('해제', 'Cleared', '解除', '解除') }}</dt>
          <dd class="mono">{{ mdhms(selected.clearedAt) }}</dd>
          <dt>{{ t('해소 시간', 'Resolution time', '解消時間', '解决时间') }}</dt>
          <dd class="mono">{{ durationText(resolveSec(selected)) }}</dd>
          <template v-if="isRecommendation(selected)">
            <dt>{{ t('여유', 'Margin', '余裕', '余量') }}</dt>
            <dd class="mono">{{ marginText(selected) }}</dd>
          </template>
        </dl>
        <template v-if="selected.causes.length">
          <h3>{{ t('원인', 'Cause', '原因', '原因') }}</h3>
          <ul>
            <li v-for="(c, i) in selected.causes" :key="i">
              {{
                localizeAlertNote(c, selected.causeNoteCodes?.[i], selected.causeNoteParams?.[i])
              }}
            </li>
          </ul>
        </template>
        <template v-if="selected.suggestions.length">
          <h3>{{ t('할 일', 'To do', 'やること', '待办') }}</h3>
          <ul>
            <li v-for="(c, i) in selected.suggestions" :key="i">
              {{
                localizeAlertNote(c, selected.actionNoteCodes?.[i], selected.actionNoteParams?.[i])
              }}
            </li>
          </ul>
        </template>
      </aside>
    </div>
  </div>
</template>
