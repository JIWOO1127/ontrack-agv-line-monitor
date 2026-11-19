// @vitest-environment node
import { describe, it, expect } from 'vitest'
import { readFileSync, readdirSync } from 'node:fs'
import { resolve } from 'node:path'
import process from 'node:process'
import { createGenerator, seededRandom, DEFAULT_CONFIG } from '../generator'
import { FAKE_START_OPTIONS, shiftStartMs, warmupMsFor } from '../runtime'

const DIR = resolve(process.cwd(), 'src/api/fake/master-data') + '/'
function loadSheets() {
  const out = {}
  for (const f of readdirSync(DIR))
    if (f.endsWith('.json')) out[f.replace('.json', '')] = JSON.parse(readFileSync(DIR + f, 'utf8'))
  return out
}
const sheets = loadSheets()
const HOUR = 3600_000
const NOW = Date.parse('2026-11-18T15:00:00+09:00')

describe('가짜 모드 시작 시각 (T3-67)', () => {
  it('메뉴: 5분(기본)·1시간·2시간·근무 시작', () => {
    expect(FAKE_START_OPTIONS.map((o) => o.id)).toEqual(['5m', '1h', '2h', 'shift'])
  })

  it('근무 시작은 운영 기준 근무조의 첫 시각 (오늘, 한국 시간)', () => {
    expect(shiftStartMs(sheets, NOW)).toBe(Date.parse('2026-11-18T08:30:00+09:00'))
    expect(shiftStartMs({}, NOW)).toBe(Date.parse('2026-11-18T08:30:00+09:00')) // 없으면 08:30
  })

  it('미리 돌릴 시간: 1시간·2시간, 근무 시작부터(최대 10시간), 근무 전이면 기본 5분', () => {
    expect(warmupMsFor('1h', sheets, NOW)).toBe(HOUR)
    expect(warmupMsFor('2h', sheets, NOW)).toBe(2 * HOUR)
    expect(warmupMsFor('shift', sheets, NOW)).toBe(6.5 * HOUR)
    const early = Date.parse('2026-11-18T08:00:00+09:00')
    expect(warmupMsFor('shift', sheets, early)).toBe(DEFAULT_CONFIG.warmupMs)
    expect(warmupMsFor('5m', sheets, NOW)).toBe(DEFAULT_CONFIG.warmupMs)
    expect(warmupMsFor('이상한 값', sheets, NOW)).toBe(DEFAULT_CONFIG.warmupMs)
  })

  it('2시간 전부터 돌리면 출고 차량이 쌓여 최근 60분 출고가 있다 (시작도 오래 걸리지 않음)', () => {
    const t0 = performance.now()
    const gen = createGenerator(sheets, {
      now: NOW,
      random: seededRandom(7),
      config: { warmupMs: 2 * HOUR, maxDoneVehicles: 1000, commLossEveryMs: 0 },
    })
    const ms = performance.now() - t0
    const vs = gen.snapshot().vehicles
    const done = vs.filter((v) => v.status === 'DONE')
    const lastHour = done.filter((v) => v.finishedAt > NOW - HOUR)
    expect(done.length).toBeGreaterThan(40)
    expect(lastHour.length).toBeGreaterThan(20)
    expect(ms).toBeLessThan(15000)
  })
})
