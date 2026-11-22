<script setup>
// 여유시간 분석 (/margins, T3-107). GET /api/line-margins(5초 1행, 기간 24시간 이하, docs/api/line-margins.md) 한 번으로
// 요약 → 기간 설정 → 큰 그래프 → 원인 비율 → 구간 표를 그린다. 기준은 5초 샘플 하나(domain/marginAnalysis.js).
// 기간을 바꾸거나 적용을 누를 때만 묻는다(자동 갱신 없음, §8 갱신 빈도 제한)
import { computed, onMounted, ref } from 'vue'
import { fetchLineMargins } from '@/api/lineMargins'
import { useControlLocale } from '@/domain/controlLocale'
import { uiText } from '@/components/control/displayText'
import { mdhm } from '@/components/control/format'
import { parseKstInput, toKstInput } from '@/domain/report'
import {
  causeShares,
  checkRange,
  findGaps,
  findStopRiskIntervals,
  summarizeMargins,
} from '@/domain/marginAnalysis'
import MarginChart from '@/components/margins/MarginChart.vue'
import CauseShareBar from '@/components/margins/CauseShareBar.vue'
import IntervalTable from '@/components/margins/IntervalTable.vue'
import { causeText, circled, durText, hms, secText } from '@/components/margins/marginText'

const props = defineProps({
  clock: { type: Function, default: () => Date.now() }, // 시험에서 시각 고정용
})
const { t } = useControlLocale()

const H = 3600_000
const PRESETS = [
  { id: '1h', ms: H, label: () => t('1시간', '1 h', '1時間', '1小时', '1 giờ') },
  { id: '8h', ms: 8 * H, label: () => t('8시간', '8 h', '8時間', '8小时', '8 giờ') },
  { id: '24h', ms: 24 * H, label: () => t('24시간', '24 h', '24時間', '24小时', '24 giờ') },
]

const preset = ref('1h')
const fromInput = ref('')
const toInput = ref('')
const range = ref({ fromMs: 0, toMs: H })
const items = ref([])
const rangeError = ref('')
const loadError = ref('')
const loaded = ref(false)
const highlightNo = ref(null)
const chartBox = ref(null)
let seq = 0 // 늦게 온 앞 요청 응답은 버린다

const RANGE_REASON = {
  EMPTY: () =>
    t(
      '시작과 끝을 입력하세요.',
      'Enter a start and an end.',
      '開始と終了を入力してください。',
      '请输入开始和结束时间。',
      'Hãy nhập thời điểm bắt đầu và kết thúc.',
    ),
  ORDER: () =>
    t(
      '시작이 끝보다 앞이어야 합니다.',
      'The start must be before the end.',
      '開始は終了より前にしてください。',
      '开始时间必须早于结束时间。',
      'Thời điểm bắt đầu phải trước kết thúc.',
    ),
  TOO_LONG: () =>
    t(
      '기간은 최대 24시간입니다.',
      'The period can be at most 24 hours.',
      '期間は最大24時間です。',
      '时间范围最多 24 小时。',
      'Khoảng thời gian tối đa 24 giờ.',
    ),
}

async function load(fromMs, toMs) {
  const check = checkRange(fromMs, toMs)
  if (!check.ok) {
    rangeError.value = RANGE_REASON[check.reason]()
    return // 잘못된 기간은 서버에 묻지 않는다
  }
  rangeError.value = ''
  const mine = ++seq
  try {
    const rows = await fetchLineMargins(fromMs, toMs)
    if (mine !== seq) return
    items.value = rows
    range.value = { fromMs, toMs }
    highlightNo.value = null
    loadError.value = ''
  } catch (e) {
    if (mine !== seq) return
    loadError.value = e?.message || uiText('알 수 없는 오류')
  } finally {
    if (mine === seq) loaded.value = true
  }
}

function choosePreset(p) {
  preset.value = p.id
  const toMs = props.clock()
  const fromMs = toMs - p.ms
  fromInput.value = toKstInput(fromMs)
  toInput.value = toKstInput(toMs)
  load(fromMs, toMs)
}

