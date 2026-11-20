// T3-76 화면: AGV 이상 카드(5가지·심각도별 모양), 권고 카드 안 원인 줄, 경보 서랍 AGV 칸·묶기, AGV 카드·작업 줄
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { enableAutoUnmount, mount } from '@vue/test-utils'
import AgvIssueCard from '../AgvIssueCard.vue'
import { agvIssues } from '../agvIssues'
import AlertPanel from '../AlertPanel.vue'
import LineStopRiskCard from '../LineStopRiskCard.vue'
import AgvCard from '../../cards/AgvCard.vue'

const T = Date.parse('2026-11-19T10:00:00+09:00')
const stall = (o = {}) => ({
  id: 'S1',
  kind: 'AGV_STALLED',
  level: 'WARNING',
  state: 'OPEN',
  target: 'AGV-B04',
  targetKind: 'AGV',
  node: 'D_Q1',
  taskId: 'T-0101',
  since: T - 180_000,
  openedAt: T - 160_000,
  updatedAt: T - 160_000,
  causes: [],
  suggestions: ['OBSTACLE_CHECK'],
  ackedBy: null,
  ackedAt: null,
  ...o,
})
const lsr = (o = {}) => ({
  id: 'R1',
  kind: 'LINE_STOP_RISK',
  level: 'CRITICAL',
  state: 'OPEN',
  title: '메인 라인 정지 권고',
  marginSec: -5,
  causes: ['AGV-B04 진행 없음 · D_Q1', 'S2 셀 만차'],
  causeCodes: [],
  suggestions: [],
  openedAt: T - 30_000,
  updatedAt: T - 30_000,
  ...o,
})

beforeEach(() => {
  vi.useFakeTimers()
  vi.setSystemTime(T)
})
enableAutoUnmount(afterEach) // 1초 타이머가 다음 시험으로 넘어가지 않게
afterEach(() => vi.useRealTimers())

// 진행 없음 경보 하나 → AGV 이상 하나 (agv·task를 같이 줄 수 있다)
const issueOf = (alert, agv = null, tasks = {}) =>
  agvIssues(alert ? [alert] : [], agv ? { [agv.agvId]: agv } : {}, tasks)[0]

