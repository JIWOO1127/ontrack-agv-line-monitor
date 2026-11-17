// 투입 계획 화면 제목 옆 요약 (T3-38, 목업 작업지시서 머리줄).
// 서버가 진행률(released·done)을 아직 보내지 않으면(null) 그 칸은 null → 화면이 '—'.

// plans: mapPlanItem 목록 → { released, inProgress, validated, total, input, done }
export function planSummary(plans) {
  const list = (plans || []).filter(Boolean)
  const rel = list.filter((p) => p.status === 'RELEASED' || p.status === 'DONE')
  const sumOrNull = (key) =>
    rel.length && rel.every((p) => Number.isFinite(p[key]))
      ? rel.reduce((s, p) => s + p[key], 0)
      : null
  const done = sumOrNull('done')
  return {
    released: rel.length,
    // 진행 중: 발행됐고 아직 다 끝나지 않은 것. 완료 수를 모르면 발행된 것 = 진행 중으로 본다
    inProgress: rel.filter(
      (p) =>
        p.status !== 'DONE' && !(Number.isFinite(p.done) && p.done >= (p.total ?? 0) && p.total),
    ).length,
    validated: list.filter((p) => p.status === 'VALIDATED').length,
    total: rel.reduce((s, p) => s + (p.total || 0), 0),
    input: sumOrNull('released'),
    done,
  }
}