function applyInputs() {
  preset.value = null
  load(parseKstInput(fromInput.value), parseKstInput(toInput.value))
}

onMounted(() => choosePreset(PRESETS[0]))

// 같은 구간 목록을 요약·그래프·비율·표가 함께 쓴다
const intervals = computed(() => findStopRiskIntervals(items.value))
const gaps = computed(() => findGaps(items.value, range.value))
const shares = computed(() => causeShares(intervals.value))
const summary = computed(() => summarizeMargins(items.value, intervals.value, range.value))

const spanText = computed(() => {
  const p = PRESETS.find((x) => x.id === preset.value)
  return p ? p.label() : durText((range.value.toMs - range.value.fromMs) / 1000)
})
// 그래프 제목의 기간: 같은 날이면 시:분, 날이 바뀌면 월-일 시:분
const rangeText = computed(() => {
  const { fromMs, toMs } = range.value
  const sameDay = mdhm(fromMs).slice(0, 5) === mdhm(toMs).slice(0, 5)
  const f = (ms) => (sameDay ? hms(ms).slice(0, 5) : mdhm(ms))
  return `${f(fromMs)} ~ ${f(toMs)}`
})
const totalPct = computed(() => (summary.value.totalRatio * 100).toFixed(1))

function selectInterval(no) {
  highlightNo.value = no
  chartBox.value?.scrollIntoView?.({ behavior: 'smooth', block: 'center' })
}
</script>

