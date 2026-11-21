// @vitest-environment node
import { describe, it, expect } from 'vitest'
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import process from 'node:process'
import {
  mapAgv,
  mapAlert,
  mapEquipment,
  mapPlanCheck,
  mapSession,
  mapTask,
  mapVehicle,
  mapZone,
  toMs,
} from '../mappers'

// 공유 fixture (docs/design/fixtures) 를 그대로 읽는다
const FIX = resolve(process.cwd(), '../docs/design/fixtures')
const fixture = (name) => JSON.parse(readFileSync(resolve(FIX, name), 'utf8'))

describe('mappers', () => {
  it('toMs: ISO(+09:00)·ms·빈 값', () => {
    expect(toMs('2026-11-16T10:15:30.120+09:00')).toBe(Date.parse('2026-11-16T01:15:30.120Z'))
    expect(toMs(1234)).toBe(1234)
    expect(toMs(null)).toBeNull()
    expect(toMs('')).toBeNull()
    expect(toMs('날짜 아님')).toBeNull()
  })

  it('AGV: VDA 5050 state fixture → 정규화', () => {
    const a = mapAgv(fixture('agv-state.json'))
    expect(a).toMatchObject({
      agvId: 'AGV-B01',
      kind: 'BODY',
      x: 30,
      y: 23.8,
      theta: 1.5708,
      batteryPct: 64.5,
      driving: false,
      mode: 'AUTOMATIC',
      loads: [{ loadId: 'PV5-261116-0003', loadType: 'BODY' }],
      taskId: 'T-000123',
      lastNodeId: 'D_S2',
      errors: [],
      comm: 'OK',
    })
    expect(a.updatedAt).toBe(Date.parse('2026-11-16T01:15:30.12Z'))
  })

  it('AGV: 서버가 펼친 모양(추정)도 읽는다', () => {
    const a = mapAgv({
      agv_id: 'AGV-P01',
      x: 1,
      y: 2,
      theta: 0,
      battery_pct: 50,
      comm: 'LOST',
      errors: [{ code: 'CHARGING', text: '충전 중' }],
    })
    expect(a).toMatchObject({
      agvId: 'AGV-P01',
      kind: 'PART',
      batteryPct: 50,
      comm: 'LOST',
      errors: [{ code: 'CHARGING', text: '충전 중' }],
    })
  })

  it('설비: fixture, FAULT → DOWN', () => {
    const e = mapEquipment(fixture('equip-status.json'))
    expect(e).toMatchObject({
      equipId: 'S2-EQ1',
      state: 'RUN',
      bodyNo: 'PV5-261116-0003',
      alarm: null,
    })
    expect(mapEquipment({ equip_id: 'X', state: 'FAULT', alarm_code: 'INV_TRIP' })).toMatchObject({
      state: 'DOWN',
      alarm: { code: 'INV_TRIP' },
    })
    expect(mapEquipment({ equip_id: 'X', state: '이상한값' }).state).toBe('UNKNOWN')
  })

  it('설비 values: 객체는 그대로(null은 값 모름), 받은 적 없으면 null, 시각은 ms', () => {
    const e = mapEquipment({
      equip_id: 'Q-CV1',
      values: { output_hz: 40, run: true, trip: null },
      values_ts: '2026-11-16T10:15:30.120+09:00',
    })
    expect(e.values).toEqual({ output_hz: 40, run: true, trip: null })
    expect(e.valuesTs).toBe(Date.parse('2026-11-16T01:15:30.120Z'))
    expect(mapEquipment({ equip_id: 'X', values: null }).values).toBeNull()
    expect(mapEquipment({ equip_id: 'X' })).toMatchObject({ values: null, valuesTs: null })
    expect(mapEquipment({ equip_id: 'X', values: [1, 2] }).values).toBeNull() // 객체만 받는다
  })

  it('구역: fixture line-status → 버퍼 점유', () => {
    expect(mapZone(fixture('line-status.json'))).toMatchObject({
      zoneId: 'BF',
      state: 'RUN',
      bufferUsed: 1,
      bufferCapacity: 2,
    })
  })

  it('task: fms/task 이름 그대로', () => {
    const t = mapTask({
      task_id: 'T-1',
      type: 'BODY_TRANSFER',
      status: 'ASSIGNED',
      body_no: 'B',
      from_station: 'ST-BF-OUT',
      to_station: 'ST-S2-N',
      agv_id: 'AGV-B01',
      eta_s: 48,
    })
    expect(t).toMatchObject({
      taskId: 'T-1',
      fromStation: 'ST-BF-OUT',
      toStation: 'ST-S2-N',
      agvId: 'AGV-B01',
      etaS: 48,
    })
  })

  it('task: 서버(T3-26) 계획·구간·막힘·revision·배정', () => {
    const t = mapTask({
      task_id: 'PLAN-261116-01-1-2-L1',
      type: 'BODY_TRANSFER',
      status: 'BLOCKED',
      body_no: 'PV5-261116-0003',
      plan_id: 'PLAN-261116-01',
      plan_seq: 1,
      spec: 'CARGO',
      leg: 1,
      from_station: 'ST-BF-OUT',
      to_station: null,
      agv_id: 'AGV-B01',
      eta_s: null,
      block_cause: '목적 셀 고장',
      revision: 3,
      assignment: {
        agv_id: 'AGV-B01',
        prev_agv_id: null,
        reason: 'NEAREST',
        detail: '가장 가까운 쉬는 AGV (21.5 m)',
        assigned_at: '2026-11-16T10:15:30.12+09:00',
      },
      updated_at: '2026-11-16T10:15:31.5+09:00',
    })
    expect(t).toMatchObject({
      planId: 'PLAN-261116-01',
      planSeq: 1,
      spec: 'CARGO',
      leg: 1,
      toStation: null,
      blockCause: '목적 셀 고장',
      revision: 3,
      assignment: { agvId: 'AGV-B01', prevAgvId: null, reason: 'NEAREST' },
    })
    expect(t.assignment.assignedAt).toBe(Date.parse('2026-11-16T10:15:30.12+09:00'))
    expect(mapTask({ task_id: 'T', assignment: null }).assignment).toBeNull()
    expect(mapTask({ task_id: 'T' })).toMatchObject({ leg: null, revision: null, blockCause: null })
  })

  it('차량: 회차가 2개 이상이면 rework=true', () => {
    const v = mapVehicle({
      body_no: 'PV5-1',
      spec: 'CARGO',
      status: 'IN_PROGRESS',
      steps: [
        {
          seq: 8,
          step_id: 'S2',
          has_result: true,
          attempts: [
            { round: 1, result: 'NG', ng_code: 'NG01' },
            { round: 2, result: 'OK' },
          ],
        },
      ],
    })
    expect(v.rework).toBe(true)
    expect(v.steps[0].attempts[0]).toMatchObject({
      round: 1,
      result: 'NG',
      ngCode: 'NG01',
      arrivedAt: null,
    })
  })

  it('경보: 모르는 값은 안전한 기본값', () => {
    const a = mapAlert({
      id: 7,
      kind: 'LINE_STOP_RISK',
      level: '??',
      state: '??',
      margin_sec: -3,
      causes: ['셀 고장'],
    })
    expect(a).toMatchObject({
      id: '7',
      level: 'WARNING',
      state: 'OPEN',
      marginSec: -3,
      causes: ['셀 고장'],
      advice: null,
    })
  })

  it('세션·계획 검증 결과', () => {
    expect(mapSession({ employee_no: '00000001', name: '관리자', role: 'ADMIN' })).toEqual({
      employeeNo: '00000001',
      name: '관리자',
      role: 'ADMIN',
    })
    expect(mapSession(null)).toBeNull()
    expect(mapPlanCheck({ plan_id: 'P', row_count: 3 })).toEqual({
      ok: true,
      planId: 'P',
      rowCount: 3,
      errors: [],
      duplicate: false,
    })
  })
})

