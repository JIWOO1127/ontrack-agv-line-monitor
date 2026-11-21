// 관제 근무 정리 보고서 → Markdown (T3-72). 화면과 같은 buildReport 결과만 쓴다.
import {
  ALERT_KIND_LABEL,
  ALERT_STATE_LABEL,
  LEVEL_LABEL,
  SPEC_LABEL,
} from '@/components/control/format'
import { formatKst } from './report'

export const STATUS_TEXT = {
  ok: '집계함',
  insufficient: '표본 부족',
  none: '집계 없음',
  error: '조회 실패',
}

// 표에 쓸 이름표 (코드 → 한국어, 모르는 코드는 그대로)
export const REPORT_LABELS = {
  alertKind: ALERT_KIND_LABEL,
  level: LEVEL_LABEL,
  alertState: ALERT_STATE_LABEL,
  spec: SPEC_LABEL,
}
export const labelOf = (map, key) => (map && map[key]) || key

export const val = (v, unit = '') => (v == null ? '-' : `${v}${unit}`)
export const esc = (s) => String(s ?? '-').replace(/\|/g, '\\|')
const hhmm = (ms) => formatKst(ms).slice(11)
const dist = (d, unit) =>
  `중앙값 ${val(d.median, unit)} · p90 ${val(d.p90, unit)} · 최소 ${val(d.min, unit)} · 최대 ${val(d.max, unit)} (${d.n}건)`

function sectionHead(title, section) {
  const head = [`## ${title}`, '', `상태: ${STATUS_TEXT[section.status] ?? section.status}`]
  if (section.status === 'error') head.push(`조회 실패: ${section.error}`)
  return head
}

export function table(header, rows) {
  if (!rows.length) return ['- 없음']
  return [
    `| ${header.map((h) => h.title).join(' | ')} |`,
    `| ${header.map((h) => (h.num ? '---:' : '---')).join(' | ')} |`,
    ...rows.map((r) => `| ${header.map((h) => esc(h.get(r))).join(' | ')} |`),
  ]
}

function alertsPart(al) {
  const out = sectionHead('경보·정지 권고', al)
  if (al.status === 'error') return out
  const L = REPORT_LABELS
  out.push(
    `- 발생 ${al.count}건 (위험 ${al.critical}건), 시간당 ${val(al.perHour, '건')}` +
      (al.peak ? `, 가장 많은 시간 ${hhmm(al.peak.hour)} (${al.peak.count}건)` : ''),
    `- 확인까지: ${dist(al.ackSec, '초')}`,
    `- 해제까지: ${dist(al.clearMin, '분')}`,
    `- 지금 미확인 ${al.unackedNow}건 (조회 시점 값)`,
    '',
    '### 시간대별 발생',
    '',
    ...table(
      [
        { title: '시각 (KST)', get: (h) => formatKst(h.hour) },
        { title: '발생', get: (h) => h.count, num: true },
      ],
      al.hourly,
    ),
    '',
    '### 반복 경보 상위',
    '',
    ...table(
      [
        { title: '종류', get: (r) => labelOf(L.alertKind, r.kind) },
        { title: '대상', get: (r) => r.target },
        { title: '건수', get: (r) => r.count, num: true },
        { title: '비중', get: (r) => `${r.pct}%`, num: true },
        { title: '누적', get: (r) => `${r.cumPct}%`, num: true },
      ],
      al.repeat,
    ),
    '',
    '### 30분 넘게 열린 경보 (조회 시점 값)',
    '',
    ...table(
      [
        { title: '종류', get: (r) => labelOf(L.alertKind, r.kind) },
        { title: '대상', get: (r) => r.target },
        { title: '등급', get: (r) => labelOf(L.level, r.level) },
        { title: '상태', get: (r) => labelOf(L.alertState, r.state) },
        { title: '열린 시간', get: (r) => `${r.openMin}분`, num: true },
      ],
      al.standing,
    ),
  )
  return out
}

function equipmentPart(eq) {
  const out = sectionHead('설비', eq)
  if (eq.status === 'error') return out
  out.push(
    `- 고장 정지 합계 ${eq.downTotalMin}분, ${eq.downEquip}대, ${eq.downCount}회`,
    `- 통신 끊김 ${eq.commLost}회`,
    '',
    '### 고장 정지 상위 설비',
    '',
    ...table(
      [
        { title: '설비', get: (r) => r.equipId },
        { title: '구역', get: (r) => r.zoneId ?? '-' },
        { title: '정지', get: (r) => `${r.minutes}분`, num: true },
        { title: '횟수', get: (r) => r.count, num: true },
        { title: '비중', get: (r) => `${r.pct}%`, num: true },
        { title: '누적', get: (r) => `${r.cumPct}%`, num: true },
      ],
      eq.downTop,
    ),
  )
  return out
}

