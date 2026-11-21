// T3-76 AGV 이상 심각도: 백엔드가 이미 주는 값(통신 끊김 경보, AGV errors, task BLOCKED·block_cause)으로
// AGV 한 대당 이상 하나를 만들고 위험·주의·알림으로 나눈다. 이유를 모르면 위험.
import { describe, expect, it } from 'vitest'
import {
  agvBannerItems,
  agvIssueMap,
  agvIssues,
  groupIssues,
  issueFocusKey,
  issueRing,
} from '../agvIssues'

const T = Date.parse('2026-11-19T10:00:00+09:00')
const agv = (o = {}) => ({
  agvId: 'AGV-B01',
  kind: 'BODY',
  comm: 'OK',
  errors: [],
  loads: [],
  lastNodeId: 'N1',
  taskId: null,
  ...o,
})
const agvs = (...list) => Object.fromEntries(list.map((a) => [a.agvId, a]))
const task = (o = {}) => ({
  taskId: 'T-1',
  status: 'BLOCKED',
  blockCause: null,
  agvId: 'AGV-B01',
  updatedAt: T - 30_000,
  ...o,
})
const tasks = (...list) => Object.fromEntries(list.map((t) => [t.taskId, t]))
const commLost = (items = [], o = {}) => ({
  id: 'C1',
  kind: 'COMM_LOST',
  level: 'WARNING',
  state: 'OPEN',
  target: 'AGV-B01',
  targetKind: 'AGV',
  openedAt: T - 60_000,
  causes: items.map((i) => i.text),
  causeItems: items,
  suggestions: ['현장 확인 필요: AGV-B01을(를) 노드 N1 부근에서 확인'],
  ...o,
})
const ITEMS = {
  comm: { code: 'COMM_LOST', text: 'AGV-B01 신호 없음 · 서버 마지막 수신 09:59:00' },
  node: { code: 'AGV_LAST_NODE', text: '끊기기 직전 위치: 노드 N1' },
  transfer: { code: 'AGV_TRANSFER', text: '끊기기 직전 작업: 운반 중 T-1 · 단계 TO_PICKUP' },
  noTransfer: { code: 'AGV_NO_TRANSFER', text: '끊기기 직전 작업: 운반 중 아님' },
  unknown: { code: 'AGV_TASK_UNKNOWN', text: '끊기기 직전 작업: 확인 불가' },
  loaded: { code: 'AGV_LOAD', text: '끊기기 직전 적재(AGV 보고): 차체 PV5-0003' },
  empty: { code: 'AGV_LOAD', text: '끊기기 직전 적재(AGV 보고): 없음' },
}
const stall = (o = {}) => ({
  id: 'S1',
  kind: 'AGV_STALLED',
  level: 'WARNING',
  state: 'OPEN',
  target: 'AGV-B01',
  targetKind: 'AGV',
  node: 'D_Q1',
  since: T - 180_000,
  openedAt: T - 160_000,
  causes: [],
  suggestions: [],
  ...o,
})
const one = (...args) => {
  const list = agvIssues(...args)
  expect(list).toHaveLength(1)
  return list[0]
}

