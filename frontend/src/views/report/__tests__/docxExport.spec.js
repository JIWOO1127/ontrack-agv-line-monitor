// 보고서 문서(.docx) 내려받기 (T3-99): 결재 문서(기안문) 틀로 만든 파일의 내용을 본다.
// .docx는 zip이라 풀어서 word/document.xml 글을 확인한다 (fflate는 jspdf가 이미 쓰는 압축 해제 도구).
import { afterEach, describe, expect, it, vi } from 'vitest'
import { strFromU8, unzipSync } from 'fflate'
import { columnWidths, createReportDocx, downloadBlob, docNumber } from '../docxExport'

const MD = [
  '# OnTrack 공정 병목',
  '',
  '- 조회 범위: 2026-11-21 04:30 ~ 2026-11-21 12:30 (KST, 최근 8시간, 끝 시각 제외)',
  '- 생성 시각: 2026-11-21 12:30 (KST)',
  '- 데이터: **가짜 모드** (화면 시험용 발생기, 실제 운영 값 아님)',
  '',
  '## 요약',
  '',
  '- 평균 대기가 가장 긴 공정은 M1 도어 탈거(0분, 6건)입니다.',
  '- 부하율 최고: M1 도어 탈거 86.1%',
  '',
  '## 공정별 부하율',
  '',
  '### 표',
  '',
  '| 공정 | 부하율(%) | 계산 |',
  '| --- | ---: | --- |',
  '| M1 도어 탈거 | 86.1 | 200대 × 124초 |',
  '| M2 & 와이어링 <확인> | 85.7 | 199대 × 124초 |',
  '',
  '## 인수 확인',
  '',
  '- [x] 확인한 차량 12대',
  '- [ ] 배터리 확인',
  '',
  '## AI 해석 (검토용 초안)',
  '',
  '> 서버의 로컬 모델이 만든 문장입니다.',
  '',
  '본문 문장입니다.',
].join('\n')

const params = (over = {}) => ({
  title: '공정 병목',
  docCode: 'BTN',
  markdown: MD,
  generatedAt: Date.UTC(2026, 10, 21, 3, 30), // KST 2026-11-21 12:30
  author: '관제 요원 1116',
  fileName: 'ontrack-bottleneck-20261121-1230.docx',
  ...over,
})

async function files(p = params()) {
  const { doc, docx } = await createReportDocx(p)
  const buf = await docx.Packer.toBuffer(doc)
  const zip = unzipSync(new Uint8Array(buf))
  return {
    zip,
    xml: strFromU8(zip['word/document.xml']),
    names: Object.keys(zip),
  }
}
// 글자만 이어 붙인 본문 (태그·쪼개진 글자 덩어리를 합쳐서 문구로 찾는다)
const text = (xml) => [...xml.matchAll(/<w:t(?: [^>]*)?>([^<]*)<\/w:t>/g)].map((m) => m[1]).join('')

describe('docNumber', () => {
  it('OT-날짜-시각-종류코드 (생성 시각 KST)', () => {
    expect(docNumber(Date.UTC(2026, 10, 21, 3, 30), 'BTN')).toBe('OT-20261121-1230-BTN')
  })
})

describe('columnWidths', () => {
  it('합이 전체 폭과 같고 정수다', () => {
    const w = columnWidths(['공정', '값'], [['M1 도어 탈거', '1']], 9000)
    expect(w.reduce((a, b) => a + b, 0)).toBe(9000)
    expect(w.every(Number.isInteger)).toBe(true)
  })

  it('글이 긴 칸이 더 넓다', () => {
    const [a, b] = columnWidths(['공정', '값'], [['M3 크래시패드·헤드라이닝', '1']], 9000)
    expect(a).toBeGreaterThan(b)
  })

  it('아주 짧은 칸도 최소 폭을 갖는다', () => {
    const w = columnWidths(['공정', '1', '2'], [['M3 크래시패드·헤드라이닝', '', '']], 9000)
    expect(Math.min(...w)).toBeGreaterThan(300)
  })

  it('열이 없으면 빈 목록', () => {
    expect(columnWidths([], [], 9000)).toEqual([])
  })
})

