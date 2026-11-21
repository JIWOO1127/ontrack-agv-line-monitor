import { describe, expect, it } from 'vitest'
import { buildReport } from '../report'
import { reportFileName, reportToMarkdown } from '../reportMarkdown'
import { mapAlert, mapEquipment, mapVehicle } from '@/api/mappers'

const NOW = Date.parse('2026-11-18T10:30:00+09:00')
const period = { from: NOW - 3600_000, to: NOW, label: '최근 1시간' }
const t = (hm) => `2026-11-18T${hm}:00+09:00`
const base = (over = {}) => ({
  fetchedAt: NOW,
  sources: {
    alerts: { ok: true, items: [] },
    equipments: { ok: true, items: [] },
    vehicles: { ok: true, items: [] },
    ...over,
  },
})

// 실제 매퍼를 거친 입력
const alerts = [
  mapAlert({
    id: 1,
    type: 'EQUIP_FAULT',
    level: 'CRITICAL',
    status: 'OPEN',
    target: 'S2-EQ1',
    opened_at: t('09:40'),
  }),
  mapAlert({
    id: 2,
    type: 'EQUIP_FAULT',
    level: 'WARNING',
    status: 'CLEARED',
    target: 'S2-EQ1',
    opened_at: t('10:05'),
    acked_at: t('10:06'),
    cleared_at: t('10:15'),
  }),
  mapAlert({
    id: 3,
    type: 'COMM_LOST',
    level: 'WARNING',
    status: 'ACKED',
    target: 'AGV-B01',
    opened_at: t('08:00'),
  }),
]
const equip = mapEquipment({
  equip_id: 'S2-EQ1',
  zone_id: 'S2',
  state: 'RUN',
  recent_events: [
    { from: null, to: 'RUN', at: t('09:00') },
    { from: 'RUN', to: 'FAULT', at: t('09:50') },
    { from: 'FAULT', to: 'RUN', at: t('10:00') },
  ],
})
const vehicle = (no, created, done) =>
  mapVehicle({
    body_no: no,
    spec: 'CARGO',
    status: 'DONE',
    registered_at: t(created),
    completed_at: t(done),
    steps: [
      {
        step_id: 'S2',
        round: 1,
        arrived_at: t(created),
        started_at: t(created),
        ended_at: t(done),
        result: 'OK',
      },
    ],
  })
const vehicles = [
  vehicle('PV5-261118-0001', '09:40', '10:00'),
  vehicle('PV5-261118-0002', '09:41', '10:02'),
  vehicle('PV5-261118-0003', '09:42', '10:04'),
  vehicle('PV5-261118-0004', '09:43', '10:05'),
  vehicle('PV5-261118-0005', '09:44', '10:06'),
  vehicle('PV5-261118-0006', '09:31', '10:28'), // 57분: 이상치
]
const full = () =>
  buildReport(
    base({
      alerts: { ok: true, items: alerts },
      equipments: { ok: true, items: [equip] },
      vehicles: { ok: true, items: vehicles },
    }),
    period,
  )