describe('통신 끊김 경보', () => {
  it('운반 중이 아니고 적재 없음 → 주의, 경보를 들고 있어 확인할 수 있다', () => {
    const a = commLost([ITEMS.comm, ITEMS.node, ITEMS.noTransfer, ITEMS.empty])
    const i = one([a], agvs(agv({ comm: 'LOST' })), {})
    expect(i).toMatchObject({ agvId: 'AGV-B01', severity: 'WARNING', code: 'COMM_LOST', alert: a })
    expect(i.title).toBe('통신 끊김')
    expect(i.since).toBe(T - 60_000)
    expect(i.actions).toEqual(['현장 확인 필요: AGV-B01을(를) 노드 N1 부근에서 확인'])
  })
  it('적재 보고가 있으면 위험 (다른 AGV에 넘길 수 없다)', () => {
    const a = commLost([ITEMS.comm, ITEMS.node, ITEMS.transfer, ITEMS.loaded])
    expect(one([a], agvs(agv({ comm: 'LOST' })), {})).toMatchObject({
      severity: 'CRITICAL',
      code: 'COMM_LOST_LOADED',
      title: '통신 끊김 · 적재 중',
    })
  })
  it('운반 여부를 모르면 위험', () => {
    const a = commLost([ITEMS.comm, ITEMS.node, ITEMS.unknown, ITEMS.empty])
    expect(one([a], agvs(agv({ comm: 'LOST' })), {})).toMatchObject({
      severity: 'CRITICAL',
      code: 'COMM_LOST_UNKNOWN',
    })
  })
  it('원인 코드가 없으면(가짜·옛 형식) AGV 마지막 적재로 본다', () => {
    const a = commLost([], { causes: ['5초 넘게 상태 메시지 없음'], causeItems: undefined })
    const loaded = agv({ comm: 'LOST', loads: [{ loadId: 'PV5-1', loadType: 'BODY' }] })
    expect(one([a], agvs(loaded), {}).severity).toBe('CRITICAL')
    expect(one([a], agvs(agv({ comm: 'LOST' })), {}).severity).toBe('WARNING')
  })
  it('같은 AGV의 재배정 대기(AGV_LOST) task는 겹치므로 따로 이유를 만들지 않는다', () => {
    const a = commLost([ITEMS.comm, ITEMS.noTransfer, ITEMS.empty])
    const i = one([a], agvs(agv({ comm: 'LOST' })), tasks(task({ blockCause: 'AGV_LOST' })))
    expect(i.reasons.map((r) => r.code)).toEqual(['COMM_LOST'])
  })
  it('해제된 경보는 이상이 아니다', () => {
    expect(agvIssues([commLost([], { state: 'CLEARED' })], agvs(agv()), {})).toEqual([])
  })
})

describe('AGV errors', () => {
  it('actionError → 위험 적재·하역 실패, 설명은 AGV 글자 그대로', () => {
    const e = { code: 'actionError', text: '하역 대상 loadId/type이 현재 적재물과 다름' }
    const i = one([], agvs(agv({ errors: [e] })), {})
    expect(i).toMatchObject({ severity: 'CRITICAL', code: 'ACTION_ERROR', title: '적재·하역 실패' })
    expect(i.alert).toBe(null)
    expect(i.reasons[0].detail).toBe('하역 대상 loadId/type이 현재 적재물과 다름')
  })
  it('orderError·validationError → 주의 주문 거부', () => {
    for (const code of ['orderError', 'validationError'])
      expect(one([], agvs(agv({ errors: [{ code, text: 'x' }] })), {})).toMatchObject({
        severity: 'WARNING',
        code: 'ORDER_REJECTED',
      })
  })
  it('모르는 오류 종류 → 위험, 현장 확인 순서', () => {
    const i = one([], agvs(agv({ errors: [{ code: 'wheelSlip', text: '바퀴 미끄러짐' }] })), {})
    expect(i).toMatchObject({ severity: 'CRITICAL', code: 'AGV_ERROR_UNKNOWN', checklist: true })
    expect(i.reasons[0].detail).toBe('wheelSlip · 바퀴 미끄러짐')
  })
  it('가짜 모드의 작업 표시(LOADING·UNLOADING·CHARGING)는 오류가 아니다', () => {
    for (const code of ['LOADING', 'UNLOADING', 'CHARGING'])
      expect(agvIssues([], agvs(agv({ errors: [{ code, text: '' }] })), {})).toEqual([])
  })
  it('오류가 없으면 이상도 없다', () => {
    expect(agvIssues([], agvs(agv()), {})).toEqual([])
  })
})

