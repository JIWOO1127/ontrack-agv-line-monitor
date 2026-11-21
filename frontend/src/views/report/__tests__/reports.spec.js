import { afterAll, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { strFromU8, unzipSync } from 'fflate'

// 원천 조회는 기본으로 진짜(가짜 모드 발생기)를 쓰고, 시험마다 한 번씩만 바꿔 끼운다
const api = vi.hoisted(() => ({ real: null }))
vi.mock('@/api/report', async (orig) => {
  const m = await orig()
  api.real = m.fetchReportSources
  return {
    ...m,
    fetchReportSources: vi.fn((...a) => api.real(...a)),
    requestInterpretation: vi.fn(),
  }
})

import { fetchReportSources, requestInterpretation } from '@/api/report'
import ReportShell from '../ReportShell.vue'

const router = () =>
  createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/report', name: 'report', component: { template: '<div />' } }],
  })

async function mountType(type, over) {
  if (over) fetchReportSources.mockImplementationOnce(over)
  const r = router()
  await r.push('/report')
  const w = mount(ReportShell, { props: { type }, global: { plugins: [r] } })
  // 가짜 모드 발생기와 기준정보를 읽는 동안은 보고서가 없다 → 머리 줄(meta)이 나올 때까지 기다린다
  await vi.waitFor(() => expect(w.find('[data-test=meta]').exists()).toBe(true), { timeout: 8000 })
  await flushPromises()
  return w
}

// 실제 원천을 한 번 받은 뒤 일부를 실패로 바꾼다
const failing = (keys) => async (opts) => {
  const data = await api.real(opts)
  for (const k of keys) data.sources[k] = { ok: false, error: '503 서버 오류' }
  return data
}

// 내려받기 파일(.docx)을 가로채서 안의 본문 글을 꺼낸다 (실제 파일은 저장되지 않는다)
const grabbed = { blob: null, name: null }
const readBlob = (blob) =>
  new Promise((resolve, reject) => {
    const fr = new FileReader()
    fr.onload = () => resolve(fr.result)
    fr.onerror = reject
    fr.readAsArrayBuffer(blob)
  })
async function downloadDocx(w) {
  await w.get('[data-test=export-docx]').trigger('click')
  await vi.waitFor(() => expect(grabbed.blob).not.toBeNull(), { timeout: 8000 })
  const xml = strFromU8(
    unzipSync(new Uint8Array(await readBlob(grabbed.blob)))['word/document.xml'],
  )
  const text = [...xml.matchAll(/<w:t(?: [^>]*)?>([^<]*)<\/w:t>/g)].map((m) => m[1]).join('')
  return { name: grabbed.name, xml, text }
}

// 교대 보고서의 기본 기간(주간조 08~16시)은 KST 0~8시에는 아직 시작 전이라 보고서가 나오지 않는다.
// 시험이 도는 시각(밤 CI)에 따라 결과가 바뀌지 않게 Date 만 낮 12시(KST)로 고정한다(타이머는 진짜 그대로).
beforeAll(() => {
  vi.useFakeTimers({ toFake: ['Date'] })
  vi.setSystemTime(new Date('2026-11-21T12:00:00+09:00'))
})
afterAll(() => {
  vi.useRealTimers()
})

