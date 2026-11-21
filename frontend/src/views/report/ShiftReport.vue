<script setup>
// 교대 인수인계 본문: 요약 → 라인 현황 → 열린 경보·AGV 배터리 → 키트 재고·설비 상태 → 메모·인수 확인
// (계산은 domain/reports/shift.js, 모두 지금 값). 메모·인수 확인은 서버에 저장하지 않고 내려받는 문서·PDF에만 들어간다(extra).
import { computed, ref, watch } from 'vue'
import { OPEN_BAR_MAX_MIN } from '@/domain/reports/shift'
import ChartFrame from '@/components/report/ChartFrame.vue'
import MeterList from '@/components/report/MeterList.vue'
import KpiTiles from './KpiTiles.vue'

const props = defineProps({
  report: { type: Object, required: true },
  extra: { type: Object, default: null }, // {author, memo, checks, checklist} (틀이 문서·PDF에 넣는다)
})
const emit = defineEmits(['update:extra'])

const r = computed(() => props.report)
const s = computed(() => r.value.sections)
const v = (x, unit = '') => (x == null ? '-' : `${x}${unit}`)
const bad = (sec) => (sec.status === 'error' ? '조회 실패' : null)

const tiles = computed(() => {
  const k = r.value.kpi
  const { alerts: al, equipment: eq, kits } = s.value
  return [
    {
      key: 'done',
      label: '이번 교대 완료',
      value: k.doneThisShift == null ? '조회 실패' : `${k.doneThisShift}대`,
      sub: r.value.period.label,
    },
    {
      key: 'wip',
      label: '지금 라인 안 차량',
      value: bad(s.value.line) ?? `${k.wip}대`,
      sub: '아래 라인 그림의 합계',
    },
    {
      key: 'alerts',
      label: '열린 경보',
      value: bad(al) ?? `${al.count}건`,
      sub:
        al.status === 'error'
          ? ''
          : `위험 ${al.critical} · 주의 ${al.warning} · 확인 안 한 것 ${al.unacked}`,
      warn: al.status === 'ok' && al.critical > 0,
    },
    {
      key: 'down',
      label: '고장·정지 합계',
      value: bad(eq) ?? `${eq.downTotalMin}분`,
      sub: eq.status === 'error' ? '' : `설비 ${eq.downEquip}대, ${eq.downCount}회 (진행 중 포함)`,
    },
    {
      key: 'kit',
      label: '키트 부족 임박',
      value: bad(kits) ?? `${kits.soonCount}건`,
      sub:
        kits.status === 'error'
          ? ''
          : kits.rows
              .filter((x) => x.soon)
              .map((x) => x.label)
              .join(', ') || '없음',
      warn: kits.status === 'ok' && kits.soonCount > 0,
    },
  ]
})

// 라인 현황
const lineTable = computed(() => ({
  head: ['묶음', '구역', '차량(대)', '상태'],
  rows: (s.value.line.groups || []).flatMap((g) =>
    g.cells.map((c) => [g.label, c.id, c.count, c.text]),
  ),
  num: [2],
}))
const lineAria = computed(() => {
  const l = s.value.line
  const faults = l.faultZones?.length ? ` ${l.faultZones.join(', ')} 고장.` : ''
  return `공정별 현재 차량 수. 총 ${l.total}대.${faults}`
})

// 열린 경보
const barW = (min) => `${(Math.min(min ?? 0, OPEN_BAR_MAX_MIN) / OPEN_BAR_MAX_MIN) * 100}%`

// AGV 배터리
const agvRows = computed(() =>
  (s.value.agvs.rows || []).map((g) => ({
    label: g.agvId,
    value: g.pct ?? 0,
    valueText: g.pct == null ? '-' : `${g.pct}%`,
    mark: g.lowPct,
    markTitle: g.lowPct == null ? '' : `부족 기준 ${g.lowPct}%`,
    chip: g.status,
    tone: g.below ? 'bad' : 'ok',
    title: `${g.agvId} 배터리 ${g.pct ?? '-'}% · ${g.status}${g.lowPct == null ? '' : ` · 부족 기준 ${g.lowPct}%`}`,
  })),
)
const agvTable = computed(() => ({
  head: ['AGV', '배터리(%)', '부족 기준(%)', '상태'],
  rows: (s.value.agvs.rows || []).map((g) => [g.agvId, g.pct, g.lowPct, g.status]),
  num: [1, 2],
}))