describe('task BLOCKED', () => {
  it('적재한 채 주문 취소 → 위험', () => {
    const i = one([], agvs(agv()), tasks(task({ blockCause: 'ORDER_CANCELLED_LOADED' })))
    expect(i).toMatchObject({ severity: 'CRITICAL', code: 'CANCELLED_LOADED', taskId: 'T-1' })
    expect(i.since).toBe(T - 30_000)
  })
  it('빈 차 주문 취소 → 알림', () => {
    expect(one([], agvs(agv()), tasks(task({ blockCause: 'ORDER_CANCELLED' }))).severity).toBe(
      'INFO',
    )
  })
  it('통신 끊김 경보 없이 AGV_LOST로 막힘 → 주의 재배정 대기', () => {
    expect(one([], agvs(agv()), tasks(task({ blockCause: 'AGV_LOST' })))).toMatchObject({
      severity: 'WARNING',
      code: 'REASSIGN_WAIT',
    })
  })
  it('이유가 없거나 모르는 글자 → 위험, 받은 글자를 그대로', () => {
    expect(one([], agvs(agv()), tasks(task({ blockCause: null })))).toMatchObject({
      severity: 'CRITICAL',
      code: 'BLOCKED_UNKNOWN',
      checklist: true,
    })
    const i = one([], agvs(agv()), tasks(task({ blockCause: 'DOOR_CLOSED' })))
    expect(i.reasons[0].detail).toContain('DOOR_CLOSED')
  })
  it('교차로·통로 점유 대기는 FMS가 자동 처리하므로 알림(사람 출동 아님), 위험으로 띄우지 않는다', () => {
    for (const cause of ['INTERSECTION_OCCUPIED', 'EDGE_OCCUPIED']) {
      const i = one([], agvs(agv()), tasks(task({ blockCause: cause })))
      expect(i).toMatchObject({ severity: 'INFO', code: 'TRAFFIC_WAIT', taskId: 'T-1' })
      expect(i.checklist).toBeFalsy()
    }
  })
  it('교착 의심·경로 확인은 주의(FMS 담당 확인)', () => {
    expect(one([], agvs(agv()), tasks(task({ blockCause: 'DEADLOCK_SUSPECTED' })))).toMatchObject({
      severity: 'WARNING',
      code: 'TRAFFIC_DEADLOCK',
    })
    expect(one([], agvs(agv()), tasks(task({ blockCause: 'ROUTE_BLOCKED' })))).toMatchObject({
      severity: 'WARNING',
      code: 'TRAFFIC_ROUTE',
    })
  })
  it('막히지 않은 task·AGV가 없는 task는 보지 않는다', () => {
    expect(agvIssues([], agvs(agv()), tasks(task({ status: 'TO_PICKUP' })))).toEqual([])
    expect(agvIssues([], {}, tasks(task({ agvId: null })))).toEqual([])
  })
})

describe('진행 없음 경보 (백엔드 나오기 전엔 가짜 모드)', () => {
  it('이유를 모르면 위험 + 현장 확인 순서', () => {
    const i = one([stall()], agvs(agv()), {})
    expect(i).toMatchObject({
      severity: 'CRITICAL',
      code: 'STALLED_UNKNOWN',
      title: 'AGV 진행 없음 · 이유 모름',
      checklist: true,
      node: 'D_Q1',
      since: T - 180_000,
    })
  })
  it('AGV 오류가 있으면 그 이유와 심각도를 쓰고 경보는 그대로 들고 있다', () => {
    const s = stall()
    const i = one([s], agvs(agv({ errors: [{ code: 'orderError', text: '거부' }] })), {})
    expect(i).toMatchObject({ severity: 'WARNING', code: 'ORDER_REJECTED', alert: s })
    expect(i.title).toBe('AGV 진행 없음 · 주문 거부')
  })
  it('정지 권고 안에 들어간 진행 없음은 빼라고 하면 뺀다', () => {
    expect(agvIssues([stall()], agvs(agv()), {}, { skipAlertIds: ['S1'] })).toEqual([])
  })
})