function flowPart(fl) {
  const out = sectionHead('차량 흐름', fl)
  if (fl.status === 'error') return out
  out.push(
    `- 완료 ${fl.completed}대, 시간당 ${val(fl.perHour, '대')}, 투입 ${fl.started}대, 지금 진행 중 ${fl.wipNow}대 (조회 시점 값)`,
    `- 리드타임(투입~완료): ${dist(fl.lead, '분')}`,
    `- 재작업 ${fl.reworkTotal}회`,
    '',
    '### 리드타임 분포',
    '',
    ...table(
      [
        { title: '구간 (분)', get: (b) => `${b.from}~${b.to}` },
        { title: '대수', get: (b) => b.count, num: true },
      ],
      fl.histogram,
    ),
    '',
    `### 리드타임 이상치 (울타리 ${val(fl.fenceMin, '분')} 초과)`,
    '',
    ...table(
      [
        { title: '차체 번호', get: (r) => r.bodyNo },
        { title: '사양', get: (r) => labelOf(REPORT_LABELS.spec, r.spec) },
        { title: '리드타임', get: (r) => `${r.min}분`, num: true },
      ],
      fl.outliers,
    ),
    '',
    '### 공정별 머문 시간',
    '',
    ...table(
      [
        { title: '공정', get: (r) => r.stepId },
        { title: '중앙값', get: (r) => val(r.median, '분'), num: true },
        { title: 'p90', get: (r) => val(r.p90, '분'), num: true },
        { title: '건수', get: (r) => r.n, num: true },
        { title: '재작업', get: (r) => r.rework, num: true },
      ],
      fl.steps,
    ),
  )
  return out
}

export function aiPart(ai) {
  const out = ['## AI 해석 (검토용 초안)', '']
  if (ai?.status === 'ok')
    out.push(
      '> 서버의 로컬 모델이 위 집계 수치만 보고 만든 문장입니다. 원인을 확정하지 않으며 검토가 필요합니다.',
      `> 모델 ${ai.model} · 생성 ${formatKst(ai.generatedAt)} (KST)`,
      '',
      ai.text,
    )
  if (ai?.status === 'ok' && ai.unverifiedNumbers?.length)
    out.push(
      '',
      `> 요약에 없는 숫자: ${ai.unverifiedNumbers.join(', ')} — 모델이 만든 값일 수 있으니 집계와 대조해 확인`,
    )
  else if (ai?.status === 'error') out.push(`- 만들지 못했습니다: ${ai.error}`)
  else out.push('- 만들지 않았습니다.')
  return out
}

/**
 * @param {ReturnType<import('./report').buildReport>} report
 * @param {{mode?: string, ai?: {status: string, model?: string, text?: string, generatedAt?: number, error?: string}}} [opts]
 *   mode: 'server' | 'fake' (가짜 모드면 표시), ai: 화면의 AI 해석 상태
 */
export function reportToMarkdown(report, opts = {}) {
  const { period, sections: s } = report
  const out = [
    '# OnTrack 관제 근무 정리',
    '',
    `- 조회 범위: ${formatKst(period.from)} ~ ${formatKst(period.to)} (KST, ${period.label}, 끝 시각 제외)`,
    `- 생성 시각: ${formatKst(report.generatedAt)} (KST)`,
    `- 데이터 최신 시각: ${formatKst(report.latestDataAt)} (KST)`,
  ]
  if (opts.mode === 'fake')
    out.push('- 데이터: **가짜 모드** (화면 시험용 발생기, 실제 운영 값 아님)')

  out.push('', '## 요약', '')
  if (report.findings.length) out.push(...report.findings.map((f) => `- ${f}`))
  else out.push('- 기간 안에 요약할 수 있는 수치가 없습니다.')

  out.push('', ...alertsPart(s.alerts))
  out.push('', ...equipmentPart(s.equipment))
  out.push('', ...flowPart(s.flow))
  out.push('', ...aiPart(opts.ai))

  out.push('', '## 데이터 출처와 한계', '', '| 원천 | 상태 | 받은 건수 |', '| --- | --- | ---: |')
  for (const c of report.coverage)
    out.push(`| ${esc(c.label)} | ${c.ok ? '정상' : `실패: ${esc(c.error)}`} | ${val(c.count)} |`)
  out.push('', ...report.limits.map((l) => `- ${l}`), '')
  return out.join('\n')
}

/** 파일 이름: ontrack-report-YYYYMMDD-HHmm.<ext> (생성 시각, KST). ext 기본은 md */
export function reportFileName(report, ext = 'md') {
  const t = formatKst(report.generatedAt).replace(/[-: ]/g, '')
  return `ontrack-report-${t.slice(0, 8)}-${t.slice(8, 12)}.${ext}`
}
