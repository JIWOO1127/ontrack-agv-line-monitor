import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { defineComponent, h } from 'vue'
import { createPinia, setActivePinia } from 'pinia'

// 원천 조회·AI 요청만 가짜로 바꾼다. 틀이 종류를 모른 채 목록의 항목만 쓰는지 본다
const api = vi.hoisted(() => ({ fetchReportSources: vi.fn(), requestInterpretation: vi.fn() }))
vi.mock('@/api/report', () => api)
// 결재 문서(.docx) 만들기도 가짜로 바꾼다 (문서 내용은 docxExport.spec.js에서 본다)
const docx = vi.hoisted(() => ({ exportReportDocx: vi.fn() }))
vi.mock('../docxExport', () => docx)

// 그림 찍기·PDF 만들기는 브라우저 캔버스가 필요해서 가짜로 바꾼다 (복사 준비는 pdfExport.spec.js에서 본다)
const pdf = vi.hoisted(() => ({ exportReportPdf: vi.fn() }))
vi.mock('../pdfExport', () => pdf)

import ReportShell from '../ReportShell.vue'
import { useSessionStore } from '@/stores/session'
import { REPORT_TYPES } from '../reportTypes'
import { routes } from '@/router'

const NOW = Date.parse('2026-11-18T10:30:00+09:00')
const SOURCES = { fetchedAt: NOW, sources: {} }

// 종류 하나를 흉내 내는 항목. 본문은 받은 report의 이름만 보여 준다
function fakeType(id, label) {
  const body = defineComponent({
    props: { report: { type: Object, required: true } },
    setup: (props) => () => h('p', { 'data-test': `body-${id}` }, `${id}:${props.report.name}`),
  })
  return {
    id,
    label,
    title: `${label} 제목`,
    docCode: `T${id}`,
    build: vi.fn((data, period) => ({
      name: id,
      period,
      generatedAt: NOW,
      latestDataAt: NOW,
      coverage: [],
      limits: [`${id} 한계`],
    })),
    forAi: vi.fn((r) => ({ kind: r.name })),
    toMarkdown: vi.fn(() => `# ${id}\n\n- 값 1`),
    fileName: vi.fn((r, ext = 'md') => `${id}.${ext}`),
    body,
  }
}

const router = () =>
  createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/report', name: 'report', component: { template: '<div />' } }],
  })

async function mountShell(props) {
  const r = router()
  await r.push('/report')
  const w = mount(ReportShell, { props, global: { plugins: [r] } })
  await flushPromises()
  return w
}

