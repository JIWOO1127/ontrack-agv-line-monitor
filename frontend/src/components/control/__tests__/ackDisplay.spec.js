// T3-81 확인한 경보 표시: 확인한 카드는 아래로·흐리게, 확인 직후 잠깐 "방금 확인함", 확인 실패는 그 카드에
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { enableAutoUnmount, mount } from '@vue/test-utils'
import AckRow from '../AckRow.vue'
import AgvIssueCard from '../AgvIssueCard.vue'
import AlertPanel from '../AlertPanel.vue'
import LineStopRiskCard from '../LineStopRiskCard.vue'
import InspectionIdleCard from '../InspectionIdleCard.vue'
import { agvIssues } from '../agvIssues'
import { JUST_ACKED_MS, isAcked } from '../summary'

const T = Date.parse('2026-11-19T10:00:00+09:00')
const acked = { state: 'ACKED', ackedBy: '00000001', ackedAt: T - 60_000 }
const fault = (o = {}) => ({
  id: 'E1',
  kind: 'EQUIP_FAULT',
  level: 'WARNING',
  state: 'OPEN',
  title: '',
  target: 'S2-EQ1',
  openedAt: T - 30_000,
  updatedAt: T - 30_000,
  causes: [],
  suggestions: [],
  ackedBy: null,
  ackedAt: null,
  ...o,
})
const stall = (o = {}) => ({
  id: 'S1',
  kind: 'AGV_STALLED',
  level: 'WARNING',
  state: 'OPEN',
  target: 'AGV-B04',
  targetKind: 'AGV',
  node: 'D_Q1',
  since: T - 180_000,
  openedAt: T - 160_000,
  updatedAt: T - 160_000,
  causes: [],
  suggestions: [],
  ackedBy: null,
  ackedAt: null,
  ...o,
})
const lsr = (o = {}) => ({
  id: 'R1',
  kind: 'LINE_STOP_RISK',
  level: 'WARNING',
  state: 'OPEN',
  title: '메인 라인 정지 권고',
  marginSec: 60,
  causes: [],
  causeCodes: [],
  suggestions: [],
  openedAt: T - 30_000,
  updatedAt: T - 30_000,
  ackedBy: null,
  ackedAt: null,
  ...o,
})

enableAutoUnmount(afterEach)
beforeEach(() => {
  vi.useFakeTimers()
  vi.setSystemTime(T)
})
afterEach(() => vi.useRealTimers())

describe('isAcked', () => {
  it('확인함(해제 전)만 참, 확인 전·해제·빈 값은 거짓', () => {
    expect(isAcked(fault(acked))).toBe(true)
    expect(isAcked(fault({ state: 'OPEN', ackedAt: T }))).toBe(true) // 서버가 상태를 늦게 줘도 확인 기록이 있으면
    expect(isAcked(fault())).toBe(false)
    expect(isAcked(fault({ ...acked, state: 'CLEARED' }))).toBe(false)
    expect(isAcked(null)).toBe(false)
  })
})

describe('AckRow', () => {
  it('확인 직후(JUST_ACKED_MS 안)는 "방금 확인함"으로 눈에 띄게, 지나면 보통 글자', async () => {
    const w = mount(AckRow, { props: { alert: fault({ ...acked, ackedAt: T - 1000 }) } })
    expect(w.get('[data-test="acked"]').classes()).toContain('just')
    expect(w.text()).toContain('방금 확인함')
    vi.advanceTimersByTime(JUST_ACKED_MS)
    await w.vm.$nextTick()
    expect(w.get('[data-test="acked"]').classes()).not.toContain('just')
    expect(w.text()).not.toContain('방금')
    expect(w.text()).toContain('확인함 · 00000001')
  })
  it('오래전에 확인한 것은 처음부터 보통 글자', () => {
    const w = mount(AckRow, { props: { alert: fault(acked) } })
    expect(w.get('[data-test="acked"]').classes()).not.toContain('just')
  })
  it('확인 실패는 그 줄에 오류 + 다시 누를 수 있는 버튼', () => {
    const w = mount(AckRow, {
      props: {
        alert: fault(),
        canAck: true,
        need: true,
        error: '확인을 보내지 못했습니다: 권한 없음',
      },
    })
    expect(w.get('[data-test="ack-error"]').text()).toContain('권한 없음')
    expect(w.get('[data-test="ack-error"]').attributes('role')).toBe('alert')
    expect(w.get('[data-test="ack"]').attributes('disabled')).toBeUndefined()
  })
  it('오류가 없으면 오류 줄도 없다', () => {
    const w = mount(AckRow, { props: { alert: fault(), canAck: true, need: true } })
    expect(w.find('[data-test="ack-error"]').exists()).toBe(false)
  })
})

