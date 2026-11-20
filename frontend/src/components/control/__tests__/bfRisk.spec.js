// T3-81 BF 위험 요약 계산: 정상·주의·위험·확인함(위험 지속)·해소·계산 불가·통신 끊김, 여유 세 종류, 관련 AGV 규칙
import { describe, expect, it } from 'vitest'
import { bfRiskSummary } from '../bfRisk'
import { mapAlert } from '@/api/mappers'

const risk = (o = {}) => ({
  id: 'R1',
  kind: 'LINE_STOP_RISK',
  level: 'WARNING',
  state: 'OPEN',
  target: 'BF',
  openedAt: 1000,
  updatedAt: 2000,
  marginSec: 90,
  marginState: 'NUMBER',
  calc: null,
  causes: [],
  suggestions: [],
  causeNoteCodes: [],
  causeNoteParams: [],
  actionNoteCodes: [],
  actionNoteParams: [],
  ackedBy: null,
  ackedAt: null,
  ...o,
})
const zone = (o = {}) => ({
  zoneId: 'BF',
  state: 'RUN',
  comm: 'OK',
  bufferUsed: 1,
  bufferCapacity: 2,
  ...o,
})
const task = (o = {}) => ({
  taskId: 'T-1',
  status: 'TO_PICKUP',
  fromStation: 'ST-BF-OUT',
  agvId: 'AGV-B01',
  ...o,
})