<template>
  <div class="mg">
    <div class="mg-main">
      <div class="mg-head">
        <div>
          <h1>
            {{
              t(
                '여유시간 분석',
                'Margin analysis',
                '余裕時間分析',
                '余量分析',
                'Phân tích biên thời gian',
              )
            }}
          </h1>
          <p class="mg-sub">
            {{
              t(
                'BF 여유시간 = BF가 차는 시간 − BF를 비우는 시간 · 0초 아래로 떨어진 구간을 정지 위험으로 셉니다',
                'BF margin = time until BF is full − time to clear BF · periods below 0 s count as stop risk',
                'BF余裕時間 = BFが満杯になる時間 − BFを空ける時間 · 0秒を下回った区間を停止リスクとして数えます',
                'BF 余量 = BF 填满时间 − BF 清空时间 · 低于 0 秒的区间计为停线风险',
                'Biên BF = thời gian BF đầy − thời gian làm trống BF · khoảng dưới 0 giây được tính là nguy cơ dừng',
              )
            }}
          </p>
        </div>
        <form
          class="mg-range"
          :aria-label="t('기간 설정', 'Period', '期間設定', '时间范围', 'Khoảng thời gian')"
          @submit.prevent
        >
          <div
            class="seg"
            role="group"
            :aria-label="t('빠른 기간', 'Quick period', 'クイック期間', '快速选择', 'Chọn nhanh')"
          >
            <button
              v-for="p in PRESETS"
              :key="p.id"
              type="button"
              :data-test="`preset-${p.id}`"
              :aria-pressed="preset === p.id ? 'true' : 'false'"
              @click="choosePreset(p)"
            >
              {{ p.label() }}
            </button>
          </div>
          <label>
            {{ t('시작', 'From', '開始', '开始', 'Từ') }}
            <input v-model="fromInput" type="datetime-local" data-test="range-from" />
          </label>
          <label>
            {{ t('끝', 'To', '終了', '结束', 'Đến') }}
            <input v-model="toInput" type="datetime-local" data-test="range-to" />
          </label>
          <!-- 입력칸에서 Enter 를 눌러도 이 버튼 클릭으로 들어온다 -->
          <button type="submit" class="apply" data-test="range-apply" @click.prevent="applyInputs">
            {{ t('적용', 'Apply', '適用', '应用', 'Áp dụng') }}
          </button>
          <span class="mg-faint">{{
            t('최대 24시간', 'Max 24 h', '最大24時間', '最多 24 小时', 'Tối đa 24 giờ')
          }}</span>
        </form>
      </div>
      <p v-if="rangeError" class="mg-msg is-critical" role="alert" data-test="range-error">
        {{ rangeError }}
      </p>
      <p v-if="loadError" class="mg-msg is-critical" role="alert" data-test="load-error">
        {{ uiText('불러오지 못함') }}: {{ loadError }}
      </p>

      <!-- 요약 카드 4개 -->
      <section class="mg-cards" :aria-label="t('요약', 'Summary', '概要', '摘要', 'Tóm tắt')">
        <div class="card is-risk" data-test="sum-count">
          <div class="card-label">
            {{ t('정지 위험', 'Stop risk', '停止リスク', '停线风险', 'Nguy cơ dừng') }}
          </div>
          <div class="card-big num">
            {{ summary.count
            }}<span class="card-unit"> {{ t('회', 'times', '回', '次', 'lần') }}</span>
          </div>
          <div class="card-foot">
            {{
              t(
                '그래프의 빨간 동그라미 수',
                'Red circles on the chart',
                'グラフの赤い丸の数',
                '图中红圈数',
                'Số vòng đỏ trên biểu đồ',
              )
            }}
          </div>
        </div>
        <div class="card" data-test="sum-top">
          <div class="card-label">
            {{
              t(
                '가장 많은 결정 원인',
                'Most frequent cause',
                '最も多い決定原因',
                '最常见决定原因',
                'Nguyên nhân nhiều nhất',
              )
            }}
          </div>
          <template v-if="summary.topCause">
            <div class="card-name">{{ causeText(summary.topCause.cause) }}</div>
            <div class="card-foot">
              <strong>{{ Math.round(summary.topCause.ratio * 100) }}%</strong> ·
              {{
                t(
                  `${summary.count}회 중 ${summary.topCause.count}회`,
                  `${summary.topCause.count} of ${summary.count}`,
                  `${summary.count}回中${summary.topCause.count}回`,
                  `${summary.count} 次中 ${summary.topCause.count} 次`,
                  `${summary.topCause.count}/${summary.count} lần`,
                )
              }}
            </div>
          </template>
          <div v-else class="card-name">
            {{
              t(
                '정지 위험 없음',
                'No stop risk',
                '停止リスクなし',
                '无停线风险',
                'Không có nguy cơ dừng',
              )
            }}
          </div>
        </div>
        <div class="card" data-test="sum-lowest">
          <div class="card-label">
            {{
              t(
                '가장 낮았던 여유',
                'Lowest margin',
                '最も低かった余裕',
                '最低余量',
                'Biên thấp nhất',
              )
            }}
          </div>
          <template v-if="summary.lowest">
            <div
              class="card-mid num"
              :class="{ 'is-neg': summary.lowest.cannotClear || summary.lowest.marginS < 0 }"
            >
              {{
                summary.lowest.cannotClear ? uiText('비움 불가') : secText(summary.lowest.marginS)
              }}
            </div>
            <div class="card-foot">
              {{ hms(summary.lowest.at)
              }}<template v-if="summary.lowest.intervalNo">
                · {{ t('정지 위험', 'Stop risk', '停止リスク', '停线风险', 'Nguy cơ dừng') }}
                {{ circled(summary.lowest.intervalNo) }}</template
              >
            </div>
          </template>
          <div v-else class="card-mid">{{ uiText('기록 없음') }}</div>
        </div>
        <div class="card" data-test="sum-total">
          <div class="card-label">
            {{
              t(
                '정지 위험 누적 시간',
                'Total stop-risk time',
                '停止リスク累積時間',
                '停线风险累计时间',
                'Tổng thời gian nguy cơ dừng',
              )
            }}
          </div>
          <div class="card-mid num">{{ durText(summary.totalS) }}</div>
          <div class="card-foot">
            {{
              t(
                `${spanText} 중 ${totalPct}%`,
                `${totalPct}% of ${spanText}`,
                `${spanText}中 ${totalPct}%`,
                `${spanText}中 ${totalPct}%`,
                `${totalPct}% trong ${spanText}`,
              )
            }}
          </div>
        </div>
      </section>

      <!-- 그래프 -->
      <section
        ref="chartBox"
        class="panel"
        :aria-label="
          t('여유시간 그래프', 'Margin chart', '余裕時間グラフ', '余量图', 'Biểu đồ biên')
        "
      >
        <div class="panel-head">
          <h2>
            {{ t('BF 여유시간', 'BF margin', 'BF余裕時間', 'BF 余量', 'Biên BF') }} ·
            {{ rangeText }}
          </h2>
          <div class="legend">
            <span
              ><svg width="22" height="8" aria-hidden="true">
                <line class="lg-warn" x1="0" y1="4" x2="22" y2="4" />
              </svg>
              {{
                t('주의 124초', 'Caution 124 s', '注意 124秒', '注意 124 秒', 'Chú ý 124 giây')
              }}</span
            >
            <span
              ><svg width="22" height="8" aria-hidden="true">
                <line class="lg-crit" x1="0" y1="4" x2="22" y2="4" />
              </svg>
              {{
                t(
                  '정지 위험 0초',
                  'Stop risk 0 s',
                  '停止リスク 0秒',
                  '停线风险 0 秒',
                  'Nguy cơ dừng 0 giây',
                )
              }}</span
            >
            <span
              ><svg width="12" height="12" aria-hidden="true">
                <circle class="lg-dot" cx="6" cy="6" r="5" />
              </svg>
              {{
                t(
                  '정지 위험 구간(가장 낮은 지점)',
                  'Stop-risk period (lowest point)',
                  '停止リスク区間（最低点）',
                  '停线风险区间（最低点）',
                  'Khoảng nguy cơ dừng (điểm thấp nhất)',
                )
              }}</span
            >
            <span
              ><i class="sw st-CANNOT_CLEAR" aria-hidden="true"></i>{{ uiText('비움 불가') }}</span
            >
            <span><i class="sw st-UNKNOWN" aria-hidden="true"></i>{{ uiText('판단 불가') }}</span>
            <span
              ><i class="sw st-NO_RISK" aria-hidden="true"></i>{{ uiText('만차 위험 없음') }}</span
            >
          </div>
        </div>
        <p
          v-if="loaded && !items.length && !loadError"
          class="mg-msg mg-faint"
          data-test="chart-empty"
        >
          {{ uiText('기록 없음') }}
        </p>
        <MarginChart
          v-else-if="items.length"
          :items="items"
          :intervals="intervals"
          :gaps="gaps"
          :from-ms="range.fromMs"
          :to-ms="range.toMs"
          :highlight-no="highlightNo"
        />
      </section>

      <div class="mg-two">
        <CauseShareBar :shares="shares" />
        <IntervalTable :intervals="intervals" :active-no="highlightNo" @select="selectInterval" />
      </div>

      <p class="mg-def">
        ※
        {{
          t(
            '정지 위험 구간 = 5초 기록 중 여유 < 0 또는 비움 불가가 이어진 구간(기록 없는 칸에서 끊음) · 결정 원인 = 그 구간에서 가장 낮은 지점의 원인(비움 불가면 첫 비움 불가 기록의 원인) · 5초 기록 기준이라 경보 수와 다를 수 있음',
            'Stop-risk period = consecutive 5 s records with margin < 0 or cannot clear (split at missing records) · Deciding cause = cause at the lowest point (first cannot-clear record if any) · Counted from 5 s records, so it can differ from the alert count',
            '停止リスク区間 = 5秒記録で余裕 < 0 または解消不可が続いた区間（記録のない枠で区切る） · 決定原因 = 区間内の最低点の原因（解消不可なら最初の解消不可記録の原因） · 5秒記録基準のためアラート数と異なる場合あり',
            '停线风险区间 = 5 秒记录中余量 < 0 或无法清空连续出现的区间（无记录处断开） · 决定原因 = 区间最低点的原因（若无法清空则取第一条无法清空记录的原因） · 按 5 秒记录统计，可能与警报数不同',
            'Khoảng nguy cơ dừng = các bản ghi 5 giây liên tiếp có biên < 0 hoặc không thể làm trống (ngắt khi thiếu bản ghi) · Nguyên nhân quyết định = nguyên nhân tại điểm thấp nhất (nếu không thể làm trống thì lấy bản ghi đầu tiên) · Tính theo bản ghi 5 giây nên có thể khác số cảnh báo',
          )
        }}
      </p>
    </div>
  </div>