describe('ReportShell (보고서 공통 틀)', () => {
  let a, b
  beforeEach(() => {
    api.fetchReportSources.mockReset()
    api.requestInterpretation.mockReset()
    docx.exportReportDocx.mockReset()
    docx.exportReportDocx.mockResolvedValue(undefined)
    api.fetchReportSources.mockResolvedValue(SOURCES)
    a = fakeType('aaa', '가 보고서')
    b = fakeType('bbb', '나 보고서')
  })

  it('종류가 하나면 탭을 그리지 않는다 (지금 /report 화면 그대로)', async () => {
    const w = await mountShell({ types: [a] })
    expect(w.find('[data-test=type-tabs]').exists()).toBe(false)
    expect(w.get('h1').text()).toBe('가 보고서 제목')
    expect(w.get('[data-test=body-aaa]').text()).toBe('aaa:aaa')
  })

  it('기본 목록은 근무 정리가 첫째이고, 모르는 type 값은 첫 종류로 본다', async () => {
    expect(REPORT_TYPES.map((t) => t.id)).toEqual([
      'ops',
      'bottleneck',
      'daily',
      'shift',
      'quality',
    ])
    const w = await mountShell({ types: [a, b], type: 'zzz' })
    expect(w.get('h1').text()).toBe('가 보고서 제목')
    expect(w.find('[data-test=body-bbb]').exists()).toBe(false)
  })

  it('종류가 둘 이상이면 탭을 보이고, 고른 종류의 본문·제목을 쓴다', async () => {
    const w = await mountShell({ types: [a, b], type: 'bbb' })
    expect(w.findAll('[data-test=type-tabs] a')).toHaveLength(2)
    expect(w.get('[data-test=tab-bbb]').attributes('aria-current')).toBe('page')
    expect(w.get('[data-test=tab-aaa]').attributes('aria-current')).toBeUndefined()
    // 기본 종류의 탭 주소에는 type 쿼리가 없다
    expect(w.get('[data-test=tab-aaa]').attributes('href')).toBe('/report')
    expect(w.get('[data-test=tab-bbb]').attributes('href')).toBe('/report?type=bbb')
    expect(w.get('h1').text()).toBe('나 보고서 제목')
    expect(w.get('[data-test=body-bbb]').text()).toBe('bbb:bbb')
    expect(b.build).toHaveBeenCalledTimes(1)
    expect(a.build).not.toHaveBeenCalled()
  })

  it('종류를 바꾸면 새로 조회해 만들고, 옛 보고서와 AI 해석은 비운다', async () => {
    api.requestInterpretation.mockResolvedValue({
      model: 'm',
      text: '옛 종류 해석',
      generatedAt: NOW,
    })
    const w = await mountShell({ types: [a, b], type: 'aaa' })
    await w.get('[data-test=ai-run]').trigger('click')
    await flushPromises()
    expect(api.requestInterpretation).toHaveBeenCalledWith({ kind: 'aaa' }, expect.anything())
    expect(w.get('[data-test=ai-text]').text()).toBe('옛 종류 해석')

    await w.setProps({ type: 'bbb' })
    await flushPromises()
    expect(api.fetchReportSources).toHaveBeenCalledTimes(2)
    expect(w.find('[data-test=body-aaa]').exists()).toBe(false)
    expect(w.get('[data-test=body-bbb]').text()).toBe('bbb:bbb')
    expect(w.find('[data-test=ai-text]').exists()).toBe(false)
  })

  it('종류를 바꾼 뒤 늦게 온 옛 조회 결과는 버린다', async () => {
    let releaseFirst
    api.fetchReportSources
      .mockImplementationOnce(() => new Promise((res) => (releaseFirst = res)))
      .mockResolvedValue(SOURCES)
    const w = await mountShell({ types: [a, b], type: 'aaa' })
    await w.setProps({ type: 'bbb' })
    await flushPromises()
    releaseFirst(SOURCES) // 첫 조회가 뒤늦게 끝난다
    await flushPromises()
    expect(a.build).not.toHaveBeenCalled()
    expect(w.find('[data-test=body-aaa]').exists()).toBe(false)
    expect(w.get('[data-test=body-bbb]').exists()).toBe(true)
    expect(w.get('[data-test=run]').attributes('disabled')).toBeUndefined()
  })

  describe('문서 내려받기 (결재 문서 .docx)', () => {
    it('고른 종류의 제목·코드·본문 글·생성 시각·파일 이름(.docx)으로 문서 만들기를 부른다', async () => {
      const w = await mountShell({ types: [a, b], type: 'bbb' })
      await w.get('[data-test=export-docx]').trigger('click')
      await flushPromises()
      expect(b.fileName).toHaveBeenCalledWith(expect.anything(), 'docx')
      expect(b.toMarkdown).toHaveBeenCalledWith(
        expect.anything(),
        expect.objectContaining({ mode: expect.any(String) }),
      )
      expect(docx.exportReportDocx).toHaveBeenCalledTimes(1)
      expect(docx.exportReportDocx).toHaveBeenCalledWith({
        title: '나 보고서 제목',
        docCode: 'Tbbb',
        markdown: '# bbb\n\n- 값 1',
        generatedAt: NOW,
        author: '', // 로그인 정보를 못 읽으면 비워 둔다 (이 시험에는 pinia가 없다)
        fileName: 'bbb.docx',
      })
    })

    it('로그인한 사람의 이름을 기안자로 넘긴다 (사번은 넘기지 않는다)', async () => {
      setActivePinia(createPinia())
      useSessionStore().user = { employeeNo: '20261116', name: '관제 요원 1116', role: 'OPERATOR' }
      const w = await mountShell({ types: [a], type: 'aaa' })
      await w.get('[data-test=export-docx]').trigger('click')
      await flushPromises()
      const arg = docx.exportReportDocx.mock.calls[0][0]
      expect(arg.author).toBe('관제 요원 1116')
      expect(JSON.stringify(arg)).not.toContain('20261116')
      setActivePinia(undefined)
    })

    it('만드는 동안 두 내려받기 버튼을 잠그고 문구를 바꾸며, 끝나면 되돌린다 (두 번 눌러도 한 번만)', async () => {
      let done
      docx.exportReportDocx.mockReturnValue(new Promise((res) => (done = res)))
      const w = await mountShell({ types: [a], type: 'aaa' })
      const btn = () => w.get('[data-test=export-docx]')
      expect(btn().text()).toBe('문서 내려받기 (.docx)')
      await btn().trigger('click')
      expect(btn().attributes('disabled')).toBeDefined()
      expect(w.get('[data-test=export-pdf]').attributes('disabled')).toBeDefined()
      expect(btn().text()).toContain('만드는 중')
      await btn().trigger('click')
      expect(docx.exportReportDocx).toHaveBeenCalledTimes(1)
      done()
      await flushPromises()
      expect(btn().attributes('disabled')).toBeUndefined()
      expect(w.get('[data-test=export-pdf]').attributes('disabled')).toBeUndefined()
      expect(btn().text()).toBe('문서 내려받기 (.docx)')
    })

    it('실패하면 오류를 알리고 버튼을 다시 쓸 수 있게 하며, PDF 내려받기는 그대로 된다', async () => {
      docx.exportReportDocx.mockRejectedValue(new Error('파일을 만들 수 없습니다'))
      const w = await mountShell({ types: [a], type: 'aaa' })
      await w.get('[data-test=export-docx]').trigger('click')
      await flushPromises()
      expect(w.get('[data-test=export-error]').text()).toContain('문서를 만들지 못했습니다')
      expect(w.get('[data-test=export-error]').text()).toContain('파일을 만들 수 없습니다')
      expect(w.get('[data-test=export-docx]').attributes('disabled')).toBeUndefined()
      await w.get('[data-test=export-pdf]').trigger('click')
      await flushPromises()
      expect(pdf.exportReportPdf).toHaveBeenCalledTimes(1)
    })
  })

  it('보고서가 아직 없으면 문서·PDF 버튼은 눌리지 않는다', async () => {
    let release
    api.fetchReportSources.mockReturnValue(new Promise((res) => (release = res)))
    const r = router()
    await r.push('/report')
    const w = mount(ReportShell, { props: { types: [a], type: 'aaa' }, global: { plugins: [r] } })
    expect(w.get('[data-test=export-docx]').attributes('disabled')).toBeDefined()
    expect(w.get('[data-test=export-pdf]').attributes('disabled')).toBeDefined()
    release(SOURCES)
    await flushPromises()
    expect(w.get('[data-test=export-docx]').attributes('disabled')).toBeUndefined()
    expect(w.get('[data-test=export-pdf]').attributes('disabled')).toBeUndefined()
  })

  describe('PDF 내려받기 (화면을 찍어 PDF 파일로)', () => {
    beforeEach(() => {
      pdf.exportReportPdf.mockReset()
      pdf.exportReportPdf.mockResolvedValue(undefined)
      window.print = vi.fn()
    })

    it('머리·본문 칸과 고른 종류의 파일 이름(.pdf)으로 PDF 만들기를 부른다 (인쇄창은 열지 않는다)', async () => {
      const w = await mountShell({ types: [a, b], type: 'bbb' })
      await w.get('[data-test=export-pdf]').trigger('click')
      await flushPromises()
      expect(b.fileName).toHaveBeenCalledWith(expect.anything(), 'pdf')
      expect(pdf.exportReportPdf).toHaveBeenCalledTimes(1)
      const arg = pdf.exportReportPdf.mock.calls[0][0]
      expect(arg.fileName).toBe('bbb.pdf')
      expect(arg.head.classList.contains('page-head')).toBe(true)
      expect(arg.body.classList.contains('rp-body')).toBe(true)
      expect(window.print).not.toHaveBeenCalled()
      expect(docx.exportReportDocx).not.toHaveBeenCalled()
    })

    it('만드는 동안 버튼을 잠그고 문구를 바꾸며, 끝나면 되돌린다 (두 번 눌러도 한 번만)', async () => {
      let done
      pdf.exportReportPdf.mockReturnValue(new Promise((res) => (done = res)))
      const w = await mountShell({ types: [a], type: 'aaa' })
      const btn = () => w.get('[data-test=export-pdf]')
      expect(btn().text()).toBe('PDF 내려받기')
      await btn().trigger('click')
      expect(btn().attributes('disabled')).toBeDefined()
      expect(btn().text()).toContain('만드는 중')
      await btn().trigger('click')
      expect(pdf.exportReportPdf).toHaveBeenCalledTimes(1)
      done()
      await flushPromises()
      expect(btn().attributes('disabled')).toBeUndefined()
      expect(btn().text()).toBe('PDF 내려받기')
    })

    it('실패하면 오류를 알리고 버튼을 다시 쓸 수 있게 하며, 문서 내려받기는 그대로 된다', async () => {
      pdf.exportReportPdf.mockRejectedValue(new Error('캔버스가 너무 큽니다'))
      const w = await mountShell({ types: [a], type: 'aaa' })
      await w.get('[data-test=export-pdf]').trigger('click')
      await flushPromises()
      expect(w.get('[data-test=export-error]').text()).toContain('PDF를 만들지 못했습니다')
      expect(w.get('[data-test=export-error]').text()).toContain('캔버스가 너무 큽니다')
      expect(w.get('[data-test=export-pdf]').attributes('disabled')).toBeUndefined()
      await w.get('[data-test=export-docx]').trigger('click')
      await flushPromises()
      expect(docx.exportReportDocx).toHaveBeenCalledTimes(1)
    })

    it('다시 만들면 앞의 오류 문구는 지운다', async () => {
      pdf.exportReportPdf.mockRejectedValueOnce(new Error('실패'))
      const w = await mountShell({ types: [a], type: 'aaa' })
      await w.get('[data-test=export-pdf]').trigger('click')
      await flushPromises()
      expect(w.find('[data-test=export-error]').exists()).toBe(true)
      await w.get('[data-test=export-pdf]').trigger('click')
      await flushPromises()
      expect(w.find('[data-test=export-error]').exists()).toBe(false)
    })

    it('AI 해석을 만들기 전에는 인쇄·PDF에서 그 칸을 빼도록 표시하고, 만들면 포함한다', async () => {
      api.requestInterpretation.mockResolvedValue({ model: 'm', text: '문장', generatedAt: NOW })
      const w = await mountShell({ types: [a], type: 'aaa' })
      expect(w.get('[data-test=ai]').classes()).toContain('rp-noprint')
      await w.get('[data-test=ai-run]').trigger('click')
      await flushPromises()
      expect(w.get('[data-test=ai]').classes()).not.toContain('rp-noprint')
    })
  })

  it('원천 일부가 실패하면 틀이 알리고 본문은 그대로 그린다', async () => {
    b.build.mockReturnValue({
      name: 'bbb',
      period: {},
      coverage: [{ key: 'x', label: '경보', ok: false, error: '503' }],
      limits: [],
    })
    const w = await mountShell({ types: [b] })
    expect(w.get('[data-test=partial]').text()).toContain('경보')
    expect(w.get('[data-test=body-bbb]').exists()).toBe(true)
  })

  it('라우터는 ?type= 를 문자열로만 넘기고, 없으면 빈 값 (기본 종류)', () => {
    const route = routes.find((r) => r.name === 'report')
    expect(route.props({ query: { type: 'bottleneck' } })).toEqual({ type: 'bottleneck' })
    expect(route.props({ query: {} })).toEqual({ type: '' })
    // ?type=a&type=b 처럼 배열로 와도 깨지지 않는다
    expect(route.props({ query: { type: ['a', 'b'] } })).toEqual({ type: '' })
  })
})
