// T3-76 AGV 진행 없음: 경보 단계·배너, 진행 없음 찾기·글자, 권고 원인 연결, 묶기, 3D 이름표, 매퍼
import { describe, expect, it } from 'vitest'
import {
  alertTier,
  bannerItems,
  groupAlerts,
  stalledByAgv,
  stalledCauseOf,
  stalledInfo,
} from '../summary'
import { ALERT_KIND_LABEL, sinceText } from '../format'
import { agvTag } from '../../scene/sceneLayout'
import { mapAlert } from '@/api/mappers'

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
  causes: [],
  suggestions: [],
  ackedBy: null,
  ackedAt: null,
  ...o,
})
const lsr = (o = {}) => ({
  id: 'R1',
  kind: 'LINE_STOP_RISK',
  level: 'CRITICAL',
  state: 'OPEN',
  causes: ['AGV-B04 진행 없음 · D_Q1', 'S2 셀 만차'],
  causeCodes: [],
  ...o,
})

describe('sinceText', () => {
  it('초 · 분 · 시간 경계', () => {
    expect(sinceText(T, T)).toBe('0초째')
    expect(sinceText(T - 59_999, T)).toBe('59초째')
    expect(sinceText(T - 60_000, T)).toBe('1분째')
    expect(sinceText(T - 3_600_000 - 5 * 60_000, T)).toBe('1시간 5분째')
  })
  it('시작을 모르면 빈 글자, 미래 시각은 0초째', () => {
    expect(sinceText(null, T)).toBe('')
    expect(sinceText(T + 5000, T)).toBe('0초째')
  })
  it('종류 이름이 있다', () => {
    expect(ALERT_KIND_LABEL.AGV_STALLED).toBe('AGV 진행 없음')
  })
})

describe('경보 단계와 배너', () => {
  it('판단 필요 = 정지 권고 CRITICAL·라인 막힘, 그 밖은 조치 필요', () => {
    expect(alertTier(lsr())).toBe('DECIDE')
    expect(alertTier(lsr({ level: 'WARNING' }))).toBe('ACT')
    expect(alertTier({ kind: 'LINE_BLOCKED', level: 'WARNING' })).toBe('DECIDE')
    expect(alertTier(stall({ level: 'CRITICAL' }))).toBe('ACT')
    expect(alertTier({ kind: 'COMM_LOST', level: 'CRITICAL' })).toBe('ACT')
    expect(alertTier(null)).toBeNull()
  })
  it('배너는 판단 필요의 미확인만 — 진행 없음·통신 끊김은 CRITICAL이어도 안 뜬다', () => {
    const items = bannerItems([
      stall({ level: 'CRITICAL' }),
      { id: 'C', kind: 'COMM_LOST', level: 'CRITICAL', state: 'OPEN' },
      lsr(),
      lsr({ id: 'R2', state: 'ACKED' }),
    ])
    expect(items.map((i) => i.id)).toEqual(['R1'])
  })
})

describe('진행 없음 찾기', () => {
  it('열린 것만, AGV별로 가장 최근에 멈춘 것', () => {
    const m = stalledByAgv([
      stall(),
      stall({ id: 'S2', since: T - 10_000 }),
      stall({ id: 'S3', target: 'AGV-P01', state: 'CLEARED' }),
      { id: 'X', kind: 'COMM_LOST', target: 'AGV-B01', state: 'OPEN' },
    ])
    expect(Object.keys(m)).toEqual(['AGV-B04'])
    expect(m['AGV-B04'].id).toBe('S2')
  })
  it('빈 값', () => {
    expect(stalledByAgv(null)).toEqual({})
    expect(stalledByAgv({})).toEqual({})
  })
  it('카드 글자: 경보 값 우선, 없으면 AGV 상태로 채우고 조치 코드는 이름으로', () => {
    expect(stalledInfo(stall({ suggestions: ['OBSTACLE_CHECK', '직접 쓴 문구'] }))).toEqual({
      agvId: 'AGV-B04',
      node: 'D_Q1',
      taskId: 'T-0101',
      since: T - 180_000,
      actions: ['주변 장애물 확인', '직접 쓴 문구'],
    })
    const i = stalledInfo(stall({ node: null, taskId: null, since: null }), {
      lastNodeId: 'N7',
      taskId: 'T-9',
    })
    expect(i).toMatchObject({ node: 'N7', taskId: 'T-9', since: T - 160_000 })
  })
})

