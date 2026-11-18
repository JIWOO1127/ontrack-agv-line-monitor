// 계획 목록 CSV (PlanList의 [CSV 내려받기]). 순수 함수.
// 서버 목록은 계획 단위 요약만 준다(항목별 행 없음, docs/api/plans.md). 진행률은 보낼 때만 칸을 넣는다.
import { toCsv } from '@/domain/historyExport'
import { PLAN_STATUS_LABEL, label, mdhms } from '../control/format'

const t = (ms) => (ms == null ? '' : mdhms(ms))

export function planListCsv(plans) {
  const list = plans || []
  const hasProgress = list.some((p) => p.released != null || p.done != null)
  const header = ['계획 ID', '버전', '상태', '대수', '줄 수']
  if (hasProgress) header.push('투입', '완료')
  header.push('올림', '발행')
  const rows = list
    .slice()
    .sort((a, b) => (b.createdAt ?? 0) - (a.createdAt ?? 0))
    .map((p) => {
      const r = [
        p.planId ?? '',
        p.version ?? '',
        label(PLAN_STATUS_LABEL, p.status),
        p.total ?? '',
        p.rowCount ?? '',
      ]
      if (hasProgress) r.push(p.released ?? '', p.done ?? '')
      r.push(t(p.createdAt), t(p.releasedAt))
      return r
    })
  return toCsv(header, rows)
}

export function planCsvName(now = new Date()) {
  const p = (n) => String(n).padStart(2, '0')
  return `투입계획_${p(now.getMonth() + 1)}${p(now.getDate())}-${p(now.getHours())}${p(now.getMinutes())}.csv`
}
