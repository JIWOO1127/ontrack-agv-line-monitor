import { beforeEach, describe, expect, it, vi } from 'vitest'
import { config, flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { mapAlert, mapEquipment, mapVehicle } from '@/api/mappers'

// 원천 조회·AI 요청만 가짜로 바꾼다. 집계(domain/report.js)는 진짜를 쓴다
const api = vi.hoisted(() => ({ fetchReportSources: vi.fn(), requestInterpretation: vi.fn() }))
vi.mock('@/api/report', () => api)
// 결재 문서(.docx) 만들기는 가짜로 바꿔 넘겨받은 본문 글만 본다 (문서 내용은 docxExport.spec.js에서 본다)
const docx = vi.hoisted(() => ({ exportReportDocx: vi.fn() }))
vi.mock('@/views/report/docxExport', () => docx)

import ReportView from '../ReportView.vue'

// 보고서 종류가 여럿이라 종류 탭(RouterLink)이 보인다 → 라우터를 설치한다 (단언은 그대로)
config.global.plugins = [
  createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/report', name: 'report', component: { template: '<div />' } }],
  }),
]

const NOW = Date.parse('2026-11-18T10:30:00+09:00')
const iso = (minAgo) => new Date(NOW - minAgo * 60_000).toISOString()

// 서버 응답 모양을 실제 매퍼로 바꾼 값 (기본 기간 '최근 8시간' = 02:30~10:30)
const done = (no, startMinAgo, endMinAgo) =>
  mapVehicle({
    body_no: no,
    spec: 'CARGO',
    status: 'DONE',
    registered_at: iso(startMinAgo),
    completed_at: iso(endMinAgo),
    steps: [
      {
        step_id: 'S2',
        round: 1,
        arrived_at: iso(startMinAgo - 5),
        started_at: iso(startMinAgo - 6),
        ended_at: iso(startMinAgo - 20),
        result: 'OK',
      },
    ],
  })
const alert = (id, minAgo, extra = {}) =>
  mapAlert({
    id,
    type: 'EQUIP_FAULT',
    level: 'CRITICAL',
    status: 'OPEN',
    target: 'S2-EQ1',
    opened_at: iso(minAgo),
    updated_at: iso(minAgo),
    ...extra,
  })
const equip = mapEquipment({
  equip_id: 'S2-EQ1',
  zone_id: 'S2',
  state: 'RUN',
  recent_events: [
    { from: 'RUN', to: 'FAULT', at: iso(60) },
    { from: 'FAULT', to: 'RUN', at: iso(50) },
  ],
})

const sources = (over = {}) => ({
  fetchedAt: NOW,
  sources: {
    alerts: { ok: true, items: [alert('1', 40), alert('2', 20)] },
    equipments: { ok: true, items: [equip] },
    vehicles: {
      ok: true,
      items: [done('PV5-261118-0001', 100, 30), done('PV5-261118-0002', 600, 590)],
    },
    ...over,
  },
})

