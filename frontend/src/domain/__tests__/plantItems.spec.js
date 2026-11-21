// @vitest-environment node
import { describe, it, expect } from 'vitest'
import { buildLayout } from '../master/adapter'
import { loadGithubSheets } from '../master/__tests__/loadMaster'
import {
  agvBusy,
  taskEta,
  routeStepsFor,
  withAgvPosition,
  withEquipmentZone,
  withRouteSteps,
} from '../plantItems'

const layout = buildLayout(loadGithubSheets())

describe('plantItems: 서버 값을 기준정보로 채우기', () => {
  it('사양별 단계 틀: 일반 12단계, 샤시캡 11단계(셀 없음)', () => {
    expect(routeStepsFor(layout, 'CARGO')).toHaveLength(12)
    expect(routeStepsFor(layout, 'CHASSIS')).toHaveLength(11)
    const cargo = routeStepsFor(layout, 'CARGO')
    expect(cargo.map((s) => s.stepId)).toContain(layout.SPEC_CELL.CARGO)
    expect(cargo.every((s) => s.label)).toBe(true)
  })

  it('차량: 기록된 공정만 와도 12단계 틀에 회차를 끼운다', () => {
    const cell = layout.SPEC_CELL.CARGO
    const v = withRouteSteps(
      {
        bodyNo: 'B1',
        spec: 'CARGO',
        steps: [
          { seq: 1, stepId: 'IN', label: '', hasResult: false, attempts: [{ round: 1 }] },
          {
            seq: 2,
            stepId: cell,
            label: '',
            hasResult: true,
            attempts: [
              { round: 1, result: 'NG' },
              { round: 2, result: 'OK' },
            ],
          },
        ],
      },
      layout,
    )
    expect(v.steps).toHaveLength(12)
    expect(v.steps.map((s) => s.seq)).toEqual([1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12])
    expect(v.steps.find((s) => s.stepId === cell).attempts).toHaveLength(2)
    expect(v.steps.filter((s) => s.attempts.length === 0)).toHaveLength(10)
  })

  // 출고 완료 차량의 서버 기록: IN(바디번호 등록)은 단계로 기록되지 않고, 셀은 배차된 셀(S1~S4) 하나만 있다
  const T0 = Date.parse('2026-11-20T10:00:00+09:00')
  const doneRecord = (spec, cell) => {
    const ids = routeStepsFor(layout, spec)
      .map((s) => s.stepId)
      .filter((id) => id !== 'IN')
    return {
      bodyNo: 'B-DONE',
      spec,
      status: 'DONE',
      createdAt: T0,
      steps: ids.map((id, i) => ({
        seq: i + 1,
        stepId: id === layout.SPEC_CELL?.[spec] ? cell : id,
        label: '',
        hasResult: false,
        attempts: [
          {
            round: 1,
            arrivedAt: T0 + i * 1000,
            startedAt: T0 + i * 1000,
            endedAt: T0 + i * 1000 + 500,
          },
        ],
      })),
    }
  }
  const progress = (v) => {
    const done = v.steps.filter((s) => s.attempts.at(-1)?.endedAt != null).length
    return `${done}/${v.steps.length}`
  }

  it('차량: 출고 완료 차량은 IN 기록이 없어도 등록 시각으로 IN을 채워 12/12', () => {
    const v = withRouteSteps(doneRecord('CARGO', layout.SPEC_CELL.CARGO), layout)
    expect(progress(v)).toBe('12/12')
    const first = v.steps[0]
    expect(first.stepId).toBe('IN')
    expect(first.attempts).toEqual([
      { round: 1, arrivedAt: T0, startedAt: null, endedAt: T0, result: null, ngCode: null },
    ])
  })

  it('차량: 기본 셀이 아닌 셀(S4 배차)에서 작업했으면 기본 셀 행을 그 셀로 바꾼다 (13행 아님)', () => {
    const v = withRouteSteps(doneRecord('CARGO', 'S4'), layout)
    expect(progress(v)).toBe('12/12')
    expect(v.steps.map((s) => s.stepId)).not.toContain(layout.SPEC_CELL.CARGO)
    expect(v.steps.map((s) => s.stepId)).toContain('S4')
    expect(v.steps.map((s) => s.seq)).toEqual([1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12])
  })

  it('차량: 샤시캡은 셀 단계가 없어 11/11', () => {
    expect(progress(withRouteSteps(doneRecord('CHASSIS', null), layout))).toBe('11/11')
  })

  it('차량: 등록 시각을 모르면 IN을 지어내지 않고, IN 기록이 있으면 그대로 둔다', () => {
    const noTime = { ...doneRecord('CARGO', layout.SPEC_CELL.CARGO), createdAt: null }
    expect(withRouteSteps(noTime, layout).steps[0].attempts).toEqual([])
    const rec = doneRecord('CARGO', layout.SPEC_CELL.CARGO)
    rec.steps.unshift({
      seq: 0,
      stepId: 'IN',
      label: '',
      hasResult: false,
      attempts: [{ round: 1, endedAt: 5 }],
    })
    expect(withRouteSteps(rec, layout).steps[0].attempts).toEqual([{ round: 1, endedAt: 5 }])
  })

  it('차량: 두 셀에 모두 기록이 있으면 둘 다 보인다 (기록을 잃지 않음)', () => {
    const v = doneRecord('CARGO', layout.SPEC_CELL.CARGO)
    v.steps.push({
      seq: 99,
      stepId: 'S4',
      label: '',
      hasResult: false,
      attempts: [{ round: 1, endedAt: 9 }],
    })
    const out = withRouteSteps(v, layout)
    expect(out.steps.map((s) => s.stepId)).toContain(layout.SPEC_CELL.CARGO)
    expect(out.steps.map((s) => s.stepId)).toContain('S4')
    expect(out.steps).toHaveLength(13)
  })

  it('차량: 배치가 없으면 그대로', () => {
    const v = { bodyNo: 'B', steps: [] }
    expect(withRouteSteps(v, null)).toBe(v)
  })

  it('설비: 구역이 없으면 기준정보에서 채우고, 있거나 모르는 설비면 그대로', () => {
    const unit = layout.EQUIPMENT_UNITS[0]
    expect(withEquipmentZone({ equipId: unit.id, zoneId: null }, layout).zoneId).toBe(unit.zoneId)
    expect(withEquipmentZone({ equipId: unit.id, zoneId: 'X' }, layout).zoneId).toBe('X')
    expect(withEquipmentZone({ equipId: 'NOPE', zoneId: null }, layout).zoneId).toBeNull()
    expect(withEquipmentZone({ equipId: unit.id, zoneId: null }, null).zoneId).toBeNull()
  })

  it('설비: 3D 단위가 아닌 실물 설비(Q-CV1)도 기준정보 구역(Q1~Q3)을 채운다', () => {
    expect(withEquipmentZone({ equipId: 'Q-CV1', zoneId: null }, layout).zoneId).toBe('Q1~Q3')
    expect(withEquipmentZone({ equipId: 'S1-PLC1', zoneId: null }, layout).zoneId).toBe('S1')
  })

  it('AGV: 위치 없으면 앞의 값, 그다음 홈 스테이션', () => {
    const fleet = layout.AGV_FLEET.find((a) => a.homeNode)
    const home = layout.nodeById[fleet.homeNode]
    const none = { agvId: fleet.id, x: null, y: null, theta: 0, comm: 'NONE' }
    expect(withAgvPosition(none, layout, null)).toMatchObject({ x: home.x, y: home.y })
    expect(withAgvPosition(none, layout, { x: 3, y: 4, theta: 1 })).toMatchObject({ x: 3, y: 4 })
    const ok = { agvId: fleet.id, x: 1, y: 2 }
    expect(withAgvPosition(ok, layout, null)).toBe(ok)
  })

  it('agvBusy: 남은 노드·엣지 우선, 모르면 작업 번호·주행, 끊김·수신 전은 대기 아님(false)', () => {
    expect(agvBusy({ comm: 'OK', remainingNodes: 2, remainingEdges: 1, taskId: 'T1' })).toBe(true)
    expect(agvBusy({ comm: 'OK', remainingNodes: 0, remainingEdges: 1 })).toBe(true)
    expect(
      agvBusy({ comm: 'OK', remainingNodes: 0, remainingEdges: 0, taskId: 'T1', driving: true }),
    ).toBe(false)
    expect(agvBusy({ comm: 'OK', remainingNodes: null, remainingEdges: null, taskId: 'T1' })).toBe(
      true,
    )
    expect(agvBusy({ comm: 'OK', taskId: null, driving: false })).toBe(false)
    expect(agvBusy({ comm: 'LOST', remainingNodes: 3 })).toBe(false)
  })
})