describe('bfRiskSummary 상태', () => {
  it('경보가 없으면 정상(여유는 서버가 안 보내므로 계산 불가 표시용 UNKNOWN)', () => {
    const r = bfRiskSummary({ alerts: [], zone: zone() })
    expect(r.state).toBe('normal')
    expect(r.level).toBe('NONE')
    expect(r.acked).toBe(false)
    expect(r.alertId).toBeNull()
    expect(r.margin).toEqual({ kind: 'UNKNOWN', sec: null })
    expect(r.occupied).toBe(1)
    expect(r.capacity).toBe(2)
    expect(r.cause).toBeNull()
    expect(r.action).toBeNull()
    expect(r.agvIds).toEqual([])
    expect(r.blocked).toBe(false)
  })

  it('빈 입력(없음·null·빈 목록)에서도 깨지지 않는다', () => {
    for (const input of [
      undefined,
      {},
      { alerts: null, zone: null, tasks: null },
      { alerts: {} },
    ]) {
      const r = bfRiskSummary(input)
      expect(r.state).toBe('normal')
      expect(r.occupied).toBeNull()
      expect(r.capacity).toBeNull()
    }
  })

  it('열린 주의(WARNING)', () => {
    const r = bfRiskSummary({ alerts: [risk({ level: 'WARNING' })], zone: zone() })
    expect(r.state).toBe('warning')
    expect(r.level).toBe('WARNING')
    expect(r.alertId).toBe('R1')
    expect(r.updatedAt).toBe(2000)
    expect(r.margin).toEqual({ kind: 'NUMBER', sec: 90 })
  })

  it('열린 위험(CRITICAL), 음수 여유도 숫자로 전달', () => {
    const r = bfRiskSummary({ alerts: [risk({ level: 'CRITICAL', marginSec: -36 })] })
    expect(r.state).toBe('critical')
    expect(r.level).toBe('CRITICAL')
    expect(r.margin).toEqual({ kind: 'NUMBER', sec: -36 })
  })

  it('확인함(ACKED): 주의·위험 모두 단계를 유지한 채 acked — 위험 지속을 숨기지 않는다', () => {
    const w = bfRiskSummary({
      alerts: [risk({ level: 'WARNING', state: 'ACKED', ackedBy: '관제 요원' })],
    })
    expect(w.state).toBe('acked')
    expect(w.level).toBe('WARNING')
    expect(w.acked).toBe(true)
    const c = bfRiskSummary({
      alerts: [risk({ level: 'CRITICAL', state: 'ACKED', ackedAt: 5000 })],
    })
    expect(c.state).toBe('acked')
    expect(c.level).toBe('CRITICAL')
    expect(c.acked).toBe(true)
  })

  it('확인 기록(ackedBy·ackedAt)만 있어도 확인함으로 본다', () => {
    expect(bfRiskSummary({ alerts: [risk({ ackedBy: '0001' })] }).acked).toBe(true)
    expect(bfRiskSummary({ alerts: [risk({ ackedAt: 3000 })] }).state).toBe('acked')
  })

  it('해제(CLEARED)만 있으면 해소: 단계 없음, 마지막 숫자 여유만 남김', () => {
    const r = bfRiskSummary({ alerts: [risk({ state: 'CLEARED', marginSec: 200 })] })
    expect(r.state).toBe('cleared')
    expect(r.level).toBe('NONE')
    expect(r.acked).toBe(false)
    expect(r.margin).toEqual({ kind: 'NUMBER', sec: 200 })
  })

  it('해제된 경보는 무한대 상태를 추정하지 않는다(숫자가 없으면 UNKNOWN)', () => {
    const r = bfRiskSummary({
      alerts: [risk({ state: 'CLEARED', marginSec: null, marginState: 'CANNOT_CLEAR' })],
    })
    expect(r.state).toBe('cleared')
    expect(r.margin).toEqual({ kind: 'UNKNOWN', sec: null })
  })

  it('열린 경보가 있으면 해제된 예전 경보보다 우선', () => {
    const r = bfRiskSummary({
      alerts: [
        risk({ id: 'OLD', state: 'CLEARED', updatedAt: 9000 }),
        risk({ id: 'NEW', level: 'CRITICAL', updatedAt: 1000 }),
      ],
    })
    expect(r.state).toBe('critical')
    expect(r.alertId).toBe('NEW')
  })

  it('열린 경보가 여럿이면 가장 최근에 바뀐 것, 같으면 id 로 정해 결과가 흔들리지 않는다', () => {
    const a = risk({ id: 'A', level: 'WARNING', updatedAt: 5000 })
    const b = risk({ id: 'B', level: 'CRITICAL', updatedAt: 5000 })
    expect(bfRiskSummary({ alerts: [a, b] }).alertId).toBe('B')
    expect(bfRiskSummary({ alerts: [b, a] }).alertId).toBe('B')
    const older = risk({ id: 'Z', updatedAt: 1 })
    expect(bfRiskSummary({ alerts: [older, a] }).alertId).toBe('A')
  })

  it('INFO 단계의 정지 위험 경보는 위험으로 세지 않는다', () => {
    const r = bfRiskSummary({ alerts: [risk({ level: 'INFO' })] })
    expect(r.state).toBe('normal')
    expect(r.level).toBe('NONE')
  })

  it('다른 종류 경보(LINE_BLOCKED 제외)는 무시, 열린 LINE_BLOCKED 는 blocked 로만 알린다', () => {
    const fault = { id: 'F', kind: 'EQUIP_FAULT', level: 'CRITICAL', state: 'OPEN' }
    expect(bfRiskSummary({ alerts: [fault] }).state).toBe('normal')
    const blocked = { id: 'B', kind: 'LINE_BLOCKED', level: 'CRITICAL', state: 'OPEN' }
    const r = bfRiskSummary({ alerts: [blocked] })
    expect(r.state).toBe('normal')
    expect(r.blocked).toBe(true)
    expect(bfRiskSummary({ alerts: [{ ...blocked, state: 'CLEARED' }] }).blocked).toBe(false)
  })

  it('plant.alerts 처럼 객체(id→경보)로 받아도 같다', () => {
    const r = bfRiskSummary({ alerts: { R1: risk({ level: 'CRITICAL' }) } })
    expect(r.state).toBe('critical')
  })

  it('같은 입력을 두 번 넣어도 결과가 같다', () => {
    const input = {
      alerts: [risk({ level: 'CRITICAL', causes: ['AGV 지연'], causeNoteCodes: ['X'] })],
      zone: zone(),
      tasks: { T1: task() },
    }
    expect(bfRiskSummary(input)).toEqual(bfRiskSummary(input))
  })
})