// docs/api/tracking.md (T3-8, PR #19) 예시 그대로
describe('mappers: tracking.md 응답 모양', () => {
  it('AGV: snake_case 펼친 모양', () => {
    const a = mapAgv({
      agv_id: 'AGV-B01',
      x: 12.5,
      y: 30.0,
      theta: 1.57,
      last_node_id: 'N-BF-OUT',
      driving: true,
      battery_charge: 82.5,
      order_id: 'T-000123',
      loads: [{ load_id: 'PV5-261116-0003', load_type: 'BODY' }],
      errors: [],
      comm_lost: false,
      last_ts: '2026-11-16T10:15:30.1+09:00',
      last_received_at: '2026-11-16T10:15:30.2+09:00',
    })
    expect(a).toMatchObject({
      agvId: 'AGV-B01',
      kind: 'BODY',
      x: 12.5,
      y: 30,
      theta: 1.57,
      batteryPct: 82.5,
      taskId: 'T-000123',
      lastNodeId: 'N-BF-OUT',
      comm: 'OK',
      loads: [{ loadId: 'PV5-261116-0003', loadType: 'BODY' }],
      updatedAt: Date.parse('2026-11-16T01:15:30.200Z'),
    })
    expect(mapAgv({ agv_id: 'AGV-B02', comm_lost: true, x: 1, y: 2 }).comm).toBe('LOST')
    expect(mapAgv({ agv_id: 'AGV-B02', order_id: '', comm_lost: false }).taskId).toBeNull()
    expect(
      mapAgv({ agv_id: 'AGV-B02', remaining_nodes: 0, remaining_edges: 0, order_id: 'T-1' }),
    ).toMatchObject({ remainingNodes: 0, remainingEdges: 0, taskId: 'T-1' })
    expect(mapAgv({ agv_id: 'AGV-B02', remaining_nodes: null }).remainingNodes).toBeNull()
    expect(
      mapAgv({
        agv_id: 'AGV-B02',
        errors: [{ error_type: 'E1', error_level: 'WARNING', error_description: '장애물' }],
      }).errors,
    ).toEqual([{ code: 'E1', text: '장애물' }])
  })

  it('AGV: 받은 적 없으면 comm NONE, 위치 null', () => {
    const a = mapAgv({
      agv_id: 'AGV-P02',
      x: null,
      y: null,
      theta: null,
      last_node_id: null,
      driving: null,
      battery_charge: null,
      order_id: null,
      loads: [],
      errors: [],
      comm_lost: null,
      last_ts: null,
      last_received_at: null,
    })
    expect(a).toMatchObject({
      agvId: 'AGV-P02',
      comm: 'NONE',
      x: null,
      y: null,
      batteryPct: null,
      taskId: null,
    })
  })

  it('설비: 상태·가동률·기록(최근 것 위), 끊김·받은 적 없음', () => {
    const e = mapEquipment({
      equip_id: 'S2-EQ1',
      state: 'FAULT',
      current_body_no: 'PV5-261116-0002',
      alarm_code: 'E-102',
      state_since: '2026-11-16T10:15:31.2+09:00',
      last_ts: '2026-11-16T10:15:31.12+09:00',
      last_received_at: '2026-11-16T10:15:31.2+09:00',
      utilization: 0.75,
      recent_events: [
        { from: null, to: 'RUN', at: '2026-11-16T10:00:00+09:00', alarm_code: null },
        { from: 'RUN', to: 'FAULT', at: '2026-11-16T10:15:31.12+09:00', alarm_code: 'E-102' },
      ],
    })
    expect(e).toMatchObject({
      equipId: 'S2-EQ1',
      state: 'DOWN',
      comm: 'OK',
      bodyNo: 'PV5-261116-0002',
      alarm: { code: 'E-102' },
      utilization: 0.75,
    })
    expect(e.recentEvents.map((x) => x.type)).toEqual(['FAULT', 'RUN'])
    expect(e.recentEvents[0].detail).toBe('RUN → FAULT · E-102')
    expect(mapEquipment({ equip_id: 'X', state: 'COMM_LOST' })).toMatchObject({
      state: 'UNKNOWN',
      comm: 'LOST',
    })
    expect(
      mapEquipment({
        equip_id: 'CHA-EQ1',
        state: 'COMM_LOST',
        comm: 'LOST',
        comm_monitored: false,
        recent_events: [],
      }),
    ).toMatchObject({
      state: 'UNKNOWN',
      comm: 'NOT_MONITORED',
      commMonitored: false,
      updatedAt: null,
      recentEvents: [],
    })
    expect(mapEquipment({ equip_id: 'X', state: null })).toMatchObject({
      comm: 'NONE',
      commMonitored: true,
    })
  })

  it('구역: 버퍼 칸 수, 메인 라인 0/0은 버퍼 없음', () => {
    expect(
      mapZone({ zone_id: 'BF', state: 'RUN', occupied: 1, capacity: 2, stop_reason: null }),
    ).toMatchObject({
      zoneId: 'BF',
      bufferUsed: 1,
      bufferCapacity: 2,
      comm: 'OK',
      stopReason: null,
    })
    expect(
      mapZone({ zone_id: 'M1', state: 'STOP', occupied: 0, capacity: 0, stop_reason: '설비 고장' }),
    ).toMatchObject({
      bufferUsed: null,
      bufferCapacity: null,
      stopReason: '설비 고장',
    })
    expect(mapZone({ zone_id: 'M2', state: null })).toMatchObject({
      state: 'UNKNOWN',
      comm: 'NONE',
    })
  })

  it('차량: 평평한 steps[]를 공정별 회차로 묶는다', () => {
    const v = mapVehicle({
      body_no: 'PV5-261116-0003',
      spec: 'CARGO',
      plan_id: 'PLAN-261116-01',
      plan_seq: 3,
      status: 'IN_PROGRESS',
      registered_at: '2026-11-16T10:10:00+09:00',
      completed_at: null,
      current_step: 'S4',
      current_phase: 'END',
      reworked: true,
      rework_count: 1,
      out_of_order: false,
      steps: [
        {
          step_id: 'IN',
          round: 1,
          arrived_at: '2026-11-16T10:10:00+09:00',
          started_at: null,
          ended_at: '2026-11-16T10:10:05+09:00',
          result: null,
          ng_code: null,
          out_of_order: false,
        },
        {
          step_id: 'S4',
          round: 1,
          arrived_at: '2026-11-16T10:20:00+09:00',
          started_at: '2026-11-16T10:20:10+09:00',
          ended_at: '2026-11-16T10:22:10+09:00',
          result: 'NG',
          ng_code: 'NG01',
          out_of_order: false,
        },
        {
          step_id: 'S4',
          round: 2,
          arrived_at: null,
          started_at: '2026-11-16T10:22:30+09:00',
          ended_at: '2026-11-16T10:24:30+09:00',
          result: 'OK',
          ng_code: null,
          out_of_order: false,
        },
      ],
    })
    expect(v).toMatchObject({
      bodyNo: 'PV5-261116-0003',
      planSeq: 3,
      currentZone: 'S4',
      currentPhase: 'END',
      rework: true,
      reworkCount: 1,
      outOfOrder: false,
    })
    expect(v.createdAt).toBe(Date.parse('2026-11-16T01:10:00Z'))
    expect(v.steps.map((s) => [s.stepId, s.attempts.length])).toEqual([
      ['IN', 1],
      ['S4', 2],
    ])
    expect(v.steps[1].hasResult).toBe(true)
    expect(v.steps[1].attempts.map((a) => [a.round, a.result, a.ngCode])).toEqual([
      [1, 'NG', 'NG01'],
      [2, 'OK', null],
    ])
    expect(
      mapVehicle({ body_no: 'B', status: 'DONE', current_step: 'OUT', steps: [] }).currentZone,
    ).toBeNull()
  })

  // docs/api/alerts.md (M9) 예시 그대로
  it('경보: alerts.md 정지 권고', () => {
    const a = mapAlert({
      id: 12,
      type: 'LINE_STOP_RISK',
      level: 'CRITICAL',
      status: 'OPEN',
      target: 'BF',
      target_kind: 'ZONE',
      margin_s: -36,
      margin_state: 'NUMBER',
      calc: {
        bf_occupied: 2,
        bf_capacity: 2,
        takt_s: 124,
        t_next_s: 52,
        t_full_s: 52,
        t_clear_s: 88,
        eta_agv_s: 88,
        eta_cell_s: 0,
      },
      causes: [
        {
          code: 'BODY_AGV_SHORTAGE',
          message: '쉬는 차체 AGV가 BF에서 멂: AGV-B03 88초 (작업 중 2대, 통신 끊김 1대)',
        },
      ],
      actions: [{ code: 'USE_S4', message: 'S4(유연 셀) 대체 투입', params: { cell_id: 'S4' } }],
      opened_at: '2026-11-16T18:02:10+09:00',
      updated_at: '2026-11-16T18:02:41+09:00',
      acked_by: null,
      acked_at: null,
      cleared_at: null,
    })
    expect(a).toMatchObject({
      id: '12',
      kind: 'LINE_STOP_RISK',
      level: 'CRITICAL',
      state: 'OPEN',
      target: 'BF',
      targetKind: 'ZONE',
      marginSec: -36,
      marginState: 'NUMBER',
      causes: ['쉬는 차체 AGV가 BF에서 멂: AGV-B03 88초 (작업 중 2대, 통신 끊김 1대)'],
      causeCodes: ['BODY_AGV_SHORTAGE'],
      suggestions: ['S4(유연 셀) 대체 투입'],
      actionCodes: ['USE_S4'],
      nextArrivalSec: 52,
      ackedBy: null,
      clearedAt: null,
    })
    expect(a.causeItems).toEqual([
      {
        code: 'BODY_AGV_SHORTAGE',
        text: '쉬는 차체 AGV가 BF에서 멂: AGV-B03 88초 (작업 중 2대, 통신 끊김 1대)',
      },
    ])
    expect(mapAlert({ id: 1, causes: ['글자만'] }).causeItems).toEqual([
      { code: null, text: '글자만' },
    ])
    expect(a.calc).toMatchObject({ bfOccupied: 2, taktS: 124, tFullS: 52, tClearS: 88 })
    expect(a.openedAt).toBe(Date.parse('2026-11-16T09:02:10Z'))
  })

  // 서버(#127, T3-88)는 PRIORITIZE_IDLE_AGV 와 'AGV 우선 배정 불가' 안내를 더 안 보낸다. 프론트는 거르지 않고 온 그대로 둔다
  // (예전 경보 이력에 남은 줄도 이력 화면에서 번역돼야 한다)
  it('경보 조치: PRIORITIZE_IDLE_AGV·배정 불가 안내도 거르지 않고 code·params 짝과 함께 그대로 둔다', () => {
    const a = mapAlert({
      id: 20,
      type: 'LINE_STOP_RISK',
      actions: [
        { code: 'PRIORITIZE_IDLE_AGV', message: '유휴 차체 AGV를 BF에 우선 배정' },
        { code: 'ACTION_UNAVAILABLE', message: 'AGV 우선 배정 불가: 쉬는 차체 AGV 없음' },
        { code: 'USE_S4', message: 'S4(유연 셀) 대체 투입', params: { cell_id: 'S4' } },
        {
          code: 'ACTION_UNAVAILABLE',
          message: 'S4 대체 투입 불가: S4 작업 중, 남은 40초',
          params: { cell_id: 'S4', seconds: 40 },
        },
        { code: 'FIELD_CHECK', message: '현장 확인 필요: AGV-B01' },
      ],
    })
    expect(a.suggestions).toEqual([
      '유휴 차체 AGV를 BF에 우선 배정',
      'AGV 우선 배정 불가: 쉬는 차체 AGV 없음',
      'S4(유연 셀) 대체 투입',
      'S4 대체 투입 불가: S4 작업 중, 남은 40초',
      '현장 확인 필요: AGV-B01',
    ])
    expect(a.actionCodes).toEqual([
      'PRIORITIZE_IDLE_AGV',
      'ACTION_UNAVAILABLE',
      'USE_S4',
      'ACTION_UNAVAILABLE',
      'FIELD_CHECK',
    ])
    expect(a.actionNoteCodes).toEqual(a.actionCodes)
    expect(a.actionNoteParams).toEqual([
      null,
      null,
      { cell_id: 'S4' },
      { cell_id: 'S4', seconds: 40 },
      null,
    ])
  })

  it('경보 조치: PRIORITIZE_IDLE_AGV 만 있어도 조치 목록에 그대로 남는다', () => {
    const a = mapAlert({
      id: 21,
      type: 'LINE_STOP_RISK',
      causes: [{ code: 'BODY_AGV_SHORTAGE', message: '쉬는 차체 AGV 없음' }],
      actions: [{ code: 'PRIORITIZE_IDLE_AGV', message: '유휴 차체 AGV를 BF에 우선 배정' }],
    })
    expect(a.suggestions).toEqual(['유휴 차체 AGV를 BF에 우선 배정'])
    expect(a.actionCodes).toEqual(['PRIORITIZE_IDLE_AGV'])
    expect(a.causes).toEqual(['쉬는 차체 AGV 없음'])
  })

  // 성원님 #128: margin_state 에 UNKNOWN 이 추가된다(margin_s 는 null). 모르는 값처럼 버리면 화면이 옛 규칙(calc 대체)으로 넘어간다
  it('경보: margin_state UNKNOWN 을 그대로 받는다(여유는 null, 단계는 그대로)', () => {
    const a = mapAlert({
      id: 9,
      type: 'LINE_STOP_RISK',
      level: 'CRITICAL',
      margin_s: null,
      margin_state: 'UNKNOWN',
    })
    expect(a).toMatchObject({ marginSec: null, marginState: 'UNKNOWN', level: 'CRITICAL' })
    expect(mapAlert({ id: 1, margin_state: '이상한값' }).marginState).toBeNull()
  })

  // T3-87 3번(#123): t_bf_full_s = BF 가 꽉 차는 시점(표시용). 없는 응답(예전 서버)과 null(차가 안 와 ∞)을 구분한다
  it('경보 calc: t_bf_full_s 는 있으면 받고, 없으면 undefined, null 이면 null', () => {
    const calc = (extra) => mapAlert({ id: 1, calc: { t_full_s: 176, ...extra } }).calc
    expect(calc({ t_bf_full_s: 52 })).toMatchObject({ tFullS: 176, tBfFullS: 52 })
    expect(calc({ t_bf_full_s: 0 }).tBfFullS).toBe(0)
    expect(calc({ t_bf_full_s: null }).tBfFullS).toBeNull()
    expect(calc({}).tBfFullS).toBeUndefined()
    expect(calc({ t_bf_full_s: 'x' }).tBfFullS).toBeNull()
  })

  // T3-100/T3-101: 결정 원인과 가장 위험했던 순간. 옛 경보(필드 없음)는 null 로 두어 화면이 예전처럼 그린다
  it('경보 calc: primary_cause·worst 를 받고, 없으면 null', () => {
    const a = mapAlert({
      id: 12,
      type: 'LINE_STOP_RISK',
      calc: {
        t_full_s: 52,
        primary_cause: 'AGV_SHORTAGE',
        worst: {
          margin_s: -40,
          primary_cause: 'AGV_SHORTAGE',
          causes: [{ code: 'BODY_AGV_SHORTAGE', message: '쉬는 차체 AGV가 BF에서 멂' }],
          at: '2026-11-16T18:02:30+09:00',
        },
      },
    })
    expect(a.calc.primaryCause).toBe('AGV_SHORTAGE')
    expect(a.calc.worst).toEqual({
      marginS: -40,
      primaryCause: 'AGV_SHORTAGE',
      causes: ['쉬는 차체 AGV가 BF에서 멂'],
      at: Date.parse('2026-11-16T18:02:30+09:00'),
    })
    // 비움 불가 순간: margin_s null 은 null 그대로
    const cannot = mapAlert({
      id: 1,
      calc: { worst: { margin_s: null, primary_cause: 'CELL_FAULT' } },
    })
    expect(cannot.calc.worst).toMatchObject({ marginS: null, primaryCause: 'CELL_FAULT', at: null })
    // 옛 경보
    const old = mapAlert({ id: 1, calc: { t_full_s: 176 } }).calc
    expect(old.primaryCause).toBeNull()
    expect(old.worst).toBeNull()
  })

  it('경보: 기본 경보·확인 응답·여유 무한대(null)', () => {
    const f = mapAlert({
      id: 3,
      type: 'EQUIP_FAULT',
      level: 'CRITICAL',
      status: 'ACKED',
      target: 'S2-EQ1',
      target_kind: 'EQUIPMENT',
      margin_s: null,
      calc: null,
      causes: [],
      actions: [],
      acked_by: '00000002',
      acked_at: '2026-11-16T18:03:00+09:00',
    })
    expect(
      mapAlert({ id: 9, type: 'LINE_STOP_RISK', margin_s: null, margin_state: 'NO_RISK' })
        .marginState,
    ).toBe('NO_RISK')
    expect(mapAlert({ id: 9, type: 'EQUIP_FAULT', margin_state: null }).marginState).toBeNull()
    expect(f).toMatchObject({
      kind: 'EQUIP_FAULT',
      state: 'ACKED',
      targetKind: 'EQUIPMENT',
      marginSec: null,
      calc: null,
      ackedBy: '00000002',
    })
    // 가짜 모드 모양(문자열 원인)도 그대로
    expect(
      mapAlert({ id: 1, kind: 'LINE_STOP_RISK', causes: ['셀 고장'], suggestions: ['S4 투입'] }),
    ).toMatchObject({ causes: ['셀 고장'], suggestions: ['S4 투입'] })
  })
})
