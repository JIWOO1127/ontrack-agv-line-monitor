// 운송 작업 이력 (T3-51, 목업 07 '운송 작업' 탭). 순수 함수.
// 서버 GET /api/tasks는 진행 중 task 전부 + 끝난 지 30분 안의 task만 준다(docs/api/tracking.md).
// 그보다 오래된 기록은 서버 이력 API가 생기면 붙인다.
import {
  ASSIGN_REASON_LABEL,
  LEG_LABEL,
  TASK_STATUS_LABEL,
  TASK_TYPE_LABEL,
  label,
  mdhms,
} from '@/components/control/format'
import { toCsv } from './historyExport'

export const DONE_TASK = new Set(['COMPLETED', 'CANCELLED', 'FAILED'])

// 최근 갱신 순
export function sortTasks(list) {
  return [...(list || [])].sort(
    (a, b) => (b.updatedAt ?? 0) - (a.updatedAt ?? 0) || String(a.taskId).localeCompare(b.taskId),
  )
}

/** filter: { group: ''|'open'|'done'|'blocked', type, text } */
export function filterTasks(list, filter = {}) {
  const q = String(filter.text || '')
    .trim()
    .toLowerCase()
  return (list || []).filter((t) => {
    if (filter.group === 'open' && DONE_TASK.has(t.status)) return false
    if (filter.group === 'done' && !DONE_TASK.has(t.status)) return false
    if (filter.group === 'blocked' && t.status !== 'BLOCKED') return false
    if (filter.type && t.type !== filter.type) return false
    if (!q) return true
    return [t.taskId, t.bodyNo, t.agvId, t.fromStation, t.toStation, t.planId]
      .filter(Boolean)
      .some((v) => String(v).toLowerCase().includes(q))
  })
}

// 위 요약: 전체 · 진행 중 · 완료 · 막힘 · 재배정
export function taskSummary(list) {
  const all = list || []
  return {
    total: all.length,
    open: all.filter((t) => !DONE_TASK.has(t.status)).length,
    done: all.filter((t) => t.status === 'COMPLETED').length,
    blocked: all.filter((t) => t.status === 'BLOCKED').length,
    reassigned: all.filter((t) => String(t.assignment?.reason || '').startsWith('REASSIGN')).length,
  }
}

export function assignText(t) {
  const a = t?.assignment
  if (!a?.reason) return ''
  const r = label(ASSIGN_REASON_LABEL, a.reason)
  return a.prevAgvId ? `${r} (${a.prevAgvId} → ${a.agvId ?? '?'})` : r
}

export function taskCsv(list) {
  return toCsv(
    [
      'task',
      '종류',
      '차체',
      '구간',
      '상태',
      '출발',
      '도착',
      'AGV',
      '배정 이유',
      '막힘 이유',
      '갱신',
    ],
    (list || []).map((t) => [
      t.taskId,
      label(TASK_TYPE_LABEL, t.type),
      t.bodyNo ?? '',
      t.leg ? LEG_LABEL[t.leg] : '',
      label(TASK_STATUS_LABEL, t.status),
      t.fromStation ?? '',
      t.toStation ?? '',
      t.agvId ?? '',
      assignText(t),
      t.blockCause ?? '',
      t.updatedAt == null ? '' : mdhms(t.updatedAt),
    ]),
  )
}
