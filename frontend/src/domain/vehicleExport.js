// 차량 이력 내려받기 (T3-68). 순수 함수.
// - 이력카드: 차체 한 대 = 머리(차체·사양·계획·투입/출고·리드타임·재작업·최종 판정) + 공정 표(라우팅 순서, 회차마다 한 줄)
// - 공정별 상세: 여러 대를 '차체 × 공정 × 회차' 한 줄씩 펼친 표 (엑셀 필터·피벗용)
// 공장 추적 기록의 일반 항목(차체 번호 기준, 서열, 공정·설비별 시각, 판정·불량 코드)을 따른다.
// 공정 이름·라인·설비·기준 시간은 기준정보(layout), NG 사유는 공통 코드(NG_LABEL).
import { NG_LABEL, SPEC_LABEL, VEHICLE_STATUS_LABEL, label } from '@/components/control/format'
import { withRouteSteps } from './plantItems'
import { toCsv } from './historyExport'

const KST = 9 * 3600 * 1000
const pad = (n) => String(n).padStart(2, '0')
const isNum = (v) => typeof v === 'number' && Number.isFinite(v)

// ms → 'YYYY-MM-DD HH:mm:ss' (한국 시간). 없으면 빈 칸
export function ymdhms(ms) {
  if (!isNum(ms)) return ''
  const d = new Date(ms + KST)
  return `${d.getUTCFullYear()}-${pad(d.getUTCMonth() + 1)}-${pad(d.getUTCDate())} ${pad(d.getUTCHours())}:${pad(d.getUTCMinutes())}:${pad(d.getUTCSeconds())}`
}

// 초 → 'H:MM:SS'
export function duration(sec) {
  if (!isNum(sec) || sec < 0) return ''
  const s = Math.round(sec)
  return `${Math.floor(s / 3600)}:${pad(Math.floor((s % 3600) / 60))}:${pad(s % 60)}`
}

const LINE_LABEL = { TRIM: '트림', CHASSIS: '섀시', FINAL: '파이널' }
const ZONE_TYPE_LINE = { 셀: '셀', 검사: '검사', 버퍼: '버퍼', 입출: '입출' }
const secBetween = (a, b) => (isNum(a) && isNum(b) && b >= a ? Math.round((b - a) / 1000) : null)

function zoneInfo(layout, stepId) {
  const z = layout?.zoneById?.[stepId]
  const equips = (layout?.EQUIPMENT_UNITS || []).filter((u) => u.zoneId === stepId)
  return {
    line: z ? LINE_LABEL[z.line] || ZONE_TYPE_LINE[z.zoneType] || '' : '',
    name: z?.name || '',
    equip: equips.map((u) => u.id).join(' '),
    stdSec: isNum(z?.cycleSec) ? z.cycleSec : null,
  }
}

// 공정 하나의 마지막 판정 (재작업이면 마지막 회차)
const lastResult = (step) => {
  const judged = (step.attempts || []).filter((a) => a.result)
  return judged.length ? judged[judged.length - 1].result : null
}

/**
 * 차량 한 대 → 이력 기록
 * @returns {{ head: [string, string][], rows: object[] }}
 *   rows: { seq, line, stepId, name, task, equip, round, arrivedAt, startedAt, endedAt, workSec, stdSec, result, ngCode, ngText, note }
 */
