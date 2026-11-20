import { describe, it, expect } from 'vitest'
import {
  MAIN_BLOCKED_ID,
  MAIN_LINE_ZONES,
  isMainLineBlocked,
  mainBlockedTagText,
  mergeMainLineBlocked,
} from '../lineBlocked'

const part = (id, target, extra = {}) => ({
  id,
  kind: 'LINE_BLOCKED',
  level: 'CRITICAL',
  state: 'OPEN',
  title: `${target} 막힘`,
  target,
  targetKind: 'ZONE',
  openedAt: 1000,
  updatedAt: 1000,
  clearedAt: null,
  causes: [`${target} 막힘`],
  ackedBy: null,
  ackedAt: null,
  ...extra,
})

describe('isMainLineBlocked', () => {
  it('메인 라인 구역(IN·M1~M5)의 라인 막힘만 묶는다', () => {
    expect(MAIN_LINE_ZONES).toEqual(['IN', 'M1', 'M2', 'M3', 'M4', 'M5'])
    expect(isMainLineBlocked(part('1', 'M3'))).toBe(true)
    expect(isMainLineBlocked(part('2', 'BF'))).toBe(false) // 분기 버퍼는 따로
    expect(isMainLineBlocked(part('3', 'M3', { kind: 'COMM_LOST' }))).toBe(false)
    expect(isMainLineBlocked(null)).toBe(false)
  })
})

describe('mergeMainLineBlocked', () => {
  it('열린 구역이 없고 이전 경보도 없으면 null', () => {
    expect(mergeMainLineBlocked([], null)).toBeNull()
    expect(mergeMainLineBlocked([part('1', 'M2', { state: 'CLEARED' })], null)).toBeNull()
  })

  it('여러 구역이 막혀도 경보 하나: 대상은 라인 순서상 첫 구역, 원인에 막힌 구역 전부', () => {
    const m = mergeMainLineBlocked(
      [
        part('b', 'M5', { openedAt: 3000, updatedAt: 3500 }),
        part('a', 'M2', { openedAt: 2000, updatedAt: 2100 }),
      ],
      null,
    )
    expect(m).toMatchObject({
      id: MAIN_BLOCKED_ID,
      kind: 'LINE_BLOCKED',
      level: 'CRITICAL',
      state: 'OPEN',
      title: '메인 라인 막힘',
      target: 'M2',
      openedAt: 2000, // 가장 먼저 막힌 때
      updatedAt: 3500, // 가장 최근 바뀐 때
      ackedBy: null,
      ackedAt: null,
      targetLabel: 'M2·M5 구간', // 화면에는 구역 이름 대신 막힌 구간을 보인다 (target은 3D 마커 위치용)
    })
    expect(m.causes).toEqual(['M2·M5 구간에서 차체가 다음 구역으로 넘어가지 못함'])
    expect(m.suggestions).toEqual([
      '막힌 구간의 설비·작업자 상태 확인',
      '다음 구역과 BF 점유 확인',
      '필요하면 작업자 HMI에서 라인 정지',
    ])
  })

  it('같은 입력으로 두 번 계산해도 같은 결과', () => {
    const parts = [part('a', 'M2'), part('b', 'M4')]
    expect(mergeMainLineBlocked(parts, null)).toEqual(mergeMainLineBlocked(parts, null))
  })

  it('일부만 확인했으면 열림, 열린 구역을 전부 확인했으면 확인함', () => {
    const acked = { state: 'ACKED', ackedBy: '관제 요원', ackedAt: 5000 }
    const some = mergeMainLineBlocked([part('a', 'M2', acked), part('b', 'M4')], null)
    expect(some.state).toBe('OPEN')
    expect(some.ackedBy).toBeNull()
    const all = mergeMainLineBlocked([part('a', 'M2', acked), part('b', 'M4', acked)], null)
    expect(all).toMatchObject({ state: 'ACKED', ackedBy: '관제 요원', ackedAt: 5000 })
  })

  it('해제된 구역은 빼고 계산, 전부 해제되면 이전 경보를 해제로 바꾼다', () => {
    const one = mergeMainLineBlocked(
      [part('a', 'M2', { state: 'CLEARED', clearedAt: 4000 }), part('b', 'M4')],
      null,
    )
    expect(one.target).toBe('M4')
    expect(one.targetLabel).toBe('M4 구간')
    expect(one.causes).toEqual(['M4 구간에서 차체가 다음 구역으로 넘어가지 못함'])

    const cleared = mergeMainLineBlocked(
      [
        part('a', 'M2', { state: 'CLEARED', clearedAt: 4000, updatedAt: 4000 }),
        part('b', 'M4', { state: 'CLEARED', clearedAt: 4500, updatedAt: 4500 }),
      ],
      one,
    )
    expect(cleared).toMatchObject({ id: MAIN_BLOCKED_ID, state: 'CLEARED', clearedAt: 4500 })
    // 이미 해제된 것을 또 해제해도 그대로
    expect(mergeMainLineBlocked([], cleared)).toBe(cleared)
  })

  it('서버가 사유를 붙여 보내면 원인에 그대로 더하고, 같은 문구는 한 번만', () => {
    const m = mergeMainLineBlocked(
      [
        part('a', 'M2', { causes: ['M2 막힘 (BF 만차)'] }),
        part('b', 'M3', { causes: ['M3 막힘', 'M2 막힘 (BF 만차)'] }), // 기본 문구("M3 막힘")는 위 한 줄로 대신한다
      ],
      null,
    )
    expect(m.causes).toEqual([
      'M2·M3 구간에서 차체가 다음 구역으로 넘어가지 못함',
      'M2 막힘 (BF 만차)',
    ])
  })
})

describe('mainBlockedTagText (3D 구역 태그)', () => {
  const states = (o) => (id) => o[id] ?? 'RUN'

  it('막힌 메인 라인 구역 태그에는 구역마다 "막힘"을 찍지 않는다 (표시는 라인 가운데 경보 하나)', () => {
    const st = states({ M2: 'BLOCKED', M5: 'BLOCKED' })
    expect(mainBlockedTagText('M2', st)).toBe('')
    expect(mainBlockedTagText('M5', st)).toBe('')
  })

  it('막히지 않은 메인 라인 구역, BF, 셀 구역은 건드리지 않는다(null = 평소 글자)', () => {
    const st = states({ M2: 'BLOCKED', BF: 'BLOCKED', S1: 'BLOCKED' })
    expect(mainBlockedTagText('M3', st)).toBeNull()
    expect(mainBlockedTagText('BF', st)).toBeNull()
    expect(mainBlockedTagText('S1', st)).toBeNull()
  })
})