describe('관제 근무 정리 Markdown', () => {
  it('머리: 제목·조회 범위·생성 시각·데이터 최신 시각, 빈 데이터면 요약 없음과 AI 만들지 않음', () => {
    const md = reportToMarkdown(buildReport(base(), period))
    expect(md.startsWith('# OnTrack 관제 근무 정리\n')).toBe(true)
    expect(md).toContain(
      '- 조회 범위: 2026-11-18 09:30 ~ 2026-11-18 10:30 (KST, 최근 1시간, 끝 시각 제외)',
    )
    expect(md).toContain('- 생성 시각: 2026-11-18 10:30 (KST)')
    expect(md).toContain('- 데이터 최신 시각: - (KST)')
    expect(md).toContain('- 기간 안에 요약할 수 있는 수치가 없습니다.')
    expect(md).toMatch(/## AI 해석 \(검토용 초안\)\n\n- 만들지 않았습니다\./)
    expect(md).toContain('## 데이터 출처와 한계')
    expect(md).toContain('| 차량 GET /api/vehicles | 정상 | 0 |')
    expect(md).not.toContain('가짜 모드')
  })

  it('경보 섹션: 발생·위험·시간당·반복 상위·확인까지·오래 열린 경보가 buildReport와 같다', () => {
    const r = full()
    const al = r.sections.alerts
    const md = reportToMarkdown(r)
    expect(md).toContain(`- 발생 ${al.count}건 (위험 ${al.critical}건), 시간당 ${al.perHour}건`)
    expect(md).toContain('| 설비 고장 | S2-EQ1 | 2 | 100% | 100% |')
    expect(md).toContain(`- 지금 미확인 ${al.unackedNow}건 (조회 시점 값)`)
    expect(md).toContain('- 확인까지: 중앙값 60초')
    // 08:00에 열린 통신 끊김(ACKED)은 기간 밖이지만 지금도 열려 있어 '오래 열린 경보'
    expect(md).toContain('| 통신 끊김 | AGV-B01 | 주의 | 확인함 | 150분 |')
    for (const h of al.hourly) expect(md).toContain(`| ${h.count} |`)
  })

  it('설비·차량 흐름 섹션: 정지 상위·리드타임·이상치·공정 머문 시간', () => {
    const r = full()
    const { equipment: eq, flow: fl } = r.sections
    const md = reportToMarkdown(r)
    expect(md).toContain(
      `- 고장 정지 합계 ${eq.downTotalMin}분, ${eq.downEquip}대, ${eq.downCount}회`,
    )
    expect(md).toContain('| S2-EQ1 | S2 | 10분 | 1 | 100% | 100% |')
    expect(md).toContain(`- 완료 ${fl.completed}대`)
    expect(md).toContain(`중앙값 ${fl.lead.median}분`)
    expect(fl.outliers.length).toBeGreaterThan(0)
    expect(md).toContain(`| PV5-261118-0006 | 카고 | ${fl.outliers[0].min}분 |`)
    expect(md).toContain(`울타리 ${fl.fenceMin}분 초과`)
    expect(md).toContain(`| S2 | ${fl.steps[0].median}분 |`)
    for (const b of fl.histogram) expect(md).toContain(`| ${b.from}~${b.to} | ${b.count} |`)
  })

  it('조회 실패한 원천은 그 섹션에 조회 실패만 쓰고 출처 표에 적는다, 가짜 모드 표시', () => {
    const r = buildReport(base({ vehicles: { ok: false, error: '끊김' } }), period)
    const md = reportToMarkdown(r, { mode: 'fake' })
    expect(md).toMatch(/## 차량 흐름\n\n상태: 조회 실패\n조회 실패: 끊김\n\n## AI/)
    expect(md).toContain('| 차량 GET /api/vehicles | 실패: 끊김 | - |')
    expect(md).toContain('가짜 모드')
  })

  it('AI 해석이 있으면 모델·생성 시각·문장 그대로, 실패면 이유', () => {
    const r = buildReport(base(), period)
    const ok = reportToMarkdown(r, {
      ai: {
        status: 'ok',
        model: 'llama3.2:latest',
        text: '운영상 의미: 모델 문장',
        generatedAt: NOW,
        unverifiedNumbers: ['7'],
      },
    })
    expect(ok).toContain('> 모델 llama3.2:latest · 생성 2026-11-18 10:30 (KST)')
    expect(ok).toContain('\n운영상 의미: 모델 문장\n')
    expect(ok).toContain('검토가 필요합니다')
    expect(ok).toContain('> 요약에 없는 숫자: 7')
    const bad = reportToMarkdown(r, { ai: { status: 'error', error: '연결 안 됨' } })
    expect(bad).toContain('- 만들지 못했습니다: 연결 안 됨')
  })

  it('파일 이름은 생성 시각(KST), 확장자를 고를 수 있다(기본 md)', () => {
    const r = buildReport(base(), period)
    expect(reportFileName(r)).toBe('ontrack-report-20261118-1030.md')
    expect(reportFileName(r, 'csv')).toBe('ontrack-report-20261118-1030.csv')
    expect(reportFileName(r, 'pdf')).toBe('ontrack-report-20261118-1030.pdf')
  })
})