</template>

<style scoped>
.mg {
  min-height: 100%;
  background: var(--surface-2);
}
.mg-main {
  max-width: 1360px;
  margin: 0 auto;
  padding: 24px 24px 40px;
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.mg-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}
h1 {
  margin: 0;
  font-size: 22px;
}
.mg-sub {
  margin: 6px 0 0;
  font-size: var(--fs-md);
  color: var(--text-2);
}
.mg-range {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.seg {
  display: flex;
  border: 1px solid var(--line-strong);
  border-radius: var(--radius);
  overflow: hidden;
}
.seg button {
  height: 36px;
  padding: 0 14px;
  border: 0;
  background: var(--surface);
  font-size: var(--fs-md);
  cursor: pointer;
}
.seg button + button {
  border-left: 1px solid var(--line-strong);
}
.seg button[aria-pressed='true'] {
  background: var(--text);
  color: var(--text-inverse);
  font-weight: 700;
}
.mg-range label {
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.mg-range input {
  height: 34px;
  border: 1px solid var(--line-strong);
  border-radius: var(--radius);
  padding: 0 8px;
  font: inherit;
  font-size: var(--fs-md);
  color: var(--text);
}
.apply {
  height: 36px;
  padding: 0 16px;
  border: 1px solid var(--text);
  border-radius: var(--radius);
  background: var(--surface);
  font-weight: 700;
  cursor: pointer;
}
.mg-faint {
  font-size: var(--fs-sm);
  color: var(--text-3);
}
.mg-msg {
  margin: 0;
  font-size: var(--fs-md);
}
.mg-msg.is-critical {
  color: var(--critical);
  font-weight: 700;
}
.mg-cards {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(240px, 1fr));
  gap: 12px;
}
.card {
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius);
  padding: 16px 18px;
}
.card.is-risk {
  background: var(--critical-bg);
  border-color: var(--critical);
}
.card-label {
  font-size: var(--fs-md);
  font-weight: 700;
  color: var(--text-2);
}
.card.is-risk .card-label {
  color: var(--text);
}
.card-big {
  font-size: 40px;
  font-weight: 700;
  line-height: 1.2;
  color: var(--critical);
}
.card-unit {
  font-size: 18px;
}
.card-name {
  font-size: var(--fs-num);
  font-weight: 700;
  line-height: 1.4;
}
.card-mid {
  font-size: 30px;
  font-weight: 700;
  line-height: 1.35;
}
.card-mid.is-neg {
  color: var(--critical);
}
.card-foot {
  font-size: var(--fs-md);
  color: var(--text-2);
}
.card.is-risk .card-foot {
  color: var(--text);
}
.card-foot strong {
  color: var(--text);
}
.panel {
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius);
  padding: 16px 18px;
}
.panel-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 8px;
}
h2 {
  margin: 0;
  font-size: var(--fs-lg);
}
.legend {
  display: flex;
  gap: 16px;
  flex-wrap: wrap;
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.legend span {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}
.lg-warn,
.lg-crit {
  stroke-width: 2;
  stroke-dasharray: 5 3;
}
.lg-warn {
  stroke: var(--warning);
}
.lg-crit {
  stroke: var(--critical);
}
.lg-dot {
  fill: none;
  stroke: var(--critical);
  stroke-width: 2;
}
.sw {
  display: inline-block;
  width: 14px;
  height: 10px;
}
.sw.st-CANNOT_CLEAR {
  background: var(--critical-bg);
}
.sw.st-UNKNOWN {
  background: var(--unknown);
  opacity: 0.25;
}
.sw.st-NO_RISK {
  background: var(--surface-3);
}
.mg-two {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(420px, 100%), 1fr));
  gap: 16px;
}
.mg-def {
  margin: 0;
  font-size: var(--fs-sm);
  color: var(--text-2);
}
</style>
