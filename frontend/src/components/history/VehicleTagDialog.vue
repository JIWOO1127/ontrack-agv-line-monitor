<script setup>
// 차량 품질 이력 태그 출력 (T3-102): 4.5×10.2인치(432×980px) 세로 한 장. [인쇄]를 누르면 브라우저 인쇄 창 → PDF로 저장.
// 모양은 지우 디자인 초안(OnTrack 차량 품질 이력 태그.html)을 따른다. 값은 domain/vehicleTag.js 가 만든다.
// 태그 글자는 실물에 붙이는 한국어 문서라 번역하지 않는다.
// 인쇄할 때는 이 창만 남기고 나머지 화면은 숨긴다(body 바로 아래로 옮겨 그린다).
import { computed } from 'vue'
import { code128Svg } from '@/domain/code128'
import { useControlLocale } from '@/domain/controlLocale'

const props = defineProps({ tag: { type: Object, required: true } })
const emit = defineEmits(['close'])
const { t } = useControlLocale()

// 바코드: 차체 번호 한 가지만 담는다. 못 쓰는 글자(한글 등)가 있으면 그림 대신 안내
const barcode = computed(() => {
  try {
    return { svg: code128Svg(props.tag.bodyNo, { height: 40 }), error: '' }
  } catch (e) {
    return { svg: '', error: e?.message || '' }
  }
})
const planSeqText = computed(() =>
  typeof props.tag.planSeq === 'number' ? `${props.tag.planSeq}번째` : props.tag.planSeq,
)
const print = () => window.print()
</script>

<template>
  <Teleport to="body">
    <div
      class="vt-overlay"
      role="dialog"
      aria-modal="true"
      :aria-label="
        t(
          '차량 품질 이력 태그',
          'Vehicle quality tag',
          '車両品質履歴タグ',
          '车辆质量履历标签',
          'Nhãn chất lượng xe',
        )
      "
      data-test="tag-dialog"
    >
      <div class="vt-toolbar">
        <button type="button" class="pv-btn" data-test="tag-print" @click="print">
          {{
            t(
              '인쇄 (PDF 저장)',
              'Print (save as PDF)',
              '印刷（PDF保存）',
              '打印（保存为 PDF）',
              'In (lưu thành PDF)',
            )
          }}
        </button>
        <button type="button" class="pv-btn" data-test="tag-close" @click="emit('close')">
          {{ t('닫기', 'Close', '閉じる', '关闭') }}
        </button>
      </div>

      <article class="vt-sheet" data-test="tag-sheet">
        <header class="vt-head">
          <span class="vt-hole" aria-hidden="true" />
          <div class="vt-kicker">OnTrack · 차량 품질 이력</div>
          <div class="vt-body mono" data-test="tag-body">{{ tag.bodyNo }}</div>
          <div class="vt-pills">
            <span>{{ tag.spec }}</span>
            <span>{{ tag.planId }} · {{ planSeqText }}</span>
          </div>
        </header>

        <section class="vt-sum">
          <div class="vt-verdict-box">
            <span class="vt-k">최종 판정</span>
            <span
              class="vt-verdict"
              :class="[`is-${tag.verdict.tone}`, { 'is-long': tag.verdict.text.length > 4 }]"
              data-test="tag-verdict"
              >{{ tag.verdict.text }}</span
            >
          </div>
          <div class="vt-kv">
            <span>투입</span><span class="mono" data-test="tag-created">{{ tag.createdAt }}</span>
            <span>출고</span><span class="mono" data-test="tag-finished">{{ tag.finishedAt }}</span>
            <span>리드타임</span><span class="mono b">{{ tag.leadTime }}</span> <span>재작업</span
            ><span>{{ tag.rework }}</span>
          </div>
        </section>

        <section class="vt-steps">
          <div class="vt-title">공정 이력</div>
          <div class="vt-row vt-colhead">
            <span>공정</span><span class="r">들어감</span><span class="r">나감</span
            ><span class="r">머문</span><span class="r">작업/기준</span><span class="c">판정</span>
          </div>
          <div
            v-for="(r, i) in tag.rows"
            :key="i"
            class="vt-row vt-data"
            :class="{ 'is-transport': r.kind === 'transport' }"
            data-test="tag-row"
          >
            <span class="vt-id">
              <b class="mono">{{ r.kind === 'transport' ? '운반' : r.stepId }}</b>
              <small v-if="r.kind === 'transport'"
                >{{ r.agvId }} {{ r.name }}<template v-if="r.note"> · {{ r.note }}</template></small
              >
              <small v-else
                >{{ r.name !== r.stepId ? r.name : ''
                }}<template v-if="r.note"> · {{ r.note }}</template></small
              >
            </span>
            <span class="mono r">{{ r.inAt }}</span>
            <span class="mono r">{{ r.outAt }}</span>
            <span class="mono r">{{ r.stay }}</span>
            <span class="mono r dim">{{ r.work }}</span>
            <span
              class="vt-badge"
              :class="{ ok: r.result === 'OK', ng: r.result === 'NG' }"
              :data-test="r.result ? 'tag-result' : null"
              >{{ r.result || '—' }}</span
            >
          </div>
        </section>

        <footer class="vt-foot">
          <div v-if="barcode.svg" class="vt-bars" data-test="tag-barcode" v-html="barcode.svg" />
          <p v-else class="vt-bars-err" data-test="tag-barcode-error">
            바코드로 만들 수 없는 차체 번호입니다. {{ barcode.error }}
          </p>
          <span class="vt-no mono">{{ tag.bodyNo }}</span>
          <span class="vt-note">바코드를 찍으면 이력 화면이 열림 · 출력 {{ tag.printedAt }}</span>
        </footer>
      </article>
    </div>
  </Teleport>
