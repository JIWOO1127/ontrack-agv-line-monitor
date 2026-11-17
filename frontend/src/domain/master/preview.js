// 기준정보 미리보기 (T3-40, 목업 FE-MST-01·04). vue 없이 쓰는 순수 모듈.
// - 핵심 수치: 구역·설비·노드·간선·차체 AGV·부품 AGV·사양
// - JSON 파일(팀 docs/design/master-data 형식 {sheet, columns, rows}) → 시트 키 → 지금 기준정보에 덮어 미리보기
import { SHEETS } from './sheetDefs'
import { normalizeSheet } from '@/api/masterData'

const rowsOf = (sheets, k) => (Array.isArray(sheets?.[k]?.rows) ? sheets[k].rows : [])

// layout: buildLayout 결과, sheets: 그 기준정보 → [{ key, label, value }]
export function masterStats(layout, sheets) {
  const fleet = layout?.AGV_FLEET || []
  return [
    { key: 'zones', label: '구역', value: layout?.ZONES?.length ?? 0 },
    { key: 'equipment', label: '설비', value: rowsOf(sheets, 'equipment').length },
    { key: 'nodes', label: '노드', value: layout?.NODES?.length ?? 0 },
    { key: 'edges', label: '간선', value: layout?.EDGES?.length ?? 0 },
    { key: 'bodyAgv', label: '차체 AGV', value: fleet.filter((a) => a.kind === 'BODY').length },
    { key: 'partAgv', label: '부품 AGV', value: fleet.filter((a) => a.kind === 'PART').length },
    { key: 'specs', label: '사양', value: layout?.SPEC_CODES?.length ?? 0 },
  ]
}

// 노드 수 (통로망별) → '노드 38 (차체 18 · 부품 20)'
export function nodeBreakdown(layout) {
  const n = layout?.NODES || []
  const body = n.filter((x) => x.network === 'BODY').length
  return { total: n.length, body, part: n.length - body }
}

// 파일 이름(확장자 뺀 것)이나 시트 이름(한국어)으로 시트 키 찾기. 모르면 null
export function sheetKeyOf(fileName, body) {
  const base = String(fileName || '')
    .split(/[/]/)
    .pop()
    .replace(/\.json$/i, '')
  const keys = Object.values(SHEETS).filter(Boolean)
  if (keys.includes(base)) return base
  const byName = body?.sheet ? SHEETS[body.sheet] : null
  return byName || null
}

// files: [{ name, text }] → { sheets: {키: 시트}, skipped: [{ name, reason }] }
export function parseSheetFiles(files) {
  const sheets = {}
  const skipped = []
  for (const f of files || []) {
    let body
    try {
      body = JSON.parse(f.text)
    } catch {
      skipped.push({ name: f.name, reason: 'JSON이 아닙니다' })
      continue
    }
    const key = sheetKeyOf(f.name, body)
    if (!key) {
      skipped.push({
        name: f.name,
        reason: '어느 시트인지 모릅니다 (파일 이름 = 시트 키, 예: zones.json)',
      })
      continue
    }
    try {
      sheets[key] = normalizeSheet(key, body)
    } catch {
      skipped.push({ name: f.name, reason: '{sheet, columns, rows} 형식이 아닙니다' })
    }
  }
  return { sheets, skipped }
}

// 올린 시트만 바꾸고 나머지는 지금 값 (목업: "일부 시트만 올리면 나머지는 지금 값")
export function mergeSheets(current, uploaded) {
  return { ...current, ...uploaded }
}