describe('taskEta 도착 예상 (T3-80)', () => {
  // FMS는 eta_s를 AGV가 노드를 지날 때마다 다시 계산해 보낸다 → 그 task를 받은 시각(updatedAt) + eta_s
  const at = Date.parse('2026-11-19T17:04:38+09:00')
  const t = {
    status: 'TO_DROPOFF',
    etaS: 13,
    updatedAt: at,
    assignment: { assignedAt: at - 60_000 },
  }
  it('받은 시각 + eta_s (배정 시각이 아니다)', () => {
    expect(taskEta(t, at)).toEqual({ at: at + 13_000, late: false })
    // 진행 중 eta_s가 줄어 다시 와도 도착 시각은 앞당겨지지 않는다
    expect(taskEta({ ...t, etaS: 5, updatedAt: at + 8_000 }, at + 8_000).at).toBe(at + 13_000)
  })
  it('예상 시각을 지났는데 아직 가는 중이면 late', () => {
    expect(taskEta(t, at + 14_000).late).toBe(true)
  })
  it('받은 시각이 없으면 남은 초만', () => {
    expect(taskEta({ ...t, updatedAt: null }, at)).toEqual({ at: null, leftS: 13 })
  })
  it('값 없음·0, 내려놓는 중·끝난 작업이면 null', () => {
    expect(taskEta({ ...t, etaS: 0 }, at)).toBeNull()
    expect(taskEta({ ...t, etaS: null }, at)).toBeNull()
    for (const status of ['UNLOADING', 'COMPLETED', 'CANCELLED', 'FAILED'])
      expect(taskEta({ ...t, status }, at)).toBeNull()
    expect(taskEta(null, at)).toBeNull()
  })
})