describe('bfRiskSummary 계산 불가·확인 필요', () => {
  it('열린 경보인데 여유 값이 하나도 없으면 확인 필요(unknown)·계산 불가', () => {
    const r = bfRiskSummary({
      alerts: [risk({ level: 'CRITICAL', marginSec: null, marginState: null, calc: null })],
    })
    expect(r.state).toBe('unknown')
    expect(r.level).toBe('CRITICAL')
    expect(r.margin).toEqual({ kind: 'UNKNOWN', sec: null })
  })

  // 성원님 #128: margin_state=UNKNOWN(margin_s null). 계산 근거가 있어도 옛 규칙(calc → 비울 수 없음)으로 가면 안 된다
  describe('서버 margin_state=UNKNOWN', () => {
    const calc = { tFullS: 120, tClearS: null }
    it('열린 경보는 확인 필요(unknown)·여유 UNKNOWN. calc 가 있어도 비울 수 없음으로 보지 않는다', () => {
      const r = bfRiskSummary({
        alerts: [risk({ level: 'WARNING', marginSec: null, marginState: 'UNKNOWN', calc })],
      })
      expect(r.state).toBe('unknown')
      expect(r.margin).toEqual({ kind: 'UNKNOWN', sec: null })
    })
    it('위험(CRITICAL)이던 경보가 UNKNOWN 이면 직전 판정 유지(held), 처음부터 UNKNOWN(WARNING)은 아니다', () => {
      const at = (level, state = 'OPEN') =>
        bfRiskSummary({
          alerts: [risk({ level, state, marginSec: null, marginState: 'UNKNOWN', calc })],
        })
      expect(at('CRITICAL')).toMatchObject({ state: 'unknown', level: 'CRITICAL', held: true })
      expect(at('WARNING')).toMatchObject({ state: 'unknown', level: 'WARNING', held: false })
      // 해소된 경보나 UNKNOWN 이 아닌 값은 직전 판정 유지가 아니다
      expect(at('CRITICAL', 'CLEARED').held).toBe(false)
      expect(bfRiskSummary({ alerts: [risk({ level: 'CRITICAL' })] }).held).toBe(false)
    })
    it('UNKNOWN 중에는 확인함(ACK)을 눌러도 위험이 그대로다: 확인 필요 상태와 확인 여부를 함께 알린다', () => {
      const r = bfRiskSummary({
        alerts: [
          risk({ level: 'CRITICAL', state: 'ACKED', marginSec: null, marginState: 'UNKNOWN' }),
        ],
      })
      expect(r).toMatchObject({ state: 'unknown', acked: true, held: true })
    })
  })

  it('BF 통신이 끊기면 경보가 없어도 확인 필요', () => {
    expect(
      bfRiskSummary({ alerts: [], zone: zone({ comm: 'LOST', state: 'UNKNOWN' }) }).state,
    ).toBe('unknown')
    expect(bfRiskSummary({ alerts: [], zone: { state: 'COMM_LOST' } }).state).toBe('unknown')
  })

  it('BF 통신 끊김은 열린 위험 경보보다 우선하지만 단계·확인 여부는 그대로 알린다', () => {
    const r = bfRiskSummary({
      alerts: [risk({ level: 'CRITICAL', state: 'ACKED' })],
      zone: zone({ comm: 'LOST' }),
    })
    expect(r.state).toBe('unknown')
    expect(r.level).toBe('CRITICAL')
    expect(r.acked).toBe(true)
  })

  it('BF 를 받은 적이 없으면(comm NONE) 통신 끊김으로 보지 않는다', () => {
    expect(
      bfRiskSummary({ alerts: [], zone: zone({ comm: 'NONE', bufferUsed: null }) }).state,
    ).toBe('normal')
  })

  it('경보가 오래 갱신되지 않아도 확인 필요로 만들지 않는다(서버는 값이 바뀔 때만 보낸다)', () => {
    const r = bfRiskSummary({ alerts: [risk({ level: 'WARNING', updatedAt: 1 })], zone: zone() })
    expect(r.state).toBe('warning')
  })
})