describe('정지 권고 원인 연결', () => {
  it('원인 글자에 AGV ID가 있으면 그 진행 없음', () => {
    const all = [lsr(), stall(), stall({ id: 'S9', target: 'AGV-B02' })]
    expect(stalledCauseOf(lsr(), all).map((s) => s.id)).toEqual(['S1'])
  })
  it('원인 코드 AGV_STALLED만 있으면 열린 진행 없음 전부', () => {
    const r = lsr({ causes: ['차체 AGV 부족'], causeCodes: ['AGV_STALLED'] })
    expect(stalledCauseOf(r, [stall()]).map((s) => s.id)).toEqual(['S1'])
  })
  it('관련 없거나 해제된 권고·진행 없음은 연결하지 않는다', () => {
    expect(stalledCauseOf(lsr({ causes: ['S2 셀 만차'] }), [stall()])).toEqual([])
    expect(stalledCauseOf(lsr({ state: 'CLEARED' }), [stall()])).toEqual([])
    expect(stalledCauseOf(lsr(), [stall({ state: 'CLEARED' })])).toEqual([])
    expect(stalledCauseOf(stall(), [stall()])).toEqual([])
  })
})

describe('같은 종류 묶기', () => {
  const s = (id, target) => stall({ id, target })
  it('2개는 그대로, 3개부터 "AGV 진행 없음 3대"로 묶고 미확인 수', () => {
    expect(groupAlerts([s('a', 'A1'), s('b', 'A2')]).every((r) => r.alert)).toBe(true)
    const rows = groupAlerts([
      s('a', 'A1'),
      { id: 'x', kind: 'EQUIP_FAULT', level: 'CRITICAL', state: 'OPEN' },
      s('b', 'A2'),
      s('c', 'A3', {}),
    ])
    expect(rows).toHaveLength(2)
    expect(rows[0]).toMatchObject({ kind: 'AGV_STALLED', label: 'AGV 진행 없음 3대', unack: 3 })
    expect(rows[0].items.map((a) => a.id)).toEqual(['a', 'b', 'c'])
    expect(rows[1].alert.id).toBe('x')
  })
  it('AGV 대상이 아니면 "건"', () => {
    const f = (id) => ({ id, kind: 'EQUIP_FAULT', state: 'OPEN', targetKind: 'EQUIPMENT' })
    expect(groupAlerts([f(1), f(2), f(3)])[0].label).toBe('설비 고장 3건')
    expect(groupAlerts(null)).toEqual([])
  })
})