// 키트 재고
const kitMax = computed(() =>
  Math.max(1, ...(s.value.kits.rows || []).flatMap((k) => [k.qty ?? 0, k.max ?? 0])),
)
const kitRows = computed(() =>
  (s.value.kits.rows || []).map((k) => ({
    label: k.label,
    value: Math.max(0, k.qty ?? 0),
    valueText: `${v(k.qty)} / ${v(k.max)}`,
    mark: k.reorder,
    markTitle: k.reorder == null ? '' : `재주문점 ${k.reorder}`,
    chip: k.soon ? '임박' : '',
    tone: 'warn',
  })),
)
const kitTable = computed(() => ({
  head: ['키트', '수량', '최대', '재주문점', ''],
  rows: (s.value.kits.rows || []).map((k) => [
    k.label,
    k.qty,
    k.max,
    k.reorder,
    k.soon ? '임박' : '',
  ]),
  num: [1, 2, 3],
}))

// 설비 상태
const EQ = [
  { key: 'RUN', text: '가동', color: 'var(--rp-blue, #2a78d6)' },
  { key: 'IDLE', text: '대기', color: 'var(--rp-gray, #c9c9c3)' },
  { key: 'STOP', text: '정지', color: 'var(--warning, #e39b2d)' },
  { key: 'DOWN', text: '고장', color: 'var(--critical, #d23c3c)' },
  { key: 'OTHER', text: '그 밖', color: 'var(--line-strong, #a9a9a2)' },
]
const eqParts = computed(() => {
  const c = s.value.equipment.counts
  return c ? EQ.map((e) => ({ ...e, n: c[e.key] || 0 })).filter((e) => e.n > 0) : []
})

// 메모·인수 확인 (화면에서만)
const author = ref(props.extra?.author ?? '')
const memo = ref(props.extra?.memo ?? '')
const checks = ref([])
watch(
  () => r.value.checklist,
  (list) => (checks.value = (list || []).map(() => false)),
  { immediate: true },
)
watch(
  [author, memo, checks, () => r.value.checklist],
  () =>
    emit('update:extra', {
      author: author.value,
      memo: memo.value,
      checks: [...checks.value],
      checklist: r.value.checklist,
    }),
  { deep: true, immediate: true },
)
const addLine = (text) => {
  memo.value = `${memo.value.trimEnd()}${memo.value.trim() ? '\n' : ''}- ${text}`
}
</script>