describe('bfRiskSummary 여유 세 종류', () => {
  it('숫자: marginSec 가 있으면 그 값(marginState 보다 우선)', () => {
    const r = bfRiskSummary({ alerts: [risk({ marginSec: 0, marginState: 'CANNOT_CLEAR' })] })
    expect(r.margin).toEqual({ kind: 'NUMBER', sec: 0 })
  })

  it('CANNOT_CLEAR: BF 를 비울 수 없음(위험), 숫자 없음', () => {
    const r = bfRiskSummary({
      alerts: [risk({ level: 'CRITICAL', marginSec: null, marginState: 'CANNOT_CLEAR' })],
    })
    expect(r.state).toBe('critical')
    expect(r.margin).toEqual({ kind: 'CANNOT_CLEAR', sec: null })
  })

  it('NO_RISK: 라인에 차가 없어 BF 가 안 참(안전), 숫자 없음', () => {
    const r = bfRiskSummary({ alerts: [risk({ marginSec: null, marginState: 'NO_RISK' })] })
    expect(r.margin).toEqual({ kind: 'NO_RISK', sec: null })
  })

  it('margin_state 가 없는 예전 서버: calc.tFullS 가 null 이면 NO_RISK, 값이 있으면 CANNOT_CLEAR', () => {
    const base = { marginSec: null, marginState: null }
    expect(bfRiskSummary({ alerts: [risk({ ...base, calc: { tFullS: null } })] }).margin.kind).toBe(
      'NO_RISK',
    )
    expect(bfRiskSummary({ alerts: [risk({ ...base, calc: { tFullS: 120 } })] }).margin.kind).toBe(
      'CANNOT_CLEAR',
    )
  })

  it('서버 원본 경보(mapAlert 결과)를 그대로 넣어도 읽는다', () => {
    const a = mapAlert({
      id: 'S1',
      type: 'LINE_STOP_RISK',
      level: 'CRITICAL',
      status: 'OPEN',
      target: 'BF',
      margin_s: null,
      margin_state: 'CANNOT_CLEAR',
      causes: [{ code: 'NO_IDLE_AGV', message: '쉬는 차체 AGV 없음' }],
      actions: [{ code: 'CALL_AGV', message: 'AGV 호출', params: { agv: 'AGV-B02' } }],
      opened_at: '2026-11-20T10:00:00+09:00',
      updated_at: '2026-11-20T10:00:05+09:00',
    })
    const r = bfRiskSummary({ alerts: [a] })
    expect(r.state).toBe('critical')
    expect(r.margin).toEqual({ kind: 'CANNOT_CLEAR', sec: null })
    expect(r.cause).toEqual({ text: '쉬는 차체 AGV 없음', code: 'NO_IDLE_AGV', params: null })
    expect(r.action).toEqual({ text: 'AGV 호출', code: 'CALL_AGV', params: { agv: 'AGV-B02' } })
    expect(typeof r.updatedAt).toBe('number')
  })
})

describe('bfRiskSummary BF 점유·원인·대응', () => {
  it('점유는 zone BF 값이 우선, 둘 다 없을 때 경보 calc 를 쓴다', () => {
    const a = risk({ calc: { bfOccupied: 2, bfCapacity: 2 } })
    expect(
      bfRiskSummary({ alerts: [a], zone: zone({ bufferUsed: 1, bufferCapacity: 2 }) }),
    ).toMatchObject({
      occupied: 1,
      capacity: 2,
    })
    expect(bfRiskSummary({ alerts: [a], zone: null })).toMatchObject({ occupied: 2, capacity: 2 })
    expect(
      bfRiskSummary({ alerts: [a], zone: zone({ bufferUsed: null, bufferCapacity: null }) }),
    ).toMatchObject({ occupied: 2, capacity: 2 })
  })

  it('서버 원본 이름(occupied·capacity)도 읽는다', () => {
    expect(bfRiskSummary({ zone: { occupied: 1, capacity: 2 } })).toMatchObject({
      occupied: 1,
      capacity: 2,
    })
  })

  it('원인·대응은 첫 줄의 글자·code·params 를 그대로 넘긴다(번역은 화면이)', () => {
    const r = bfRiskSummary({
      alerts: [
        risk({
          causes: ['AGV-B02 지연', '셀 고장'],
          causeNoteCodes: ['AGV_LATE', 'CELL_FAULT'],
          causeNoteParams: [{ agv: 'AGV-B02' }, null],
          suggestions: ['AGV 호출'],
          actionNoteCodes: ['CALL_AGV'],
          actionNoteParams: [null],
        }),
      ],
    })
    expect(r.cause).toEqual({ text: 'AGV-B02 지연', code: 'AGV_LATE', params: { agv: 'AGV-B02' } })
    expect(r.action).toEqual({ text: 'AGV 호출', code: 'CALL_AGV', params: null })
  })

  it('원인·대응이 비었으면 null (code 가 없으면 null)', () => {
    expect(bfRiskSummary({ alerts: [risk({ causes: [], suggestions: [''] })] })).toMatchObject({
      cause: null,
      action: null,
    })
    const r = bfRiskSummary({ alerts: [risk({ causes: ['원인만'] })] })
    expect(r.cause).toEqual({ text: '원인만', code: null, params: null })
  })
})