describe('3D 이름표', () => {
  const agv = { agvId: 'AGV-B04', comm: 'OK', errors: [], batteryPct: 80 }
  it('진행 없음이면 주황 + "진행 없음 N분째"', () => {
    expect(agvTag(agv, null, stall(), T)).toEqual({ text: '진행 없음 3분째', cls: 'is-stalled' })
  })
  it('오류가 같이 있어도 주황, 글자는 둘 다', () => {
    const t = agvTag({ ...agv, errors: [{ text: '장애물' }] }, null, stall(), T)
    expect(t).toEqual({ text: '진행 없음 3분째 · 장애물', cls: 'is-stalled' })
  })
  it('통신 끊김이 먼저(회색)', () => {
    expect(agvTag({ ...agv, comm: 'LOST' }, null, stall(), T)).toEqual({
      text: '통신 끊김',
      cls: 'is-lost',
    })
  })
  it('진행 없음이 아니면 예전 그대로', () => {
    expect(agvTag(agv, null, null, T)).toEqual({ text: '', cls: '' })
  })
  it('AGV 이상 위험이면 빨강 + "위험 · 이유"', () => {
    const issue = { severity: 'CRITICAL', title: '적재·하역 실패' }
    const t = agvTag({ ...agv, errors: [{ text: '하역 대상이 다름' }] }, null, null, T, issue)
    expect(t).toEqual({ text: '위험 · 적재·하역 실패 · 하역 대상이 다름', cls: 'is-danger' })
  })
  it('진행 없음 + 위험이면 이유 대신 N분째', () => {
    const issue = { severity: 'CRITICAL', title: 'AGV 진행 없음 · 이유 모름' }
    expect(agvTag(agv, null, stall(), T, issue)).toEqual({
      text: '위험 · 진행 없음 3분째',
      cls: 'is-danger',
    })
  })
  it('주의는 주황 + 이유, 알림은 글자·색을 바꾸지 않는다', () => {
    expect(agvTag(agv, null, null, T, { severity: 'WARNING', title: '재배정 대기' })).toEqual({
      text: '재배정 대기',
      cls: 'is-stalled',
    })
    expect(agvTag(agv, null, null, T, { severity: 'INFO', title: '주문 취소' })).toEqual({
      text: '',
      cls: '',
    })
  })
  it('끊긴 채 위험이면 회색 점선 + 빨강 "위험"', () => {
    expect(
      agvTag({ ...agv, comm: 'LOST' }, null, null, T, { severity: 'CRITICAL', title: 'x' }),
    ).toEqual({ text: '통신 끊김 · 위험', cls: 'is-lost is-danger' })
  })
})

describe('매퍼', () => {
  // #105(T3-75) alerts.md: 멈춘 시각 since_at, 위치·작업은 별도 필드 없이 원인 문구에만 → 화면은 AGV 상태로 채운다
  it('서버 모양(#105): since_at, 원인·조치 코드', () => {
    const a = mapAlert({
      id: 9,
      type: 'AGV_STALLED',
      level: 'WARNING',
      status: 'OPEN',
      target: 'AGV-B04',
      target_kind: 'AGV',
      causes: [
        {
          code: 'AGV_STALLED',
          message: 'AGV-B04 진행 없음: 위치 D_Q1, 작업 T-0101(TO_PICKUP), 09:57:00부터 정지',
        },
      ],
      actions: [{ code: 'CALL_FMS', message: 'FMS 담당 호출: AGV-B04 작업 상태 불일치' }],
      opened_at: '2026-11-19T09:57:20+09:00',
      since_at: '2026-11-19T09:57:00+09:00',
    })
    expect(a).toMatchObject({
      kind: 'AGV_STALLED',
      targetKind: 'AGV',
      node: null,
      taskId: null,
      since: T - 180_000,
      actionCodes: ['CALL_FMS'],
      suggestions: ['FMS 담당 호출: AGV-B04 작업 상태 불일치'],
    })
    expect(stalledInfo(a, { lastNodeId: 'D_Q1', taskId: 'T-0101' })).toMatchObject({
      node: 'D_Q1',
      taskId: 'T-0101',
    })
  })
  it('이미 화면 모양(actionCodes)이면 그대로', () => {
    const a = mapAlert({
      id: 3,
      type: 'AGV_STALLED',
      suggestions: ['주변 장애물 확인'],
      actionCodes: ['OBSTACLE_CHECK'],
    })
    expect(a.actionCodes).toEqual(['OBSTACLE_CHECK'])
  })
  it('필드가 없으면 null, 언제부터는 opened_at', () => {
    const a = mapAlert({ id: 1, type: 'AGV_STALLED', opened_at: T })
    expect(a).toMatchObject({ node: null, taskId: null, since: T })
    expect(mapAlert({ id: 2, type: 'COMM_LOST' }).since).toBeNull()
  })
})