<template>
  <section class="card" data-test="sec-summary">
    <h2>
      요약
      <span class="st">현재 값 기준 · {{ r.period.label }}</span>
    </h2>
    <template v-if="r.status !== 'error'">
      <KpiTiles :items="tiles" />
      <ul v-if="r.findings.length" class="findings" data-test="findings">
        <li v-for="f in r.findings" :key="f">{{ f }}</li>
      </ul>
    </template>
  </section>

  <template v-if="r.status !== 'error'">
    <ChartFrame
      title="라인 구역별 차량 현황 (지금)"
      sub="칸의 큰 숫자가 그 공정에 있는 차량 수. 색 칸은 글자로 이유를 함께 쓴다."
      :table="lineTable"
      data-test="sec-line"
    >
      <p v-if="s.line.status === 'error'" class="err">{{ s.line.error }}</p>
      <p v-else-if="!s.line.groups.length" class="muted">라인 안에 차량이 없습니다.</p>
      <div v-else class="line" role="img" :aria-label="lineAria" data-test="line-grid">
        <div v-for="g in s.line.groups" :key="g.id" class="lrow">
          <span class="lname">{{ g.label }}</span>
          <div class="lcells">
            <div
              v-for="c in g.cells"
              :key="c.id"
              :class="['lc', c.state]"
              :title="`${c.id} 차량 ${c.count}대 · ${c.text}`"
              :data-test="`cell-${c.id}`"
            >
              <small>{{ c.id }}</small>
              <b>{{ c.count }}</b>
              <em>{{ c.text }}</em>
            </div>
          </div>
        </div>
        <p class="muted legend">
          합계 {{ s.line.total }}대 = 위 지표의 라인 안 차량<template v-if="s.line.unknown">
            (구역을 모르는 {{ s.line.unknown }}대 포함)</template
          >. 대기 많음은 한 구역에 2대 이상일 때.
        </p>
      </div>
    </ChartFrame>

    <div class="grid2">
      <section class="card" data-test="sec-alerts">
        <h2>열린 경보</h2>
        <p v-if="s.alerts.status === 'error'" class="err">{{ s.alerts.error }}</p>
        <p v-else-if="!s.alerts.open.length" class="muted">열린 경보가 없습니다.</p>
        <template v-else>
          <p class="sub">위험한 순서. 막대는 열린 시간이고 {{ OPEN_BAR_MAX_MIN }}분에서 끊는다.</p>
          <div v-for="(a, i) in s.alerts.open" :key="i" class="arow" data-test="alert-row">
            <span :class="['lvl', a.level === 'CRITICAL' ? 'bad' : 'warn']">{{
              a.levelLabel
            }}</span>
            <div class="nm">
              {{ a.kindLabel }}<small>{{ a.target }}</small>
            </div>
            <div class="bar"><i :style="{ width: barW(a.openMin) }" /></div>
            <span class="mono">{{ v(a.openMin, '분') }}</span>
            <span class="muted">{{ a.acked ? '확인함' : '확인 안 함' }}</span>
          </div>
          <p class="muted">확인 안 한 경보는 아래 인수 확인 목록에 올라간다.</p>
        </template>
      </section>

      <ChartFrame
        title="AGV 배터리 (지금 값)"
        sub="검은 선은 부족 기준(기준정보)이다. 이력이 없어 추이는 보여 주지 않는다."
        :table="agvTable"
      >
        <p v-if="s.agvs.status === 'error'" class="err">{{ s.agvs.error }}</p>
        <p v-else-if="!agvRows.length" class="muted">AGV가 없습니다.</p>
        <MeterList
          v-else
          :rows="agvRows"
          :max="100"
          :label-width="72"
          :chip-width="76"
          aria-label="AGV 배터리"
        />
      </ChartFrame>
    </div>

    <div class="grid2">
      <ChartFrame
        title="셀 키트 재고"
        sub="검은 선은 재주문점. 숫자는 지금 수량 / 최대 수량이다."
        :table="kitTable"
      >
        <p v-if="s.kits.status === 'error'" class="err">{{ s.kits.error }}</p>
        <p v-else-if="!kitRows.length" class="muted">키트 재고 기록이 없습니다.</p>
        <MeterList
          v-else
          :rows="kitRows"
          :max="kitMax"
          :label-width="170"
          :value-width="70"
          aria-label="셀 키트 재고"
        />
      </ChartFrame>

      <section class="card" data-test="sec-equipment">
        <h2>설비 상태</h2>
        <p v-if="s.equipment.status === 'error'" class="err">{{ s.equipment.error }}</p>
        <template v-else>
          <p class="sub">설비 {{ s.equipment.total }}대의 지금 상태와 멈춰 있는 설비</p>
          <div
            v-if="s.equipment.total"
            class="seg"
            role="img"
            :aria-label="`설비 ${s.equipment.total}대 상태 비율`"
          >
            <i
              v-for="e in eqParts"
              :key="e.key"
              :style="{ flex: e.n, background: e.color }"
              :title="`${e.text} ${e.n}대`"
            />
          </div>
          <div class="lg">
            <span v-for="e in eqParts" :key="e.key"
              ><i class="sw" :style="{ background: e.color }" />{{ e.text }} {{ e.n }}</span
            >
          </div>
          <table v-if="s.equipment.stopped.length" class="tbl" data-test="stopped">
            <thead>
              <tr>
                <th>설비</th>
                <th>상태</th>
                <th class="num">지속</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="e in s.equipment.stopped" :key="e.equipId">
                <td>
                  {{ e.equipId }}<small class="muted"> {{ e.zoneId }}</small>
                </td>
                <td>{{ e.stateText }}</td>
                <td class="num">{{ v(e.minutes, '분') }}</td>
              </tr>
            </tbody>
          </table>
          <p v-else class="muted">멈춰 있는 설비가 없습니다.</p>
          <p v-if="s.tasks.status === 'ok'" class="muted" data-test="tasks">
            운송 작업 진행 중 {{ s.tasks.active }}건<template v-if="s.tasks.blocked.length"
              >, 막힘 {{ s.tasks.blocked.length }}건</template
            >.
          </p>
        </template>
      </section>
    </div>

    <div class="grid2">
      <section class="card" data-test="sec-memo">
        <h2>다음 조 전달 사항</h2>
        <p class="sub">직접 쓰거나, 아래 제안을 눌러 넣는다.</p>
        <label class="fld"
          >작성자 <input v-model="author" type="text" placeholder="이름" data-test="author"
        /></label>
        <div v-if="r.suggestions.length" class="sug">
          <button
            v-for="t in r.suggestions"
            :key="t"
            type="button"
            class="pv-btn"
            data-test="suggestion"
            @click="addLine(t)"
          >
            {{ t }}
          </button>
        </div>
        <textarea
          v-model="memo"
          rows="5"
          class="memo"
          aria-label="다음 조에게 남기는 메모"
          data-test="memo"
        />
        <p class="muted">
          메모를 서버에 남기려면 저장소가 필요하다. 지금은 내려받는 문서·PDF에만 들어간다.
        </p>
      </section>

      <section class="card" data-test="sec-check">
        <h2>인수 확인</h2>
        <p class="sub">받는 조가 하나씩 확인한다. 저장하지 않고 문서·PDF에만 들어간다.</p>
        <label v-for="(c, i) in r.checklist" :key="i" class="chk">
          <input v-model="checks[i]" type="checkbox" data-test="check" />
          {{ c }}
        </label>
      </section>
    </div>
  </template>