export function vehicleRecord(vehicle, layout) {
  const v = withRouteSteps(vehicle, layout) || vehicle || {}
  const steps = v.steps || []
  const rows = []
  for (const st of steps) {
    const info = zoneInfo(layout, st.stepId)
    const base = {
      seq: st.seq,
      line: info.line,
      stepId: st.stepId,
      name: info.name,
      task: st.label && st.label !== st.stepId ? st.label : '', // 작업지시서 작업 내용 (라우팅)
      equip: info.equip,
      stdSec: info.stdSec,
    }
    const attempts = st.attempts || []
    if (!attempts.length) {
      rows.push({ ...base, round: null, note: v.status === 'DONE' ? '기록 없음' : '미진행' })
      continue
    }
    for (const a of attempts) {
      rows.push({
        ...base,
        round: a.round,
        arrivedAt: a.arrivedAt,
        startedAt: a.startedAt,
        endedAt: a.endedAt,
        workSec: secBetween(a.startedAt, a.endedAt),
        result: a.result,
        ngCode: a.ngCode,
        ngText: a.ngCode ? NG_LABEL[a.ngCode] || '' : '',
        note: a.round > 1 ? '재작업' : a.endedAt == null ? '진행 중' : '',
      })
    }
  }

  const reworkSteps = steps.filter((s) => (s.attempts || []).length > 1).map((s) => s.stepId)
  const reworkCount = steps.reduce((n, s) => n + Math.max(0, (s.attempts || []).length - 1), 0)
  const judged = steps.filter((s) => lastResult(s))
  const ng = judged.filter((s) => lastResult(s) === 'NG')
  const verdict = ng.length
    ? `불합격 (${ng.map((s) => s.stepId).join(', ')})`
    : v.status === 'DONE'
      ? judged.length
        ? '합격'
        : '완료 (판정 기록 없음)'
      : '진행 중'
  const lead = secBetween(v.createdAt, v.finishedAt)
  const head = [
    ['차체 번호', v.bodyNo ?? ''],
    ['사양', v.spec ? `${label(SPEC_LABEL, v.spec)} (${v.spec})` : ''],
    ['계획 ID', v.planId ?? ''],
    ['계획 순번(서열)', v.planSeq ?? ''],
    ['상태', label(VEHICLE_STATUS_LABEL, v.status)],
    ['투입', ymdhms(v.createdAt)],
    ['출고', ymdhms(v.finishedAt)],
    ['리드타임', lead == null ? '' : duration(lead)],
    ['재작업', reworkCount ? `${reworkCount}회 (${reworkSteps.join(', ')})` : '없음'],
    ['최종 판정', verdict],
    ['공정 순서 이상', v.outOfOrder ? '있음' : '없음'],
  ]
  return { head, rows }
}

const TABLE_HEAD = [
  '순번',
  '라인',
  '공정',
  '공정명',
  '작업 내용',
  '설비',
  '회차',
  '도착',
  '시작',
  '종료',
  '작업(초)',
  '기준(초)',
  '판정',
  'NG 코드',
  'NG 사유',
  '비고',
]
const tableCells = (r) => [
  r.seq,
  r.line,
  r.stepId,
  r.name,
  r.task,
  r.equip,
  r.round ?? '',
  ymdhms(r.arrivedAt),
  ymdhms(r.startedAt),
  ymdhms(r.endedAt),
  r.workSec ?? '',
  r.stdSec ?? '',
  r.result === 'OK' ? '합격' : r.result === 'NG' ? '불합격' : '',
  r.ngCode ?? '',
  r.ngText ?? '',
  r.note ?? '',
]

/** 이력카드 CSV (차체 한 대). 머리 → 빈 줄 → 공정 표 */
export function vehicleCardCsv(vehicle, layout, now = Date.now()) {
  const { head, rows } = vehicleRecord(vehicle, layout)
  const lines = [
    ['차량 이력카드'],
    ...head,
    ['내려받은 시각', ymdhms(now)],
    [],
    TABLE_HEAD,
    ...rows.map(tableCells),
  ]
  // toCsv는 첫 줄을 머리로 받는다. 여기서는 모양이 섞여 있어 첫 줄도 데이터처럼 넘긴다
  return toCsv(lines[0], lines.slice(1))
}

/** 공정별 상세 CSV (여러 대). 기록된 회차만 (미진행 공정은 뺀다) */
export function vehicleStepsCsv(vehicles, layout) {
  const out = []
  for (const vehicle of vehicles || []) {
    const v = vehicle || {}
    const { rows } = vehicleRecord(v, layout)
    for (const r of rows) {
      if (r.round == null) continue
      out.push([
        v.bodyNo ?? '',
        v.spec ? label(SPEC_LABEL, v.spec) : '',
        v.planId ?? '',
        v.planSeq ?? '',
        label(VEHICLE_STATUS_LABEL, v.status),
        ...tableCells(r),
      ])
    }
  }
  return toCsv(['차체 번호', '사양', '계획 ID', '계획 순번', '상태', ...TABLE_HEAD], out)
}

// 파일 이름: 차량이력카드_PV5-261118-0003_1118-1032.csv
export function cardFileName(bodyNo, now = new Date()) {
  const safe = String(bodyNo || '차량').replace(/[\\/:*?"<>|]/g, '_')
  return `차량이력카드_${safe}_${pad(now.getMonth() + 1)}${pad(now.getDate())}-${pad(now.getHours())}${pad(now.getMinutes())}.csv`
}
