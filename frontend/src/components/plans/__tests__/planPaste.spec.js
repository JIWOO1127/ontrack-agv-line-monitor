import { describe, expect, it } from 'vitest'
import {
  blankRow,
  fixTime,
  isBlankRow,
  isTypingTarget,
  parseTsv,
  planIdsOf,
  readPastedPlan,
  rowsToCsv,
  sheetFile,
  spreadInto,
} from '../planPaste'
import { validateCsvText } from '@/api/fake/planCsv'

const HEAD = 'plan_id\tseq\tspec\tqty\tplanned_start\tpriority\tnote'
const tsv = (...lines) => lines.join('\r\n') + '\r\n' // 엑셀은 마지막 줄 끝에도 줄바꿈

describe('parseTsv (엑셀 클립보드)', () => {
  it('탭·줄바꿈으로 나누고 마지막 줄바꿈은 빈 줄을 만들지 않는다', () => {
    expect(parseTsv('a\tb\r\nc\td\r\n')).toEqual([
      ['a', 'b'],
      ['c', 'd'],
    ])
  })
  it('따옴표로 감싼 칸 안의 줄바꿈·탭·"" 를 살린다', () => {
    expect(parseTsv('x\t"줄1\n줄2"\t"a""b"\r\ny\t"\t"\r\n')).toEqual([
      ['x', '줄1\n줄2', 'a"b'],
      ['y', '\t'],
    ])
  })
  it('감싸지 않은 따옴표는 글자 그대로', () => {
    expect(parseTsv('"abc 12\tz')).toEqual([['"abc 12', 'z']])
  })
  it('빈 칸·끝의 빈 칸', () => {
    expect(parseTsv('a\t\tc\t')).toEqual([['a', '', 'c', '']])
  })
})

describe('fixTime (엑셀 시각 표시 → HH:mm:ss)', () => {
  it.each([
    ['9:00:00', '09:00:00'],
    ['09:00', '09:00:00'],
    ['9:05', '09:05:00'],
    ['오전 9:00:00', '09:00:00'],
    ['오후 1:30', '13:30:00'],
    ['오전 12:10:00', '00:10:00'],
    ['오후 12:00:00', '12:00:00'],
    ['1:30 PM', '13:30:00'],
    ['0.375', '09:00:00'],
    ['09:00:00', '09:00:00'],
    ['', ''],
  ])('%s → %s', (a, b) => expect(fixTime(a)).toBe(b))
  it('고칠 수 없는 값은 그대로 (서버가 오류로 알려 줌)', () => {
    expect(fixTime('24:00:00')).toBe('24:00:00')
    expect(fixTime('2026-11-18 09:00')).toBe('2026-11-18 09:00')
    expect(fixTime('오후 13:00')).toBe('오후 13:00')
  })
})

describe('readPastedPlan', () => {
  it('머리줄 있는 표 → 행 목록, 시각 고침은 행 번호(0부터)와 함께', () => {
    const r = readPastedPlan(
      tsv(
        HEAD,
        'PLAN-261118-01\t1\tCARGO\t6\t9:00:00\t보통\t',
        'PLAN-261118-01\t2\tPASSENGER\t2\t\t긴급\t쉼표, "따옴표"',
      ),
    )
    expect(r.ok).toBe(true)
    expect(r.hasHeader).toBe(true)
    expect(r.rows).toHaveLength(2)
    expect(r.rows[1].note).toBe('쉼표, "따옴표"')
    expect(r.fixes).toEqual([{ index: 0, field: 'planned_start', from: '9:00:00', to: '09:00:00' }])
  })

  it('열 순서가 달라도, 한국어 열 이름도, 양식에 없는 열은 빼고', () => {
    const r = readPastedPlan(
      tsv('순번\t계획 ID\t사양\t수량\t우선순위\t담당자', '1\tP-1\tCARGO\t3\t보통\t홍길동'),
    )
    expect(r.ok).toBe(true)
    expect(r.dropped).toEqual(['담당자'])
    expect(r.filled).toEqual(['planned_start', 'note'])
    expect(r.rows[0]).toEqual({
      plan_id: 'P-1',
      seq: '1',
      spec: 'CARGO',
      qty: '3',
      planned_start: '',
      priority: '보통',
      note: '',
    })
  })

  it('시트 머리줄을 복사해도(plan_id* 처럼 별표) 알아본다', () => {
    const r = readPastedPlan(tsv('plan_id*\tseq*\tspec*\tqty*\tpriority*', 'P\t1\tCARGO\t1\t보통'))
    expect(r.ok).toBe(true)
    expect(r.rows[0].priority).toBe('보통')
  })

  it('머리줄 없이 양식 순서 7칸(또는 note 뺀 6칸)', () => {
    const r = readPastedPlan(tsv('P-1\t1\tCARGO\t3\t09:00:00\t보통'))
    expect(r.ok).toBe(true)
    expect(r.hasHeader).toBe(false)
    expect(r.filled).toEqual(['note'])
    expect(r.rows[0].priority).toBe('보통')
  })

  it('빈 줄·오른쪽 빈 열은 버린다', () => {
    const r = readPastedPlan(
      tsv(HEAD + '\t\t', '\t\t\t\t\t\t\t\t', 'P-1\t1\tCARGO\t3\t\t보통\t\t\t'),
    )
    expect(r.ok).toBe(true)
    expect(r.rows).toHaveLength(1)
    expect(r.dropped).toEqual([])
  })

  it('읽을 수 없는 경우는 이유와 함께 ok=false', () => {
    expect(readPastedPlan('  \r\n').error).toMatch(/비어/)
    expect(readPastedPlan(tsv('a\tb\tc')).error).toMatch(/머리줄/)
    expect(readPastedPlan(tsv('plan_id\tseq\tqty', 'P\t1\t2')).error).toMatch(/spec, priority/)
    expect(readPastedPlan(tsv(HEAD)).error).toMatch(/계획 행이 없/)
    expect(readPastedPlan(tsv('seq\t순번\tplan_id', '1\t2\tP')).error).toMatch(/두 번/)
  })
})