describe('보고서 종류 4종 (가짜 모드 렌더)', () => {
  beforeEach(() => {
    fetchReportSources.mockClear()
    grabbed.blob = null
    grabbed.name = null
    URL.createObjectURL = vi.fn((b) => {
      grabbed.blob = b
      return 'blob:test'
    })
    URL.revokeObjectURL = vi.fn()
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function () {
      grabbed.name = this.download
    })
    requestInterpretation.mockReset()
  })

  it('종류 탭이 5개 보이고 지금 종류가 표시된다', async () => {
    const w = await mountType('bottleneck')
    expect(w.findAll('[data-test=type-tabs] a').map((a) => a.text())).toEqual([
      '관제 근무 정리',
      '공정 병목',
      '일일 실적',
      '교대 인수인계',
      '공정 품질',
    ])
    expect(w.get('[data-test=tab-bottleneck]').attributes('aria-current')).toBe('page')
    expect(w.get('h1').text()).toBe('공정 병목')
  })

  it('공정 병목: 요약 칸·열지도·누적 막대·부하율·AI 해석·출처를 그린다', async () => {
    const w = await mountType('bottleneck')
    expect(fetchReportSources).toHaveBeenCalledWith({ keys: ['vehicles', 'master'] })
    const tileKeys = ['worst', 'avg', 'queue', 'load', 'share']
    expect(tileKeys.filter((k) => !w.find(`[data-test=tile-${k}]`).exists())).toEqual([])
    expect(
      w.find('[data-test=heatmap]').exists() || w.text().includes('대기 기록이 없습니다'),
    ).toBe(true)
    expect(w.text()).toContain('공정별 부하율')
    expect(w.text()).toContain('가장 오래 기다린 차량')
    expect(w.find('[data-test=ai]').exists()).toBe(true)
    expect(w.find('[data-test=limits]').exists()).toBe(true)
    // 그림마다 표 보기 단추
    expect(w.findAll('[data-test=table-toggle]').length).toBeGreaterThanOrEqual(3)
  })

  it('일일 실적: 기본 기간은 오늘, 요약 칸 5개와 시간대별 표', async () => {
    const w = await mountType('daily')
    expect(w.get('[data-test=meta]').text()).toContain('오늘')
    const tileKeys = ['done', 'plan', 'perHour', 'lead', 'rework']
    expect(tileKeys.filter((k) => !w.find(`[data-test=tile-${k}]`).exists())).toEqual([])
    expect(w.text()).toContain('계획 → 투입 → 완료')
    expect(w.text()).toContain('사양별 완료')
  })

  it('교대 인수인계: 기간 고르기는 교대 구간, 라인 그림·경보·배터리·재고·설비 칸', async () => {
    const w = await mountType('shift')
    const labels = w.findAll('fieldset.presets label').map((l) => l.text())
    expect(labels).toEqual(['오늘 주간조 08:00 ~ 16:00', '오늘 야간조 16:00 ~ 24:00', '직접 입력'])
    const tileKeys = ['done', 'wip', 'alerts', 'down', 'kit']
    expect(tileKeys.filter((k) => !w.find(`[data-test=tile-${k}]`).exists())).toEqual([])
    expect(w.find('[data-test=sec-line]').exists()).toBe(true)
    expect(w.find('[data-test=sec-alerts]').exists()).toBe(true)
    expect(w.find('[data-test=sec-equipment]').exists()).toBe(true)
    expect(w.find('[data-test=sec-memo]').exists()).toBe(true)
    expect(w.find('[data-test=sec-check]').exists()).toBe(true)
  })

  it('공정 품질: 요약 칸 5개, 파레토·NG율·시간대별·열지도 카드', async () => {
    const w = await mountType('quality')
    const tileKeys = ['first', 'ng', 'rework', 'top', 'delta']
    expect(tileKeys.filter((k) => !w.find(`[data-test=tile-${k}]`).exists())).toEqual([])
    expect(w.text()).toContain('NG 사유별 비중과 누적')
    expect(w.text()).toContain('판정 공정별 NG율')
    expect(w.text()).toContain('사양별 NG 사유')
    expect(w.find('[data-test=rework-table]').exists()).toBe(true)
  })

  it('표 보기를 누르면 그림 대신 표가 나온다', async () => {
    const w = await mountType('bottleneck')
    const first = w.findAll('[data-test=chart-frame]')[0]
    await first.get('[data-test=table-toggle]').trigger('click')
    expect(first.find('[data-test=chart-table]').exists()).toBe(true)
  })

  it('원천이 실패하면 알리고 그 칸만 조회 실패 (부분 응답)', async () => {
    const w = await mountType('shift', failing(['kitStocks', 'agvs']))
    expect(w.get('[data-test=partial]').text()).toContain('키트 재고')
    expect(w.get('[data-test=tile-kit]').text()).toContain('조회 실패')
    expect(w.find('[data-test=tile-alerts]').text()).not.toContain('조회 실패')
  })

  it('차량 원천이 실패하면 공정 병목은 오류를 보이고 그림을 그리지 않는다', async () => {
    const w = await mountType('bottleneck', failing(['vehicles']))
    expect(w.get('[data-test=report-error]').text()).toContain('503')
    expect(w.find('[data-test=heatmap]').exists()).toBe(false)
    // 내려받기는 오류 보고서로도 동작한다
    const { text } = await downloadDocx(w)
    expect(text).toContain('조회 실패')
  })

  it.each([
    ['ops', '관제 근무 정리', 'OPS'],
    ['bottleneck', '공정 병목', 'BTN'],
    ['daily', '일일 실적', 'DLY'],
    ['shift', '교대 인수인계', 'SFT'],
    ['quality', '공정 품질', 'QLT'],
  ])(
    '%s: 결재 문서(.docx)가 만들어진다 (결재란·문서번호·제목·번호 붙은 절·데이터 출처)',
    async (type, title, code) => {
      const w = await mountType(type === 'ops' ? '' : type)
      const { name, text } = await downloadDocx(w)
      expect(name).toMatch(/^ontrack-[a-z]+-\d{8}-\d{4}\.docx$/)
      expect(text).toContain(`${title} 보고서`) // 큰 제목
      expect(text).toMatch(new RegExp(`OT-\\d{8}-\\d{4}-${code}`)) // 문서번호
      for (const w of [
        '결재',
        '기안',
        '검토',
        '승인',
        '문서번호',
        '기안일자',
        '기안부서',
        '기안자',
        '제목',
      ])
        expect(text).toContain(w)
      expect(text).toContain('1. 개요')
      expect(text).toContain('데이터 출처와 한계')
      expect(text).toContain('위와 같이 보고합니다.')
      expect(text).not.toMatch(/\*\*|\| ---|^#{1,6} /m) // Markdown 기호가 남지 않는다
    },
  )

  // 소제목은 명사형으로 쓴다("지금 라인 어디에 몇 대 있나" → "라인 구역별 차량 현황 (지금)").
  // 문장형 끝(…나·…까·…다)이나 조사로 끝나는 제목을 막는다. 부제(small·.st)는 설명이라 제외.
  const SENTENCE_END = /([나까다]|에게|에서|으로)$/
  const headingTexts = (root) =>
    [...root.querySelectorAll('h2, h3, .cf-title')].map((el) => {
      const c = el.cloneNode(true)
      c.querySelectorAll('small, .st').forEach((n) => n.remove())
      return c.textContent.replace(/\s+/g, ' ').trim()
    })

  it.each(['', 'bottleneck', 'daily', 'shift', 'quality'])(
    '화면 소제목은 명사형이다 (type=%s)',
    async (type) => {
      const w = await mountType(type)
      const titles = headingTexts(w.element).filter(Boolean)
      expect(titles.length).toBeGreaterThanOrEqual(4)
      expect(titles.filter((t) => SENTENCE_END.test(t))).toEqual([])
    },
  )

  it.each(['ops', 'bottleneck', 'daily', 'shift', 'quality'])(
    '%s: 문서의 절 제목도 명사형이다',
    async (type) => {
      const w = await mountType(type === 'ops' ? '' : type)
      const { xml } = await downloadDocx(w)
      // 절 제목 문단만 keepNext(다음 줄과 붙임)가 있다
      const heads = [
        ...xml.matchAll(/<w:p>(?:(?!<\/w:p>).)*?<w:keepNext\/>(?:(?!<\/w:p>).)*?<\/w:p>/gs),
      ].map((m) => [...m[0].matchAll(/<w:t(?: [^>]*)?>([^<]*)<\/w:t>/g)].map((t) => t[1]).join(''))
      expect(heads.length).toBeGreaterThanOrEqual(3)
      expect(heads.filter((t) => SENTENCE_END.test(t))).toEqual([])
    },
  )

  it('공정 병목 문서의 공정 이름은 화면 칸용으로 줄이지 않고 전체 이름을 쓴다', async () => {
    const w = await mountType('bottleneck')
    const { text } = await downloadDocx(w)
    // 화면(열지도 칸)에서는 'IN 차체 투입 (바…'로 줄지만 문서에는 기준정보 이름 그대로
    expect(text).toContain('IN 차체 투입 (바디번호 등록)')
    expect(text).toContain('M3 크래시패드·헤드라이닝')
    expect(text).not.toContain('(바…')
  })

  it('교대 메모·인수 확인이 내려받는 문서에 들어간다 (서버에는 보내지 않는다)', async () => {
    const w = await mountType('shift')
    await w.get('[data-test=author]').setValue('관제 요원 0001')
    await w.get('[data-test=memo]').setValue('S1 고장 계속 지켜볼 것')
    const first = w.findAll('[data-test=check]')[0]
    await first.setValue(true)
    const { name, text } = await downloadDocx(w)
    expect(name).toMatch(/^ontrack-shift-\d{8}-\d{4}\.docx$/)
    expect(text).toContain('교대 인수인계 보고서')
    expect(text).toContain('작성자: 관제 요원 0001')
    expect(text).toContain('S1 고장 계속 지켜볼 것')
    expect(text).toContain('☑') // 체크한 항목
    expect(text).toContain('☐') // 체크 안 한 항목
    expect(requestInterpretation).not.toHaveBeenCalled()
  })

  it('제안 버튼을 누르면 메모에 한 줄이 더해진다', async () => {
    const w = await mountType('shift')
    const sug = w.findAll('[data-test=suggestion]')
    if (!sug.length) return // 가짜 데이터에 제안할 사실이 없을 수 있다
    const text = sug[0].text()
    await sug[0].trigger('click')
    expect(w.get('[data-test=memo]').element.value).toContain(`- ${text}`)
  })

  it('종류를 바꾸면 교대 메모는 비워진다', async () => {
    const w = await mountType('shift')
    await w.get('[data-test=memo]').setValue('메모')
    await w.setProps({ type: 'quality' })
    await flushPromises()
    expect(w.find('[data-test=memo]').exists()).toBe(false)
    await w.setProps({ type: 'shift' })
    await vi.waitFor(() => expect(w.find('[data-test=memo]').exists()).toBe(true), {
      timeout: 8000,
    })
    expect(w.get('[data-test=memo]').element.value).toBe('')
  })

  it('종류마다 AI 해석 요약 모양이 다르고 차체 번호는 없다', async () => {
    requestInterpretation.mockResolvedValue({
      model: 'm',
      text: '해석',
      generatedAt: 1,
      unverifiedNumbers: [],
    })
    for (const [type, key] of [
      ['bottleneck', 'bottleneck'],
      ['daily', 'daily'],
      ['shift', 'shift'],
      ['quality', 'quality'],
    ]) {
      requestInterpretation.mockClear()
      const w = await mountType(type)
      await w.get('[data-test=ai-run]').trigger('click')
      await flushPromises()
      const summary = requestInterpretation.mock.calls[0][0]
      expect(summary.report).toBe(key)
      expect(JSON.stringify(summary)).not.toMatch(/PV5-\d{6}-\d+/)
      expect(JSON.stringify(summary).length).toBeLessThan(12000) // 서버 한도(MAX_SUMMARY_CHARS)
    }
  })
})