describe('AgvIssueCard', () => {
  it('무엇·어디·언제부터·무엇을·확인 버튼 (이유 모름 = 위험, 현장 확인 순서)', () => {
    const w = mount(AgvIssueCard, { props: { issue: issueOf(stall()), canAck: true } })
    expect(w.text()).toContain('AGV 진행 없음 · 이유 모름')
    expect(w.get('[data-test="issue-severity"]').text()).toBe('위험')
    expect(w.attributes('data-severity')).toBe('CRITICAL')
    expect(w.get('[data-test="issue-where"]').text()).toBe('AGV-B04 · D_Q1')
    expect(w.get('[data-test="issue-since"]').text()).toBe('3분째')
    expect(w.text()).toContain('09:57:00부터')
    expect(w.text()).toContain('T-0101')
    expect(w.findAll('[data-test="issue-checklist"] li').map((l) => l.text())).toEqual([
      '앞 장애물·사람',
      '비상정지 버튼',
      '다른 AGV와 막힘',
      '바퀴·적재물',
    ])
    expect(w.find('[data-test="ack"]').exists()).toBe(true)
  })
  it('언제부터는 1초마다 늘어난다', async () => {
    const w = mount(AgvIssueCard, { props: { issue: issueOf(stall()) } })
    vi.advanceTimersByTime(60_000)
    await w.vm.$nextTick()
    expect(w.get('[data-test="issue-since"]').text()).toBe('4분째')
  })
  it('어디를 누르면 locate, 확인을 누르면 ack', async () => {
    const w = mount(AgvIssueCard, { props: { issue: issueOf(stall()), canAck: true } })
    await w.get('[data-test="issue-where"]').trigger('click')
    await w.get('[data-test="ack"]').trigger('click')
    expect(w.emitted('locate')[0]).toEqual(['AGV-B04'])
    expect(w.emitted('ack')[0]).toEqual(['S1'])
  })
  it('확인한 사람·시각, 권한 없으면 "아직 아무도"', () => {
    const done = mount(AgvIssueCard, {
      props: {
        issue: issueOf(stall({ state: 'ACKED', ackedBy: '김관제', ackedAt: T - 60_000 })),
      },
    })
    expect(done.get('[data-test="acked"]').text()).toContain('김관제')
    expect(done.get('[data-test="acked"]').text()).toContain('09:59:00')
    const wait = mount(AgvIssueCard, { props: { issue: issueOf(stall()), canAck: false } })
    expect(wait.find('[data-test="issue-unacked"]').exists()).toBe(true)
  })
  it('경보에 위치·작업이 없으면 AGV 상태로 채운다', () => {
    const agv = { agvId: 'AGV-B04', comm: 'OK', errors: [], lastNodeId: 'N7', taskId: 'T-9' }
    const w = mount(AgvIssueCard, {
      props: { issue: issueOf(stall({ node: null, taskId: null }), agv) },
    })
    expect(w.get('[data-test="issue-where"]').text()).toBe('AGV-B04 · N7')
    expect(w.text()).toContain('T-9')
  })
  it('AGV 오류(서버 경보 아님) → 이유·조치, 확인 버튼 대신 "확인 기록 없음"', () => {
    const agv = {
      agvId: 'AGV-P01',
      comm: 'OK',
      errors: [{ code: 'actionError', text: '하역 대상이 다름' }],
    }
    const w = mount(AgvIssueCard, { props: { issue: issueOf(null, agv), canAck: true } })
    expect(w.text()).toContain('적재·하역 실패')
    expect(w.get('[data-test="issue-reasons"]').text()).toBe('하역 대상이 다름')
    expect(w.get('[data-test="issue-actions"]').text()).toContain(
      'FMS 담당에게 작업 다시 지시 요청',
    )
    expect(w.find('[data-test="ack"]').exists()).toBe(false)
    expect(w.find('[data-test="issue-derived"]').exists()).toBe(true)
  })
  it('주의는 주황 띠, 알림은 한 줄(언제부터·무엇을 없음)', () => {
    const agv = { agvId: 'AGV-P02', comm: 'OK', errors: [] }
    const task = (blockCause) => ({
      t: { taskId: 't', status: 'BLOCKED', agvId: 'AGV-P02', blockCause, updatedAt: T },
    })
    const warn = mount(AgvIssueCard, { props: { issue: issueOf(null, agv, task('AGV_LOST')) } })
    expect(warn.classes()).toContain('st-warning')
    expect(warn.get('[data-test="issue-severity"]').text()).toBe('주의')
    const info = mount(AgvIssueCard, {
      props: { issue: issueOf(null, agv, task('ORDER_CANCELLED')) },
    })
    expect(info.classes()).toContain('compact')
    expect(info.get('[data-test="issue-severity"]').text()).toBe('알림')
    expect(info.find('[data-test="issue-since"]').exists()).toBe(false)
    expect(info.find('[data-test="issue-actions"]').exists()).toBe(false)
  })
})

describe('LineStopRiskCard 원인 줄', () => {
  const cause = { alert: stall(), agvId: 'AGV-B04', node: 'D_Q1', since: T - 180_000 }
  it('원인: AGV · 노드 · N분째, 아래 원인 목록에서는 겹치는 줄을 뺀다', () => {
    const w = mount(LineStopRiskCard, { props: { alert: lsr(), stalled: [cause], canAck: true } })
    const line = w.get('[data-test="stalled-cause"]')
    expect(line.text()).toContain('AGV-B04 진행 없음 · D_Q1 · 3분째')
    // 진행 없음 AGV 는 위험(빨강)이다. 배너·3D 이름표와 같은 색으로, 권고 카드가 주의(주황)여도 원인 칸은 빨강
    expect(line.classes()).toContain('st-critical')
    expect(line.get('b.is-critical').text()).toBe('3분째')
    expect(line.find('.is-warning').exists()).toBe(false)
    expect(w.text()).toContain('S2 셀 만차')
    expect(w.text().match(/AGV-B04/g)).toHaveLength(1)
  })
  it('원인 줄을 누르면 locate, 진행 없음 확인은 그 경보 id로 ack', async () => {
    const w = mount(LineStopRiskCard, { props: { alert: lsr(), stalled: [cause], canAck: true } })
    await w.get('[data-test="stalled-cause"] .ov-link').trigger('click')
    await w.get('[data-test="stalled-cause-ack"]').trigger('click')
    expect(w.emitted('locate')[0]).toEqual(['AGV-B04'])
    expect(w.emitted('ack')[0]).toEqual(['S1'])
  })
  it('원인이 없으면 줄도 없고 예전처럼', () => {
    const w = mount(LineStopRiskCard, { props: { alert: lsr() } })
    expect(w.find('[data-test="stalled-cause"]').exists()).toBe(false)
    expect(w.text()).toContain('AGV-B04 진행 없음 · D_Q1')
  })
})