describe('ReportView (관제 근무 정리)', () => {
  beforeEach(() => {
    api.fetchReportSources.mockReset()
    api.requestInterpretation.mockReset()
    docx.exportReportDocx.mockReset()
    docx.exportReportDocx.mockResolvedValue(undefined)
  })

  it('요약 칸·경보·설비·차량 흐름을 실제 집계로 보여 준다 (기본 최근 8시간)', async () => {
    api.fetchReportSources.mockResolvedValue(sources())
    const w = mount(ReportView)
    await flushPromises()
    expect(api.fetchReportSources).toHaveBeenCalledTimes(1)
    expect(w.get('[data-test=meta]').text()).toContain('2026-11-18 02:30 ~ 2026-11-18 10:30')
    expect(w.get('[data-test=tile-alerts]').text()).toContain('2건')
    expect(w.get('[data-test=tile-open]').text()).toContain('2건') // 지금 미확인
    expect(w.get('[data-test=tile-down]').text()).toContain('10분')
    // 요약 칸 미니 차트: 경보 시간대 막대, 미확인 비율 띠, 설비 막대
    expect(w.find('[data-test=tile-alerts] [data-test=mini-bars]').exists()).toBe(true)
    expect(w.find('[data-test=tile-open] [data-test=mini-stack]').exists()).toBe(true)
    expect(w.find('[data-test=tile-down] [data-test=mini-bars]').exists()).toBe(true)
    expect(w.get('[data-test=tile-ack]').text()).toContain('표본 부족')
    expect(w.get('[data-test=repeat]').text()).toContain('S2-EQ1')
    expect(w.get('[data-test=down-top]').text()).toContain('S2-EQ1')
    // 10시간 전 완료 차량은 기간 밖 → 완료 1대
    expect(w.get('[data-test=sec-flow]').text()).toContain('완료 1대')
    expect(w.get('[data-test=sec-flow]').text()).toContain('표본 부족')
    expect(api.requestInterpretation).not.toHaveBeenCalled() // 누를 때만 부른다
  })

  it('생산 실적·운송 작업·AGV 칸은 없고, 출처와 한계는 접혀 있다', async () => {
    api.fetchReportSources.mockResolvedValue(sources())
    const w = mount(ReportView)
    await flushPromises()
    // 접힌 '데이터 출처와 한계'의 설명 문구는 빼고 본다
    const text = w.text().replace(w.get('[data-test=limits]').text(), '')
    for (const gone of ['운송 작업', '목표 대비', '투입 사양', 'AGV 이벤트'])
      expect(text).not.toContain(gone)
    const limits = w.get('[data-test=limits]')
    expect(limits.element.tagName).toBe('DETAILS')
    expect(limits.attributes('open')).toBeUndefined()
    expect(limits.text()).toContain('3') // 원천별 받은 건수
  })

  it('원천 일부가 실패하면 알리고, 그 칸만 조회 실패', async () => {
    api.fetchReportSources.mockResolvedValue(
      sources({ equipments: { ok: false, error: '서버에 연결할 수 없습니다.' } }),
    )
    const w = mount(ReportView)
    await flushPromises()
    expect(w.get('[data-test=partial]').text()).toContain('설비')
    expect(w.get('[data-test=sec-equipment]').text()).toContain('서버에 연결할 수 없습니다.')
    expect(w.get('[data-test=tile-down]').text()).toContain('조회 실패')
    expect(w.get('[data-test=tile-alerts]').text()).toContain('2건')
  })

  it('직접 입력 기간이 틀리면 오류를 보이고 보고서를 바꾸지 않는다', async () => {
    api.fetchReportSources.mockResolvedValue(sources())
    const w = mount(ReportView)
    await flushPromises()
    await w.get('input[value=custom]').setValue(true)
    await w.get('[data-test=from]').setValue('2026-11-18T10:00')
    await w.get('[data-test=to]').setValue('2026-11-18T09:00')
    await w.get('form').trigger('submit')
    await flushPromises()
    expect(w.get('[data-test=period-error]').text()).toContain('앞이어야')
    expect(w.get('[data-test=meta]').text()).toContain('최근 8시간')
  })

  it('AI 해석: 식별자 없는 요약을 보내고, 서버 문장·모델을 보여 주며 내려받기에도 넣는다', async () => {
    api.fetchReportSources.mockResolvedValue(sources())
    api.requestInterpretation.mockResolvedValue({
      model: 'llama3.2:latest',
      text: '운영상 의미: 모델이 만든 문장',
      generatedAt: NOW,
      unverifiedNumbers: ['4.2'],
    })
    const w = mount(ReportView)
    await flushPromises()
    await w.get('[data-test=ai-run]').trigger('click')
    await flushPromises()
    const summary = JSON.stringify(api.requestInterpretation.mock.calls[0][0])
    expect(summary).not.toContain('PV5-261118')
    expect(summary).not.toContain('S2-EQ1')
    expect(w.get('[data-test=ai-text]').text()).toBe('운영상 의미: 모델이 만든 문장')
    expect(w.get('[data-test=ai-meta]').text()).toContain('llama3.2:latest')
    expect(w.get('[data-test=ai-unverified]').text()).toContain('4.2')
    await w.get('[data-test=export-docx]').trigger('click')
    await flushPromises()
    const arg = docx.exportReportDocx.mock.calls[0][0]
    expect(arg.fileName).toBe('ontrack-report-20261118-1030.docx')
    expect(arg.title).toBe('관제 근무 정리')
    expect(arg.docCode).toBe('OPS')
    expect(arg.markdown).toContain('운영상 의미: 모델이 만든 문장')
    expect(arg.markdown).toContain('요약에 없는 숫자: 4.2')
  })

  it('AI 해석 실패: 오류를 알리고 집계·내려받기는 그대로', async () => {
    api.fetchReportSources.mockResolvedValue(sources())
    api.requestInterpretation.mockRejectedValue(new Error('AI 해석 서버에 연결하지 못했습니다.'))
    const w = mount(ReportView)
    await flushPromises()
    await w.get('[data-test=ai-run]').trigger('click')
    await flushPromises()
    expect(w.get('[data-test=ai-error]').text()).toContain('연결하지 못했습니다')
    expect(w.find('[data-test=ai-text]').exists()).toBe(false)
    expect(w.get('[data-test=tile-alerts]').text()).toContain('2건')
    await w.get('[data-test=export-docx]').trigger('click')
    await flushPromises()
    expect(docx.exportReportDocx.mock.calls[0][0].markdown).toContain(
      '- 만들지 못했습니다: AI 해석 서버에 연결하지 못했습니다.',
    )
  })

  it('보고서를 다시 만들면 옛 AI 해석은 지운다', async () => {
    api.fetchReportSources.mockResolvedValue(sources())
    api.requestInterpretation.mockResolvedValue({ model: 'm', text: '옛 문장', generatedAt: NOW })
    const w = mount(ReportView)
    await flushPromises()
    await w.get('[data-test=ai-run]').trigger('click')
    await flushPromises()
    expect(w.find('[data-test=ai-text]').exists()).toBe(true)
    await w.get('form').trigger('submit')
    await flushPromises()
    expect(w.find('[data-test=ai-text]').exists()).toBe(false)
  })
})