describe('한 대에 이유가 여럿 · 정렬 · 같은 입력', () => {
  it('가장 심각한 것이 제목, 나머지는 reasons에', () => {
    const a = commLost([ITEMS.comm, ITEMS.noTransfer, ITEMS.empty])
    const i = one(
      [a],
      agvs(agv({ comm: 'LOST' })),
      tasks(task({ blockCause: 'ORDER_CANCELLED_LOADED' })),
    )
    expect(i.severity).toBe('CRITICAL')
    expect(i.code).toBe('CANCELLED_LOADED')
    expect(i.alert).toBe(a) // 확인은 서버 경보로
    expect(i.reasons.map((r) => r.code)).toEqual(['CANCELLED_LOADED', 'COMM_LOST'])
  })
  it('위험 → 주의 → 알림, 같은 단계면 오래된 것 먼저', () => {
    const list = agvIssues(
      [],
      agvs(
        agv({ agvId: 'AGV-P01', errors: [{ code: 'orderError', text: '' }] }),
        agv({ agvId: 'AGV-P02' }),
        agv({ agvId: 'AGV-P03' }),
        agv({ agvId: 'AGV-P04' }),
      ),
      tasks(
        task({ taskId: 'a', agvId: 'AGV-P02', blockCause: 'ORDER_CANCELLED' }),
        task({ taskId: 'b', agvId: 'AGV-P03', blockCause: null, updatedAt: T - 10_000 }),
        task({ taskId: 'c', agvId: 'AGV-P04', blockCause: null, updatedAt: T - 90_000 }),
      ),
    )
    expect(list.map((i) => i.agvId)).toEqual(['AGV-P04', 'AGV-P03', 'AGV-P01', 'AGV-P02'])
  })
  it('같은 입력을 두 번 넣으면 같은 결과, 빈 값이면 빈 목록', () => {
    const args = [[stall()], agvs(agv()), tasks(task({ blockCause: 'AGV_LOST' }))]
    expect(agvIssues(...args)).toEqual(agvIssues(...args))
    expect(agvIssues()).toEqual([])
    expect(agvIssues(null, null, null)).toEqual([])
  })
  it('agvIssueMap은 AGV ID로 찾게 한다', () => {
    const m = agvIssueMap([stall()], agvs(agv()), {})
    expect(Object.keys(m)).toEqual(['AGV-B01'])
  })
})

describe('묶기 · 3D 고리', () => {
  it('같은 이유 3대부터 묶는다', () => {
    const list = ['1', '2', '3'].map((n) =>
      agv({ agvId: `AGV-P0${n}`, errors: [{ code: 'actionError', text: '' }] }),
    )
    const rows = groupIssues(agvIssues([], agvs(...list), {}))
    expect(rows).toHaveLength(1)
    expect(rows[0]).toMatchObject({ label: '적재·하역 실패 3대', severity: 'CRITICAL' })
    expect(groupIssues(agvIssues([], agvs(...list.slice(0, 2)), {}))).toHaveLength(2)
  })
  it('고리: 위험 빨강, 미확인 경보면 퍼짐, 주의 주황, 알림은 없음', () => {
    expect(issueRing(one([stall()], agvs(agv()), {}))).toEqual({ tone: 'critical', pulse: true })
    expect(issueRing(one([stall({ state: 'ACKED' })], agvs(agv()), {}))).toEqual({
      tone: 'critical',
      pulse: false,
    })
    const derived = one([], agvs(agv({ errors: [{ code: 'actionError', text: '' }] })), {})
    expect(issueRing(derived)).toEqual({ tone: 'critical', pulse: false }) // 확인할 수 없는 것은 퍼지지 않음
    expect(issueRing(one([], agvs(agv()), tasks(task({ blockCause: 'AGV_LOST' }))))).toEqual({
      tone: 'warning',
      pulse: false,
    })
    expect(issueRing(one([], agvs(agv()), tasks(task({ blockCause: 'ORDER_CANCELLED' }))))).toBe(
      null,
    )
    expect(issueRing(null)).toBe(null)
  })
})

