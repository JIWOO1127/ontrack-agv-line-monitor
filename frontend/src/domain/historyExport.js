// 이력 화면 요약 줄·CSV 내보내기 (T3-49, 목업 07). 순수 함수.
import {
  ALERT_KIND_LABEL,
  ALERT_STATE_LABEL,
  LEVEL_LABEL,
  SPEC_LABEL,
  VEHICLE_STATUS_LABEL,
  label,
  mdhms,
} from '@/components/control/format'
import { EQUIP_EVENT_LABEL, resolveSec, vehicleReworks } from './history'

/* ───────── CSV ───────── */

// 쉼표·따옴표·줄바꿈이 있으면 따옴표로 감싼다. null·undefined는 빈 칸
function cell(v) {
  if (v == null) return ''
  const s = String(v)
  return /[",\r\n]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s
}

// 엑셀이 한글을 깨뜨리지 않게 UTF-8 BOM을 앞에 붙인다
export function toCsv(header, rows) {
  const lines = [header, ...rows].map((r) => r.map(cell).join(','))
  return '﻿' + lines.join('\r\n') + '\r\n'
}

const t = (ms) => (ms == null ? '' : mdhms(ms))

export function alertCsv(list) {
  return toCsv(
    ['단계', '종류', '대상', '상태', '발생', '확인 시각', '확인자', '해제', '해소 시간(초)'],
    (list || []).map((a) => [
      label(LEVEL_LABEL, a.level),
      label(ALERT_KIND_LABEL, a.kind),
      a.target ?? '',
      label(ALERT_STATE_LABEL, a.state),
      t(a.openedAt),
      t(a.ackedAt),
      a.ackedBy ?? '',
      t(a.clearedAt),
      a.state === 'CLEARED' ? (resolveSec(a) ?? '') : '',
    ]),
  )
}

export function vehicleCsv(list) {
  return toCsv(
    [
      '차체 번호',
      '사양',
      '계획 ID',
      '계획 순번',
      '상태',
      '현재 공정',
      '재작업(회)',
      '투입',
      '출고',
    ],
    (list || []).map((v) => [
      v.bodyNo,
      label(SPEC_LABEL, v.spec),
      v.planId ?? '',
      v.planSeq ?? '',
      label(VEHICLE_STATUS_LABEL, v.status),
      v.status === 'DONE' ? '' : (v.currentZone ?? ''),
      vehicleReworks(v),
      t(v.createdAt),
      t(v.finishedAt),
    ]),
  )
}

export function equipEventCsv(rows) {
  return toCsv(
    ['시각', '구역', '설비', '이벤트', '내용'],
    (rows || []).map((r) => [
      t(r.ts),
      r.zoneId ?? '',
      r.equipId,
      EQUIP_EVENT_LABEL[r.type] || r.type,
      r.detail ?? '',
    ]),
  )
}

// 파일 이름: 이력_경보_1117-1032.csv
export function csvName(kind, now = new Date()) {
  const p = (n) => String(n).padStart(2, '0')
  return `이력_${kind}_${p(now.getMonth() + 1)}${p(now.getDate())}-${p(now.getHours())}${p(now.getMinutes())}.csv`
}

/* ───────── 요약 줄 ───────── */

const sameDay = (ms, now) => {
  if (ms == null) return false
  const a = new Date(ms)
  const b = new Date(now)
  return (
    a.getFullYear() === b.getFullYear() &&
    a.getMonth() === b.getMonth() &&
    a.getDate() === b.getDate()
  )
}

// 오늘 기준 요약. 서버가 주는 범위(열린 경보 + 최근 해제 50건, 차량 전체) 안에서 센다
export function historySummary(alerts, vehicles, now = Date.now()) {
  const al = (alerts || []).filter((a) => sameDay(a.openedAt, now))
  const vs = (vehicles || []).filter((v) => sameDay(v.createdAt, now) || sameDay(v.finishedAt, now))
  return {
    alerts: al.length,
    critical: al.filter((a) => a.level === 'CRITICAL').length,
    warning: al.filter((a) => a.level === 'WARNING').length,
    // 미확인: 오늘 것만이 아니라 지금 열려 있고 아무도 확인하지 않은 것 전부
    unacked: (alerts || []).filter((a) => a.state === 'OPEN' && a.ackedAt == null).length,
    done: vs.filter((v) => v.status === 'DONE' && sameDay(v.finishedAt, now)).length,
    inProgress: (vehicles || []).filter((v) => v.status !== 'DONE').length,
    reworked: vs.filter((v) => vehicleReworks(v) > 0).length,
  }
}
