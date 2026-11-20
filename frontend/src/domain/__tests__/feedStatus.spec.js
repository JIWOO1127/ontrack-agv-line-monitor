import { describe, expect, it } from 'vitest'
import { ageText, agvFeed, equipFeed } from '../feedStatus'

const NOW = 1_000_000
describe('agvFeed', () => {
  it('가장 최근 받은 AGV 기준 경과 초와 단계 (5초 지연, 10초 끊김)', () => {
    const agvs = { A: { updatedAt: NOW - 8000 }, B: { updatedAt: NOW - 300 } }
    expect(agvFeed(agvs, NOW)).toEqual({ ageS: 0.3, tone: '' })
    expect(agvFeed({ A: { updatedAt: NOW - 6000 } }, NOW).tone).toBe('warning')
    expect(agvFeed({ A: { updatedAt: NOW - 12000 } }, NOW).tone).toBe('critical')
  })
  it('받은 적 없는 AGV만 있으면 모름', () => {
    expect(agvFeed({ A: { comm: 'NONE', updatedAt: NOW } }, NOW)).toEqual({
      ageS: null,
      tone: 'unknown',
    })
    expect(agvFeed(null, NOW).tone).toBe('unknown')
  })
})

describe('equipFeed', () => {
  it('통신 끊김 대수', () => {
    expect(
      equipFeed({
        a: { comm: 'OK' },
        b: { comm: 'LOST' },
        charger: { comm: 'NOT_MONITORED' },
      }),
    ).toEqual({
      total: 2,
      lost: 1,
      tone: 'critical',
    })
    expect(equipFeed({ a: { comm: 'OK' } }).tone).toBe('')
    expect(equipFeed({ charger: { comm: 'NOT_MONITORED' } })).toEqual({
      total: 0,
      lost: 0,
      tone: 'unknown',
    })
    expect(equipFeed({}).tone).toBe('unknown')
  })
})

describe('ageText', () => {
  it('0.3s · 12s · 3분+', () => {
    expect(ageText(0.31)).toBe('0.3s')
    expect(ageText(12.7)).toBe('12s')
    expect(ageText(200)).toBe('3분+')
    expect(ageText(null)).toBe('—')
  })
})