describe('bfRiskSummary 픽업 담당 AGV', () => {
  it('BF 출구(ST-BF-OUT) 픽업이 진행 중인 task 의 AGV (중복 없이, task 번호순, 여러 대면 목록)', () => {
    const tasks = {
      b: task({ taskId: 'T-2', agvId: 'AGV-B02' }),
      a: task({ taskId: 'T-1', agvId: 'AGV-B01' }),
      dup: task({ taskId: 'T-3', agvId: 'AGV-B01', status: 'ASSIGNED' }),
    }
    expect(bfRiskSummary({ alerts: [risk()], tasks }).agvIds).toEqual(['AGV-B01', 'AGV-B02'])
  })

  it('픽업 진행 중(ASSIGNED·TO_PICKUP·LOADING)만: 끝났거나 이미 떠났거나 담당이 없는 task 는 뺀다', () => {
    const tasks = [
      task({ taskId: 'T-1', status: 'COMPLETED' }),
      task({ taskId: 'T-2', status: 'CANCELLED', agvId: 'AGV-B02' }),
      task({ taskId: 'T-3', status: 'FAILED', agvId: 'AGV-B03' }),
      task({ taskId: 'T-4', fromStation: 'ST-S2-N', agvId: 'AGV-B04' }),
      task({ taskId: 'T-5', status: 'PLANNED', agvId: null }),
      task({ taskId: 'T-6', status: 'TO_DROPOFF', agvId: 'AGV-B06' }), // 이미 BF 를 떠남
      task({ taskId: 'T-7', status: 'REQUESTED', agvId: 'AGV-B07' }), // 담당 미확정
      task({ taskId: 'T-8', status: 'BLOCKED', agvId: 'AGV-B08' }),
    ]
    expect(bfRiskSummary({ alerts: [risk()], tasks }).agvIds).toEqual([])
    expect(
      bfRiskSummary({ alerts: [risk()], tasks: [task({ status: 'LOADING', agvId: 'AGV-B05' })] })
        .agvIds,
    ).toEqual(['AGV-B05'])
  })

  it('경보 없이도 task 가 있으면 관련 AGV 를 알린다(정상 상태에서 BF 픽업 중인 AGV)', () => {
    const r = bfRiskSummary({ alerts: [], tasks: [task()] })
    expect(r.state).toBe('normal')
    expect(r.agvIds).toEqual(['AGV-B01'])
  })

  it('경보의 값(agvIds·agvId·target)은 AGV 근거가 아니다: task 만 본다 (승재님 11/20)', () => {
    const tasks = [task({ agvId: 'AGV-B09' })]
    const alert = risk({ agvIds: ['AGV-B03'], agvId: 'AGV-B04', target: 'BF' })
    expect(bfRiskSummary({ alerts: [alert], tasks }).agvIds).toEqual(['AGV-B09'])
    expect(bfRiskSummary({ alerts: [alert], tasks: [] }).agvIds).toEqual([])
  })

  // 승재님 11/20: null·오래된 값이 0초나 안전으로 보이면 안 된다
  it('여유 값이 전혀 없는 위험 경보는 0초·안전이 아니라 확인 필요(unknown)', () => {
    const r = bfRiskSummary({
      alerts: [
        risk({ level: 'CRITICAL', marginSec: null, marginState: undefined, calc: undefined }),
      ],
    })
    expect(r.state).toBe('unknown')
    expect(r.margin).toEqual({ kind: 'UNKNOWN', sec: null })
  })

  it('tasks 가 없거나 이상한 값이어도 빈 배열', () => {
    expect(bfRiskSummary({ alerts: [risk()], tasks: null }).agvIds).toEqual([])
    expect(bfRiskSummary({ alerts: [risk()], tasks: [null, undefined, {}] }).agvIds).toEqual([])
  })
})