</template>

<style>
/* 화면: 어두운 바탕 위에 태그를 띄운다. 인쇄: 태그만 남긴다 (body 바로 아래로 옮겨 그려서 가능) */
.vt-overlay {
  position: fixed;
  inset: 0;
  z-index: 200;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  padding: 12px;
  overflow: auto;
  background: rgb(0 0 0 / 55%);
}
.vt-toolbar {
  display: flex;
  gap: 8px;
}

/* 태그 본체: 432×980px = 4.5×10.2in (96dpi). 안쪽은 디자인 초안 값 그대로 */
.vt-sheet {
  box-sizing: border-box;
  flex: none;
  display: flex;
  flex-direction: column;
  width: 4.5in;
  min-height: 10.2in;
  background: #fff;
  color: #111827;
  font-family: 'Noto Sans KR', 'Malgun Gothic', sans-serif;
  -webkit-print-color-adjust: exact;
  print-color-adjust: exact;
}
.vt-sheet .mono {
  font-family: 'JetBrains Mono', var(--font-mono, ui-monospace, Consolas, monospace);
}
.vt-sheet .r {
  text-align: right;
}
.vt-sheet .c {
  text-align: center;
}

.vt-head {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 22px 24px 18px;
  background: #1e3a8a;
  color: #fff;
}
.vt-hole {
  position: absolute;
  top: 16px;
  right: 20px;
  width: 22px;
  height: 22px;
  border-radius: 50%;
  background: #e5e7eb;
  box-shadow: inset 0 1px 3px rgb(0 0 0 / 35%);
}
.vt-kicker {
  font-size: 12px;
  font-weight: 700;
  letter-spacing: 0.08em;
  opacity: 0.85;
}
.vt-body {
  font-size: 32px;
  font-weight: 700;
  letter-spacing: -0.01em;
}
.vt-pills {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  font-size: 13px;
}
.vt-pills span {
  padding: 3px 9px;
  border-radius: 999px;
  background: rgb(255 255 255 / 16%);
}

.vt-sum {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 14px 24px;
  border-bottom: 1px dashed #cbd5e1;
}
.vt-verdict-box {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.vt-k {
  font-size: 12px;
  color: #4b5563;
}
.vt-verdict {
  font-size: 32px;
  font-weight: 900;
  line-height: 1.1;
}
.vt-verdict.is-long {
  font-size: 22px; /* '불합격 (S2)' 같은 긴 글자 */
}
.vt-verdict.is-pass {
  color: #047857;
}
.vt-verdict.is-fail {
  color: #b91c1c;
}
.vt-verdict.is-pending {
  color: #4b5563;
}
.vt-kv {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  column-gap: 14px;
  row-gap: 4px;
  font-size: 12px;
  color: #4b5563;
  text-align: right;
}
.vt-kv .mono,
.vt-kv span:nth-child(even) {
  color: #111827;
}
.vt-kv .b {
  font-weight: 700;
}

.vt-steps {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 12px 20px 6px;
}
.vt-title {
  padding: 0 4px;
  font-size: 12px;
  font-weight: 700;
  letter-spacing: 0.04em;
  color: #1e3a8a;
}
.vt-row {
  display: grid;
  grid-template-columns: 96px 62px 62px 50px 58px 34px;
  gap: 4px;
  align-items: center;
  padding: 4px;
}
.vt-colhead {
  border-bottom: 1px solid #cbd5e1;
  font-size: 11px;
  color: #6b7280;
}
.vt-data {
  border-bottom: 1px solid #f1f5f9;
  font-size: 12px;
}
.vt-data.is-transport {
  background: #f4f6fa;
  color: #374151;
}
.vt-id {
  display: flex;
  flex-direction: column;
  min-width: 0;
}
.vt-id b {
  font-size: 12px;
  font-weight: 700;
  color: #111827;
}
.vt-id small {
  overflow: hidden;
  font-size: 11px;
  color: #4b5563;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.vt-data .dim {
  color: #4b5563;
}
.vt-badge {
  padding: 2px 0;
  border-radius: 6px;
  font-size: 11px;
  text-align: center;
  color: #9ca3af;
}
.vt-badge.ok {
  background: #ecfdf5;
  font-weight: 700;
  color: #047857;
}
.vt-badge.ng {
  background: #fef2f2;
  font-weight: 700;
  color: #b91c1c;
}

.vt-foot {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 6px;
  margin-top: auto; /* 절취선과 바코드는 태그 맨 아래 */
  padding: 14px 24px 16px;
  border-top: 2px dashed #94a3b8;
}
.vt-bars {
  width: 360px;
  height: 64px;
}
.vt-bars svg {
  display: block;
  width: 100%;
  height: 100%;
}
.vt-no {
  font-size: 14px;
  font-weight: 700;
  letter-spacing: 0.12em;
}
.vt-note,
.vt-bars-err {
  margin: 0;
  font-size: 12px;
  color: #4b5563;
}

@page {
  size: 4.5in 10.2in;
  margin: 0;
}
@media print {
  body > *:not(.vt-overlay) {
    display: none !important;
  }
  .vt-overlay {
    position: static;
    display: block;
    padding: 0;
    overflow: visible;
    background: none;
  }
  .vt-toolbar {
    display: none;
  }
  .vt-sheet {
    break-inside: avoid;
  }
}
</style>
