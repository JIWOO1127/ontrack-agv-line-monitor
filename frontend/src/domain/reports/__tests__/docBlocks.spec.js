// 보고서 문서(docx) 내려받기 (T3-99): 화면·Markdown과 같은 글을 문서 블록으로 나눈다. 순수 함수.
import { describe, expect, it } from 'vitest'
import { markdownToBlocks } from '../docBlocks'
import { table } from '../../reportMarkdown'

describe('markdownToBlocks', () => {
  it('첫 # 제목은 title로 빼고 본문 블록에는 넣지 않는다', () => {
    const r = markdownToBlocks('# OnTrack 공정 병목\n\n## 요약\n\n- 값')
    expect(r.title).toBe('OnTrack 공정 병목')
    expect(r.blocks.some((b) => b.type === 'section' && b.text === 'OnTrack 공정 병목')).toBe(false)
  })

  it('##은 절(level 2), ###은 하위 절(level 3)', () => {
    const r = markdownToBlocks('# 제목\n\n## 경보\n\n### 시간대별\n\n- 값')
    expect(r.blocks.filter((b) => b.type === 'section')).toEqual([
      { type: 'section', level: 2, text: '경보' },
      { type: 'section', level: 3, text: '시간대별' },
    ])
  })

  it('첫 절 앞의 머리말 글머리표는 절 없이 맨 앞 블록으로 둔다', () => {
    const r = markdownToBlocks(
      '# 제목\n\n- 조회 범위: 04:11 ~ 12:11\n- 생성 시각: 12:30\n\n## 요약\n\n- 값',
    )
    expect(r.blocks[0]).toEqual({
      type: 'bullets',
      items: [
        { key: '조회 범위', value: '04:11 ~ 12:11' },
        { key: '생성 시각', value: '12:30' },
      ],
    })
    expect(r.blocks[1]).toEqual({ type: 'section', level: 2, text: '요약' })
  })

  it('이어진 글머리표는 한 블록. "이름: 내용"은 key·value, 아니면 text', () => {
    const r = markdownToBlocks(
      '## 요약\n\n- 전 공정 평균 대기: 0분 (29건)\n- 공정에서 보낸 시간의 9%가 대기였습니다.',
    )
    expect(r.blocks[1]).toEqual({
      type: 'bullets',
      items: [
        { key: '전 공정 평균 대기', value: '0분 (29건)' },
        { text: '공정에서 보낸 시간의 9%가 대기였습니다.' },
      ],
    })
  })

  it('시각(12:00)의 콜론에서는 key·value로 나누지 않는다 (콜론 뒤에 공백이 있을 때만)', () => {
    const r = markdownToBlocks(
      '## 요약\n\n- 대기열이 가장 길었던 곳은 M1 앞 1대(11-21 12:00)입니다.',
    )
    expect(r.blocks[1].items).toEqual([
      { text: '대기열이 가장 길었던 곳은 M1 앞 1대(11-21 12:00)입니다.' },
    ])
  })

  it('굵은 글씨 표시(**)는 떼고 글자만 남긴다', () => {
    const r = markdownToBlocks('## 머리\n\n- 데이터: **가짜 모드** (시험용)')
    expect(r.blocks[1].items).toEqual([{ key: '데이터', value: '가짜 모드 (시험용)' }])
  })

  it('체크 항목([x]·[ ])은 checked 표시와 함께 글자만 남긴다', () => {
    const r = markdownToBlocks('## 인수\n\n- [x] 확인한 차량 12대\n- [ ] 배터리 확인')
    expect(r.blocks[1].items).toEqual([
      { text: '확인한 차량 12대', checked: true },
      { text: '배터리 확인', checked: false },
    ])
  })

  it('표는 머리·데이터 줄·정렬(---: 은 오른쪽)로 나눈다', () => {
    const md = [
      '## 표',
      '',
      '| 공정 | 부하율(%) | 계산 |',
      '| --- | ---: | --- |',
      '| M1 | 2.6 | 6대 |',
      '| M2 | - | 7대 |',
    ].join('\n')
    expect(markdownToBlocks(md).blocks[1]).toEqual({
      type: 'table',
      header: ['공정', '부하율(%)', '계산'],
      align: ['left', 'right', 'left'],
      rows: [
        ['M1', '2.6', '6대'],
        ['M2', '-', '7대'],
      ],
    })
  })

  it('표 칸 안의 \\| 는 | 글자로 되돌린다', () => {
    const md = '## 표\n\n| 이름 | 값 |\n| --- | --- |\n| a\\|b | 1 |'
    expect(markdownToBlocks(md).blocks[1].rows).toEqual([['a|b', '1']])
  })

  it('인용(>)은 quote, 나머지 줄은 paragraph', () => {
    const r = markdownToBlocks('## AI 해석\n\n> 로컬 모델이 만든 문장입니다.\n\n본문 문장입니다.')
    expect(r.blocks.slice(1)).toEqual([
      { type: 'quote', text: '로컬 모델이 만든 문장입니다.' },
      { type: 'paragraph', text: '본문 문장입니다.' },
    ])
  })

  it('table()이 만든 글을 그대로 읽는다 (빈 표는 "없음" 글머리표)', () => {
    const cols = [
      { title: '이름', get: (r) => r.n },
      { title: '값', num: true, get: (r) => r.v },
    ]
    const withRows = markdownToBlocks(`## 표\n\n${table(cols, [{ n: 'a|b', v: 1 }]).join('\n')}`)
    expect(withRows.blocks[1]).toEqual({
      type: 'table',
      header: ['이름', '값'],
      align: ['left', 'right'],
      rows: [['a|b', '1']],
    })
    const empty = markdownToBlocks(`## 표\n\n${table(cols, []).join('\n')}`)
    expect(empty.blocks[1]).toEqual({ type: 'bullets', items: [{ text: '없음' }] })
  })

  it('빈 입력은 빈 결과', () => {
    expect(markdownToBlocks('')).toEqual({ title: '', blocks: [] })
    expect(markdownToBlocks(null)).toEqual({ title: '', blocks: [] })
  })

  it('같은 입력을 두 번 바꿔도 결과가 같다', () => {
    const md = '# 제목\n\n- 가: 1\n\n## 표\n\n| a | b |\n| --- | ---: |\n| x | 1 |'
    expect(markdownToBlocks(md)).toEqual(markdownToBlocks(md))
  })
})