</template>

<style scoped>
.sub {
  margin: -4px 0 8px;
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.mono {
  font-family: var(--font-mono);
  font-size: var(--fs-sm);
}
.line {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.lrow {
  display: grid;
  grid-template-columns: 76px 1fr;
  gap: 8px;
  align-items: stretch;
}
.lname {
  display: flex;
  align-items: center;
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.lcells {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.lc {
  display: grid;
  justify-items: center;
  min-width: 86px;
  padding: 4px 8px;
  border: 1px solid var(--line);
  border-radius: var(--radius);
  background: var(--surface);
}
.lc small {
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  color: var(--text-2);
}
.lc b {
  font-family: var(--font-mono);
  font-size: var(--fs-num);
  line-height: 1.1;
}
.lc em {
  font-style: normal;
  font-size: var(--fs-xs);
  color: var(--text-2);
}
.lc.empty {
  background: var(--surface-2);
  color: var(--text-3);
}
.lc.crowded,
.lc.stop {
  background: var(--warning-bg);
  border-color: var(--warning);
}
.lc.fault {
  background: var(--critical-bg);
  border-color: var(--critical);
}
.legend {
  margin: 4px 0 0;
}
.arow {
  display: grid;
  grid-template-columns: 52px 1fr 90px 58px 64px;
  gap: 8px;
  align-items: center;
  padding: 5px 0;
  border-bottom: 1px solid var(--line);
  font-size: var(--fs-sm);
}
.lvl {
  text-align: center;
  border-radius: var(--radius);
  padding: 0 6px;
  font-size: var(--fs-xs);
  border: 1px solid var(--line-strong);
}
.lvl.bad {
  background: var(--critical-bg);
  border-color: var(--critical);
}
.lvl.warn {
  background: var(--warning-bg);
  border-color: var(--warning);
}
.nm small {
  margin-left: 6px;
  color: var(--text-3);
  font-family: var(--font-mono);
}
.bar {
  height: 8px;
  background: var(--surface-3);
  border-radius: 4px;
}
.bar i {
  display: block;
  height: 100%;
  background: var(--rp-blue, #2a78d6);
  border-radius: 4px;
}
.seg {
  display: flex;
  gap: 2px;
  height: 18px;
}
.seg i {
  border-radius: 2px;
}
.lg {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 14px;
  margin: 8px 0;
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.sw {
  display: inline-block;
  width: 12px;
  height: 12px;
  border-radius: 2px;
  margin-right: 6px;
  vertical-align: -2px;
}
.fld {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.sug {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin: 8px 0;
}
.memo {
  width: 100%;
  box-sizing: border-box;
  font: inherit;
  margin-top: 6px;
  padding: 6px 8px;
  border: 1px solid var(--line-strong);
  border-radius: var(--radius);
}
.chk {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 4px 0;
}
</style>