describe('createReportDocx (결재 문서 틀)', () => {
  it('.docx 파일(zip)이고 본문·바닥글·머리글 부품이 들어 있다', async () => {
    const { names } = await files()
    expect(names).toContain('word/document.xml')
    expect(names.some((n) => /word\/footer\d*\.xml/.test(n))).toBe(true)
    expect(names.some((n) => /word\/header\d*\.xml/.test(n))).toBe(true)
  })

  it('제목과 문서 정보(문서번호·기안일자·기안부서·기안자)가 들어간다', async () => {
    const t = text((await files()).xml)
    expect(t).toContain('공정 병목 보고서')
    expect(t).toContain('문서번호')
    expect(t).toContain('OT-20261121-1230-BTN')
    expect(t).toContain('기안일자')
    expect(t).toContain('2026-11-21')
    expect(t).toContain('기안부서')
    expect(t).toContain('기안자')
    expect(t).toContain('관제 요원 1116')
  })

  it('결재란(결재 · 기안 · 검토 · 승인)이 있다', async () => {
    const t = text((await files()).xml)
    for (const w of ['결재', '기안', '검토', '승인']) expect(t).toContain(w)
  })

  it('제목 줄에 보고서 제목과 조회 기간이 들어간다', async () => {
    const t = text((await files()).xml)
    expect(t).toContain('제목')
    expect(t).toMatch(/공정 병목 보고.*2026-11-21 04:30 ~ 2026-11-21 12:30/)
  })

  it('절에는 번호(1. 2. …), 하위 절에는 가. 나. 를 붙인다', async () => {
    const t = text((await files()).xml)
    expect(t).toContain('1. 개요')
    expect(t).toContain('2. 요약')
    expect(t).toContain('3. 공정별 부하율')
    expect(t).toContain('가. 표')
    expect(t).toContain('4. 인수 확인')
  })

  it('머리말(조회 범위·생성 시각·데이터)은 개요에 이름·내용 표로 들어간다', async () => {
    const t = text((await files()).xml)
    expect(t).toContain('조회 범위')
    expect(t).toContain('가짜 모드 (화면 시험용 발생기, 실제 운영 값 아님)')
  })

  it('표의 머리와 데이터 칸이 들어가고, <·& 같은 글자도 안전하게 담긴다', async () => {
    const { xml } = await files()
    const t = text(xml)
    for (const w of ['공정', '부하율(%)', '86.1', '200대 × 124초']) expect(t).toContain(w)
    expect(xml).toContain('M2 &amp; 와이어링 &lt;확인&gt;') // XML에서 올바르게 이스케이프
  })

  it('체크 항목은 ☑ / ☐ 로, 인용·문단도 담긴다', async () => {
    const t = text((await files()).xml)
    expect(t).toContain('☑')
    expect(t).toContain('확인한 차량 12대')
    expect(t).toContain('☐')
    expect(t).toContain('서버의 로컬 모델이 만든 문장입니다.')
    expect(t).toContain('본문 문장입니다.')
  })

  it('맺음말과 끝 표시가 있다', async () => {
    const t = text((await files()).xml)
    expect(t).toContain('위와 같이 보고합니다.')
    expect(t).toMatch(/끝\.\s*$/)
  })

  it('바닥글에 쪽 번호 필드가 있고 머리글에 문서번호가 있다', async () => {
    const { zip, names } = await files()
    const footer = strFromU8(zip[names.find((n) => /word\/footer\d*\.xml/.test(n))])
    expect(footer).toMatch(/PAGE/)
    const header = strFromU8(zip[names.find((n) => /word\/header\d*\.xml/.test(n))])
    expect(text(header)).toContain('OT-20261121-1230-BTN')
  })

  it('기안자를 모르면(로그인 정보 없음) 칸을 비워 두고 오류 없이 만든다', async () => {
    const { xml } = await files(params({ author: '' }))
    expect(text(xml)).toContain('기안자')
    expect(text(xml)).not.toContain('관제 요원')
  })

  it('보고서 글이 비어 있어도 틀(제목·결재란)은 만든다', async () => {
    const t = text((await files(params({ markdown: '' }))).xml)
    expect(t).toContain('공정 병목 보고서')
    expect(t).toContain('결재')
  })

  it('같은 입력으로 두 번 만들어도 본문 글이 같다', async () => {
    expect(text((await files()).xml)).toBe(text((await files()).xml))
  })

  it('표 칸이 많은 표(열지도)도 만들어진다', async () => {
    const header = ['공정', ...Array.from({ length: 12 }, (_, i) => `${i}:00`), '평균']
    const md = `## 열지도\n\n| ${header.join(' | ')} |\n| ${header.map(() => '---').join(' | ')} |\n| M1 | ${Array(13).fill('0').join(' | ')} |`
    const t = text((await files(params({ markdown: md }))).xml)
    expect(t).toContain('11:00')
  })
})

describe('downloadBlob', () => {
  afterEach(() => vi.restoreAllMocks())

  it('주소를 만들어 지정한 이름으로 내려받게 하고, 바로 뒤에 주소를 풀어 준다', () => {
    vi.useFakeTimers()
    URL.createObjectURL = vi.fn(() => 'blob:x')
    URL.revokeObjectURL = vi.fn()
    let clicked = null
    const spy = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function () {
      clicked = { download: this.download, href: this.href }
    })
    downloadBlob('a.docx', new Blob(['x']))
    expect(clicked).toEqual({ download: 'a.docx', href: 'blob:x' })
    expect(document.querySelector('a[download]')).toBeNull() // 링크는 남기지 않는다
    vi.advanceTimersByTime(1500)
    expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:x')
    spy.mockRestore()
    vi.useRealTimers()
  })
})