describe('AlertPanel', () => {
  it('권고의 원인인 진행 없음은 권고 카드 안에만, 따로 카드 없음', () => {
    const w = mount(AlertPanel, { props: { alerts: [lsr(), stall()], canAck: true } })
    expect(w.find('[data-test="stalled-cause"]').exists()).toBe(true)
    expect(w.find('[data-test="issue-card"]').exists()).toBe(false)
  })
  it('권고와 상관없는 진행 없음은 AGV 칸 카드', () => {
    const w = mount(AlertPanel, {
      props: { alerts: [lsr({ causes: ['S2 셀 만차'] }), stall()] },
    })
    expect(w.findAll('[data-test="issue-card"]')).toHaveLength(1)
    expect(w.find('[data-test="stalled-cause"]').exists()).toBe(false)
  })
  it('같은 종류 3개 이상은 묶고 누르면 펼친다', async () => {
    const list = ['A', 'B', 'C'].map((k) => stall({ id: k, target: `AGV-P0${k}` }))
    const w = mount(AlertPanel, { props: { alerts: list } })
    const g = w.get('[data-test="issue-group"]')
    expect(g.text()).toContain('AGV 진행 없음 · 이유 모름 3대')
    expect(w.findAll('[data-test="issue-card"]')).toHaveLength(0)
    await g.trigger('click')
    expect(w.findAll('[data-test="issue-card"]')).toHaveLength(3)
  })
  it('locate를 위로 넘긴다', async () => {
    const w = mount(AlertPanel, { props: { alerts: [stall()] } })
    await w.get('[data-test="issue-where"]').trigger('click')
    expect(w.emitted('locate')[0]).toEqual(['AGV-B04'])
  })
  it('AGV 칸: 위험 → 주의 → 알림 순서, 통신 끊김 경보는 경보 칸에서 빠진다', () => {
    const lost = {
      id: 'C1',
      kind: 'COMM_LOST',
      level: 'WARNING',
      state: 'OPEN',
      target: 'AGV-P09',
      targetKind: 'AGV',
      openedAt: T - 5_000,
      causes: [],
      suggestions: [],
    }
    const fault = { id: 'E1', kind: 'EQUIP_FAULT', level: 'CRITICAL', state: 'OPEN', target: 'S2' }
    const agvs = {
      'AGV-P01': { agvId: 'AGV-P01', comm: 'OK', errors: [{ code: 'actionError', text: '' }] },
      'AGV-P09': { agvId: 'AGV-P09', comm: 'LOST', errors: [], loads: [] },
    }
    const tasks = {
      t: { taskId: 't', status: 'BLOCKED', agvId: 'AGV-P05', blockCause: 'ORDER_CANCELLED' },
    }
    const w = mount(AlertPanel, { props: { alerts: [lost, fault], agvs, tasks } })
    const cards = w.findAll('[data-test="issue-card"]')
    expect(cards.map((c) => c.attributes('data-severity'))).toEqual(['CRITICAL', 'WARNING', 'INFO'])
    const rows = w.findAll('[data-test="alert-row"]')
    expect(rows).toHaveLength(1)
    expect(rows[0].text()).toContain('S2')
  })
  it('칸 순서: AGV → 라인 → 경보 (11/19 AGV를 맨 위로)', () => {
    const w = mount(AlertPanel, { props: { alerts: [lsr()] } })
    const titles = w.findAll('.ov-sec-title').map((t) => t.text().split(' ')[0])
    expect(titles).toEqual(['AGV', '라인', '경보'])
  })
  it('AGV 이상이 없으면 "AGV 이상 없음"', () => {
    const w = mount(AlertPanel, { props: { alerts: [] } })
    expect(w.text()).toContain('AGV 이상 없음')
  })
})

describe('AgvCard 진행 없음 줄', () => {
  const agv = { agvId: 'AGV-B04', kind: 'BODY', comm: 'OK', errors: [], loads: [] }
  it('진행 없음 N분째 · 위치', () => {
    const w = mount(AgvCard, { props: { agv, stalled: stall() } })
    expect(w.get('[data-test="agv-stalled"]').text()).toBe('3분째 · D_Q1')
  })
  it('없으면 줄도 없다', () => {
    const w = mount(AgvCard, { props: { agv } })
    expect(w.find('[data-test="agv-stalled"]').exists()).toBe(false)
  })
})
