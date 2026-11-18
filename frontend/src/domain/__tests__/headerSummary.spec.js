import { describe, expect, it } from 'vitest'
import { findVehicle, lineSummary, uphSummary } from '../headerSummary'

const vehicles = Object.fromEntries(
  ['PV5-261116-0003', 'PV5-261116-0013', 'PV5-261116-0021'].map((no) => [no, { bodyNo: no }]),
)

describe('바디번호 찾기', () => {
  it('전체 번호는 대소문자·공백 무시', () => {
    expect(findVehicle(vehicles, ' pv5-261116-0003 ')).toEqual({ bodyNo: 'PV5-261116-0003' })
  })
  it('끝 번호가 하나만 맞으면 그 차량', () => {
    expect(findVehicle(vehicles, '0021')).toEqual({ bodyNo: 'PV5-261116-0021' })
    expect(findVehicle(vehicles, '0003').bodyNo).toBe('PV5-261116-0003')
  })
  it('여러 대가 맞으면 후보, 없거나 비면 null', () => {
    expect(findVehicle(vehicles, '3')).toEqual({
      bodyNo: null,
      candidates: ['PV5-261116-0003', 'PV5-261116-0013'],
    })
    expect(findVehicle(vehicles, '9999')).toEqual({ bodyNo: null })
    expect(findVehicle(vehicles, '')).toEqual({ bodyNo: null })
    expect(findVehicle(null, '0003')).toEqual({ bodyNo: null })
  })
})

describe('라인 상태 요약', () => {
  const z = (state, o = {}) => ({ state, bufferUsed: null, bufferCapacity: null, ...o })
  it('막힘 > 정지 > 가동, BF 점유', () => {
    const zones = { IN: z('RUN'), M1: z('RUN'), BF: z('RUN', { bufferUsed: 1, bufferCapacity: 2 }) }
    expect(lineSummary(zones)).toEqual({ state: 'RUN', bfUsed: 1, bfCapacity: 2 })
    expect(lineSummary({ ...zones, M2: z('STOP') }).state).toBe('STOP')
    expect(lineSummary({ ...zones, M2: z('STOP'), M3: z('BLOCKED') }).state).toBe('BLOCKED')
    expect(lineSummary({ ...zones, M2: z('UNKNOWN') }).state).toBe('UNKNOWN')
  })
  it('받은 구역이 없으면 null', () => {
    expect(lineSummary({})).toEqual({ state: null, bfUsed: null, bfCapacity: null })
    expect(lineSummary(null).state).toBeNull()
  })
})

describe('uphSummary', () => {
  const NOW = 10_000_000
  it('최근 1시간 안에 출고한 차량 수 / 정격', () => {
    const vehicles = {
      a: { status: 'DONE', finishedAt: NOW - 60_000 },
      b: { status: 'DONE', finishedAt: NOW - 3_500_000 },
      c: { status: 'DONE', finishedAt: NOW - 3_700_000 },
      d: { status: 'IN_PROGRESS', finishedAt: null },
    }
    expect(uphSummary(vehicles, 29, NOW)).toEqual({ actual: 2, target: 29 })
  })
  it('정격을 모르면 target null, 차량 없으면 0', () => {
    expect(uphSummary(null, null, NOW)).toEqual({ actual: 0, target: null })
  })
})
