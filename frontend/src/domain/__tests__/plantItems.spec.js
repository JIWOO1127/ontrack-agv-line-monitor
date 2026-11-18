// @vitest-environment node
import { describe, it, expect } from 'vitest'
import { buildLayout } from '../master/adapter'
import { loadGithubSheets } from '../master/__tests__/loadMaster'
import {
  agvBusy,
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
