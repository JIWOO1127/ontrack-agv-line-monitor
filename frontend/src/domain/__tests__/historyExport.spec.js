import { describe, expect, it } from 'vitest'
import {
  alertCsv,
  csvName,
  equipEventCsv,
  historySummary,
  toCsv,
  vehicleCsv,
} from '../historyExport'

const T = Date.parse('2026-11-17T10:00:00+09:00')
const lines = (csv) => csv.replace(/^﻿/, '').trim().split('\r\n')

describe('toCsv', () => {
  it('BOM, 쉼표·따옴표·줄바꿈은 따옴표로 감싼다, null은 빈 칸', () => {
    const csv = toCsv(
      ['a', 'b'],
      [
        ['x,y', 'say "hi"'],
        [null, 'a\nb'],
      ],
    )
    expect(csv.startsWith('﻿')).toBe(true)
    expect(lines(csv)[1]).toBe('"x,y","say ""hi"""')
    expect(csv).toContain(',"a\nb"')
  })
})

describe('이력 CSV', () => {
  it('경보: 한국어 이름, 해제된 것만 해소 시간(초)', () => {
    const csv = alertCsv([
      {
        level: 'CRITICAL',
        kind: 'EQUIP_FAULT',
        target: 'M1-EQ1',
        state: 'CLEARED',
        openedAt: T,
        clearedAt: T + 125_000,
      },
      { level: 'WARNING', kind: 'LINE_STOP_RISK', target: 'BF', state: 'OPEN', openedAt: T },
    ])
    const [head, a, b] = lines(csv)
    expect(head.split(',')).toHaveLength(9)
    expect(a.endsWith(',125')).toBe(true)
    expect(b.endsWith(',')).toBe(true)
  })
  it('차량: 출고한 차는 현재 공정 비움, 재작업 회수', () => {
    const [, row] = lines(
      vehicleCsv([
        {
          bodyNo: 'PV5-1',
          spec: 'CARGO',
          status: 'DONE',
          currentZone: 'OUT',
          reworkCount: 2,
          createdAt: T,
          steps: [],
        },
      ]),
    )
    const cells = row.split(',')
    expect(cells[0]).toBe('PV5-1')
    expect(cells[5]).toBe('')
    expect(cells[6]).toBe('2')
  })
  it('설비 이벤트: 이벤트 이름 한국어', () => {
    const [, row] = lines(
      equipEventCsv([{ ts: T, zoneId: 'M1', equipId: 'M1-EQ1', type: 'FAULT', detail: 'E-102' }]),
    )
    expect(row).toContain('M1-EQ1')
    expect(row).not.toContain('FAULT')
  })
  it('파일 이름', () => {
    expect(csvName('경보', new Date(2026, 10, 17, 9, 5))).toBe('이력_경보_1117-0905.csv')
  })
})

describe('historySummary', () => {
  it('오늘 경보(위험·주의), 지금 미확인, 오늘 출고, 진행 중, 재작업', () => {
    const yesterday = T - 86_400_000
    const s = historySummary(
      [
        { level: 'CRITICAL', state: 'OPEN', openedAt: T },
        { level: 'WARNING', state: 'ACKED', ackedAt: T, openedAt: T },
        { level: 'WARNING', state: 'OPEN', openedAt: yesterday },
      ],
      [
        { status: 'DONE', createdAt: T, finishedAt: T + 1, steps: [] },
        { status: 'IN_PROGRESS', createdAt: T, reworkCount: 1, steps: [] },
        { status: 'IN_PROGRESS', createdAt: yesterday, steps: [] },
      ],
      T + 1000,
    )
    expect(s).toEqual({
      alerts: 2,
      critical: 1,
      warning: 1,
      unacked: 2,
      done: 1,
      inProgress: 2,
      reworked: 1,
    })
  })
  it('받은 게 없으면 0', () => {
    expect(historySummary(null, null).alerts).toBe(0)
  })
})