describe('rowsToCsv·sheetFile', () => {
  const rows = [
    {
      ...blankRow(),
      plan_id: 'PLAN-261118-01',
      seq: '1',
      spec: 'CARGO',
      qty: '6',
      planned_start: '09:00:00',
      priority: '보통',
    },
    {
      ...blankRow(),
      plan_id: ' PLAN-261118-01 ',
      seq: '2',
      spec: 'PASSENGER',
      qty: '2',
      priority: '긴급',
      note: '쉼표, "따옴표"',
    },
  ]
  it('양식 CSV (BOM·CRLF·따옴표), 값 앞뒤 공백은 뗀다', () => {
    expect(rowsToCsv(rows)).toBe(
      '﻿plan_id,seq,spec,qty,planned_start,priority,note\r\n' +
        'PLAN-261118-01,1,CARGO,6,09:00:00,보통,\r\n' +
        'PLAN-261118-01,2,PASSENGER,2,,긴급,"쉼표, ""따옴표"""\r\n',
    )
    expect(planIdsOf(rows)).toEqual(['PLAN-261118-01'])
  })
  it('만든 CSV는 가짜 모드 검증(서버와 같은 규칙)을 통과하고, 틀린 행 번호 = 시트 행 번호', () => {
    expect(validateCsvText(rowsToCsv(rows), { specs: ['CARGO', 'PASSENGER'] }).ok).toBe(true)
    const v = validateCsvText(rowsToCsv(rows), { specs: ['CARGO'] })
    expect(v.errors.map((e) => [e.row, e.field])).toEqual([[3, 'spec']])
  })
  it('파일 이름은 계획 ID.csv, text/csv, BOM 유지', async () => {
    const f = sheetFile(rows)
    expect(f.name).toBe('PLAN-261118-01.csv')
    expect(f.type).toBe('text/csv')
    // text()는 BOM을 떼고 읽으므로 바이트로 확인
    const bytes = new Uint8Array(await f.arrayBuffer())
    expect(Array.from(bytes.slice(0, 3))).toEqual([0xef, 0xbb, 0xbf])
    expect(await f.text()).toBe(rowsToCsv(rows).slice(1))
    expect(sheetFile([blankRow()]).name).toBe('계획표.csv')
  })
})

describe('spreadInto (칸에서 붙여넣기)', () => {
  it('그 칸부터 오른쪽·아래로 펼치고, 모자란 행은 늘리고, 시각은 고친다', () => {
    const start = [blankRow(), blankRow()]
    start[0].plan_id = 'P'
    const { rows, fixes } = spreadInto(start, 1, 3, [
      ['2', '9:30', '긴급', '넘침', '버림'],
      ['5', '', '보통'],
    ])
    expect(rows).toHaveLength(3)
    expect(rows[0].plan_id).toBe('P')
    expect(rows[1]).toMatchObject({
      qty: '2',
      planned_start: '09:30:00',
      priority: '긴급',
      note: '넘침',
    })
    expect(rows[2]).toMatchObject({ qty: '5', planned_start: '', priority: '보통' })
    expect(fixes).toEqual([{ index: 1, field: 'planned_start', from: '9:30', to: '09:30:00' }])
    expect(start[1].qty).toBe('') // 원본은 그대로
  })
  it('isBlankRow', () => {
    expect(isBlankRow(blankRow())).toBe(true)
    expect(isBlankRow({ ...blankRow(), note: ' ' })).toBe(true)
    expect(isBlankRow({ ...blankRow(), qty: '1' })).toBe(false)
  })
})

describe('isTypingTarget', () => {
  it('글자 입력 칸은 화면 전체 붙여넣기로 가로채지 않는다', () => {
    expect(isTypingTarget({ tagName: 'input' })).toBe(true)
    expect(isTypingTarget({ tagName: 'TEXTAREA' })).toBe(true)
    expect(isTypingTarget({ tagName: 'DIV', isContentEditable: true })).toBe(true)
    expect(isTypingTarget({ tagName: 'DIV' })).toBe(false)
    expect(isTypingTarget(null)).toBe(false)
  })
})
