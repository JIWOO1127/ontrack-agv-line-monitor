// 투입 계획 CSV 양식 (interface.md §4 "투입 계획 검증 규칙": 기준정보 투입 계획 시트와 같은 열)
// 예시 값 모양은 기준정보 production_plan 시트를 따른다 (planned_start 'HH:MM:SS', priority '보통').

export const PLAN_COLUMNS = ['plan_id', 'seq', 'spec', 'qty', 'planned_start', 'priority', 'note']
export const TEMPLATE_FILENAME = '투입계획_양식.csv'
const BOM = '﻿' // 엑셀이 UTF-8로 알아보게

// 계획 ID 예: PLAN-261116-01 (한국 날짜)
export function examplePlanId(now = Date.now()) {
  const d = new Date(now + 9 * 3600 * 1000)
  const yymmdd = `${String(d.getUTCFullYear()).slice(2)}${String(d.getUTCMonth() + 1).padStart(2, '0')}${String(d.getUTCDate()).padStart(2, '0')}`
  return `PLAN-${yymmdd}-01`
}

// 열 이름 + 예시 2행, 줄 끝 CRLF, 앞에 BOM
export function planTemplateCsv(now = Date.now()) {
  const id = examplePlanId(now)
  const lines = [
    PLAN_COLUMNS.join(','),
    `${id},1,CARGO,6,09:00:00,보통,예시 행 - 지우고 쓰세요`,
    `${id},2,PASSENGER,2,09:12:00,보통,`,
  ]
  return BOM + lines.join('\r\n') + '\r\n'
}

// 브라우저에서 글자 파일 내려받기 (API 호출 아님)
export function downloadText(filename, text, type = 'text/csv;charset=utf-8') {
  const blob = new Blob([text], { type })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = filename
  document.body.appendChild(a)
  a.click()
  a.remove()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}

// 업로드 결과 또는 오류(ApiError) → 화면에 그릴 검증 결과 하나로
// 서버는 틀린 계획을 400 PLAN_INVALID + errors로 돌려줄 수 있다 (interface.md §6). 그것도 표로 보인다.
export function toCheck(resultOrError) {
  const r = resultOrError
  if (
    r &&
    Array.isArray(r.errors) &&
    (r.code === 'PLAN_INVALID' || r.status === 400) &&
    !('ok' in r)
  ) {
    return {
      ok: false,
      planId: null,
      rowCount: null,
      errors: r.errors,
      duplicate: false,
      message: r.message || '',
    }
  }
  if (r && typeof r === 'object' && 'ok' in r) {
    return {
      ok: !!r.ok,
      planId: r.planId ?? null,
      rowCount: r.rowCount ?? null,
      errors: Array.isArray(r.errors) ? r.errors : [],
      duplicate: !!r.duplicate,
      message: r.message || '',
    }
  }
  return null
}

// CSV 파일인지 (이름 또는 형식으로)
export function isCsvFile(file) {
  if (!file) return false
  return /\.csv$/i.test(file.name || '') || file.type === 'text/csv'
}