describe('카드 흐리게', () => {
  it('확인한 권고 카드·AGV 카드는 is-acked, 확인 전·해제는 아니다', () => {
    const card = (c, props) => mount(c, { props }).get('article').classes()
    expect(card(LineStopRiskCard, { alert: lsr(acked) })).toContain('is-acked')
    expect(card(LineStopRiskCard, { alert: lsr() })).not.toContain('is-acked')
    expect(card(LineStopRiskCard, { alert: lsr({ ...acked, state: 'CLEARED' }) })).not.toContain(
      'is-acked',
    )
    expect(
      card(InspectionIdleCard, { alert: lsr({ ...acked, id: 'I1', kind: 'INSPECTION_IDLE' }) }),
    ).toContain('is-acked')
    const [issue] = agvIssues([stall(acked)], {}, {})
    expect(card(AgvIssueCard, { issue })).toContain('is-acked')
  })
  it('카드에 확인 실패를 보인다', () => {
    const w = mount(LineStopRiskCard, {
      props: { alert: lsr(), canAck: true, ackError: '확인을 보내지 못했습니다: x' },
    })
    expect(w.get('[data-test="ack-error"]').text()).toContain('x')
  })
})

describe('AlertPanel 확인한 카드', () => {
  it('경보 칸: 확인한 것은 확인 전 것 아래로, 흐리게 (위험이어도)', () => {
    const w = mount(AlertPanel, {
      props: {
        alerts: [fault({ id: 'E1', level: 'CRITICAL', ...acked }), fault({ id: 'E2' })],
        canAck: true,
      },
    })
    const rows = w.findAll('[data-test="alert-row"]')
    expect(rows.map((r) => r.classes().includes('is-acked'))).toEqual([false, true])
  })
  it('AGV 칸: 확인한 이상은 확인 전 것 아래로 (위험이어도)', () => {
    const w = mount(AlertPanel, {
      props: {
        alerts: [
          stall({ id: 'S1', target: 'AGV-B01', level: 'CRITICAL', ...acked }),
          stall({ id: 'S2', target: 'AGV-B02' }),
        ],
        canAck: true,
      },
    })
    const cards = w.findAll('[data-test="issue-card"]')
    expect(cards.map((c) => c.classes().includes('is-acked'))).toEqual([false, true])
  })
  it('확인 실패는 그 경보 카드에만', () => {
    const w = mount(AlertPanel, {
      props: {
        alerts: [fault({ id: 'E1' }), fault({ id: 'E2', target: 'S2-EQ2' }), stall()],
        canAck: true,
        ackErrors: { E2: '확인을 보내지 못했습니다: E2', S1: '확인을 보내지 못했습니다: S1' },
      },
    })
    const errs = w.findAll('[data-test="ack-error"]').map((e) => e.text())
    expect(errs).toHaveLength(2)
    const e2 = w.findAll('[data-test="alert-row"]').find((r) => r.text().includes('S2-EQ2'))
    expect(e2.get('[data-test="ack-error"]').text()).toContain('E2')
    expect(w.get('[data-test="issue-card"] [data-test="ack-error"]').text()).toContain('S1')
  })
})