describe('AGV 위험 배너 (T3-76, 11/19)', () => {
  it('위험만, 미확인 서버 경보와 확인 버튼 없는 이상', () => {
    const list = agvIssues(
      [stall(), commLost([ITEMS.comm, ITEMS.noTransfer, ITEMS.empty], { target: 'AGV-B02' })],
      agvs(
        agv(),
        agv({ agvId: 'AGV-B02', comm: 'LOST' }),
        agv({ agvId: 'AGV-P01', errors: [{ code: 'actionError', text: '하역 대상이 다름' }] }),
        agv({ agvId: 'AGV-P02', errors: [{ code: 'orderError', text: '' }] }),
      ),
      {},
    )
    const items = agvBannerItems(list)
    expect(items.map((i) => i.agvId)).toEqual(['AGV-B01', 'AGV-P01']) // 통신 끊김·주문 거부는 주의라 빠짐
    expect(items[0]).toMatchObject({
      id: 'agv-AGV-B01',
      kindLabel: 'AGV 위험',
      title: 'AGV-B01 · AGV 진행 없음 · 이유 모름',
      target: 'D_Q1',
      ts: T - 180_000,
    })
    expect(items[1].title).toBe('AGV-P01 · 적재·하역 실패')
  })
  it('확인한 서버 경보는 배너에서 내려간다', () => {
    const acked = agvIssues([stall({ state: 'ACKED', ackedBy: '김관제' })], agvs(agv()), {})
    expect(agvBannerItems(acked)).toEqual([])
  })
  it('빈 값', () => {
    expect(agvBannerItems(null)).toEqual([])
    expect(agvBannerItems([])).toEqual([])
  })
})

describe('진행 없음 이유는 서버 조치 코드로 (#105 T3-75)', () => {
  const cause = 'AGV-B01 진행 없음: 위치 D_Q1, 작업 T-1(TO_PICKUP), 09:57:00부터 정지'
  const withAction = (code, message) =>
    stall({ causes: [cause], suggestions: [message], actionCodes: [code], node: null })
  it('OBSTACLE_CHECK → 경로 중간 정지, 위험, 현장 확인 순서, 이유 줄은 서버 원인 문구', () => {
    const i = one([withAction('OBSTACLE_CHECK', 'AGV-B01 주변 장애물 확인')], agvs(agv()), {})
    expect(i).toMatchObject({
      severity: 'CRITICAL',
      code: 'STALLED_MID_ROUTE',
      title: 'AGV 진행 없음 · 경로 중간 정지',
      checklist: true,
      node: 'N1', // 서버는 위치 필드가 없어 AGV 마지막 노드
    })
    expect(i.reasons[0].detail).toBe(cause)
  })
  it('CALL_FMS → 작업 상태 불일치, 위험, 서버 조치 문구', () => {
    const i = one(
      [withAction('CALL_FMS', 'FMS 담당 호출: AGV-B01 작업 상태 불일치')],
      agvs(agv()),
      {},
    )
    expect(i).toMatchObject({
      severity: 'CRITICAL',
      code: 'STALLED_STATE_MISMATCH',
      checklist: false,
    })
    expect(i.actions).toEqual(['FMS 담당 호출: AGV-B01 작업 상태 불일치'])
  })
  it('FIELD_CHECK → 현장 확인 필요, 위험, 서버 조치 문구', () => {
    const i = one([withAction('FIELD_CHECK', 'AGV-B01 현장 확인(D_Q1)')], agvs(agv()), {})
    expect(i).toMatchObject({ code: 'STALLED_FIELD_CHECK', checklist: false })
    expect(i.actions).toEqual(['AGV-B01 현장 확인(D_Q1)'])
  })
  it('AGV 오류가 같이 있으면 그 이유가 우선(기존과 같음)', () => {
    const i = one(
      [withAction('FIELD_CHECK', 'x')],
      agvs(agv({ errors: [{ code: 'actionError', text: '하역 대상이 다름' }] })),
      {},
    )
    expect(i.code).toBe('ACTION_ERROR')
  })
})

// 3D AGV 이름표를 누르면 서랍이 그 이상 카드로 간다: 경보가 있으면 경보 id, 없으면(AGV 오류·작업 막힘) agv-<AGV id>
describe('issueFocusKey', () => {
  it('경보가 있는 이상은 경보 id, 없으면 agv-AGV id (배너 id와 같은 규칙)', () => {
    expect(issueFocusKey({ agvId: 'AGV-B01', alert: { id: 'S1' } })).toBe('S1')
    expect(issueFocusKey({ agvId: 'AGV-B01', alert: null })).toBe('agv-AGV-B01')
    expect(issueFocusKey({ agvId: 'AGV-B01' })).toBe('agv-AGV-B01')
    expect(issueFocusKey(null)).toBeNull()
  })
})
