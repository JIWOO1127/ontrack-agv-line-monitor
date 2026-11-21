// 보고서 종류 목록. 첫 항목이 기본(/report). 종류를 더할 때는 여기에 한 항목만 더한다.
//  id            쿼리 ?type= 값
//  label, title  탭 글자, 화면 제목
//  sources       조회할 원천 키 (api/report.js ALL_SOURCES)
//  presets       기간 고르기 목록 (domain/report.js PERIOD_PRESETS와 같은 모양), defaultPreset: id 또는 () => id
//  build         (원천 조회 결과, 기간) → 보고서
//  forAi         보고서 → AI 해석 요청 요약 (식별자 제외)
//  docCode       문서번호에 붙는 종류 코드 (OT-날짜-시각-코드)
//  toMarkdown, fileName  내려받기 글(문서·PDF의 본문 글이 된다)과 파일 이름(확장자를 받는다)
//  body          보고서 본문 컴포넌트 (prop: report, usesExtra면 extra 도)
//  usesExtra     화면에서만 쓰는 입력(교대 메모·인수 확인)을 내려받기에 넣을 때
import { PERIOD_PRESETS, SHIFTS, buildReport, reportForAi } from '@/domain/report'
import { reportFileName, reportToMarkdown } from '@/domain/reportMarkdown'
import * as bottleneck from '@/domain/reports/bottleneck'
import * as daily from '@/domain/reports/daily'
import * as quality from '@/domain/reports/quality'
import * as shift from '@/domain/reports/shift'
import {
  bottleneckToMarkdown,
  dailyToMarkdown,
  qualityToMarkdown,
  reportFileNameOf,
  shiftToMarkdown,
} from '@/domain/reports/markdown'
import OpsReport from './OpsReport.vue'
import BottleneckReport from './BottleneckReport.vue'
import DailyReport from './DailyReport.vue'
import ShiftReport from './ShiftReport.vue'
import QualityReport from './QualityReport.vue'

const CUSTOM = { id: 'custom', label: '직접 입력' }
const SHIFT_PRESETS = Object.entries(SHIFTS).map(([id, s]) => ({ id, label: s.label }))
// 지금 시각(KST)이 야간조(16시 이후)면 야간조, 아니면 주간조를 기본으로
const currentShift = () =>
  new Date(Date.now() + 9 * 3600_000).getUTCHours() >= 16 ? 'night-shift' : 'day-shift'

export const REPORT_TYPES = [
  {
    id: 'ops',
    docCode: 'OPS',
    label: '관제 근무 정리',
    title: '관제 근무 정리',
    sources: ['alerts', 'equipments', 'vehicles'],
    presets: PERIOD_PRESETS,
    defaultPreset: '8h',
    build: buildReport,
    forAi: reportForAi,
    toMarkdown: reportToMarkdown,
    fileName: reportFileName,
    body: OpsReport,
  },
  {
    id: 'bottleneck',
    docCode: 'BTN',
    label: '공정 병목',
    title: '공정 병목',
    sources: bottleneck.SOURCES,
    presets: PERIOD_PRESETS,
    defaultPreset: '8h',
    build: bottleneck.buildBottleneck,
    forAi: bottleneck.bottleneckForAi,
    toMarkdown: bottleneckToMarkdown,
    fileName: (r, ext) => reportFileNameOf('bottleneck', r, ext),
    body: BottleneckReport,
  },
  {
    id: 'daily',
    docCode: 'DLY',
    label: '일일 실적',
    title: '일일 실적',
    sources: daily.SOURCES,
    presets: [PERIOD_PRESETS.find((p) => p.id === 'today'), ...SHIFT_PRESETS, CUSTOM],
    defaultPreset: 'today',
    build: daily.buildDaily,
    forAi: daily.dailyForAi,
    toMarkdown: dailyToMarkdown,
    fileName: (r, ext) => reportFileNameOf('daily', r, ext),
    body: DailyReport,
  },
  {
    id: 'shift',
    docCode: 'SFT',
    label: '교대 인수인계',
    title: '교대 인수인계',
    sources: shift.SOURCES,
    presets: [...SHIFT_PRESETS, CUSTOM],
    defaultPreset: currentShift,
    build: shift.buildShift,
    forAi: shift.shiftForAi,
    toMarkdown: shiftToMarkdown,
    fileName: (r, ext) => reportFileNameOf('shift', r, ext),
    body: ShiftReport,
    usesExtra: true,
  },
  {
    id: 'quality',
    docCode: 'QLT',
    label: '공정 품질',
    title: '공정 품질',
    sources: quality.SOURCES,
    presets: PERIOD_PRESETS,
    defaultPreset: '8h',
    build: quality.buildQuality,
    forAi: quality.qualityForAi,
    toMarkdown: qualityToMarkdown,
    fileName: (r, ext) => reportFileNameOf('quality', r, ext),
    body: QualityReport,
  },
]
