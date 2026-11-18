// 3D 컨베이어 움직임 (T3-59). three 없이 계산만 하는 순수 모듈.
// - 검사 라인처럼 구역을 지나는 컨베이어 설비(기준정보 OTHER_DEVICES, 종류 '컨베이어', 예: Q-CV1)가 있으면 그 설비 상태를 따른다.
//   RUN이면 흐르고, 그 밖(STOP·DOWN·통신 끊김·모름)은 멈춘다. values.output_hz가 오면 60Hz 기준 비율로 속도.
// - 그런 설비가 없는 구역(메인 라인)은 라인 상태를 따른다. RUN·IDLE(차 없이 도는 중)은 흐르고, STOP·BLOCKED·모름은 멈춘다.
// - 실제 인버터처럼 바로 서지 않고 RAMP_SEC 동안 가감속한다.
// - 흐르는 동안 컨베이어 윗면이 진한 회색(COLORS.conveyorRun, 가동 = 채움), 멈추면 흰색. 색도 속도를 따라 서서히 바뀐다.
// - 구역 위 흐름 화살표도 같이 흐른다. 흐를 때 흰색·진하게, 멈추면 연하게.
// - 컨베이어 설비(Q-CV1) 상태 표지 글자: driverText.
import { zonesOfEquipment } from '@/domain/master/adapter'

export const CONVEYOR_SPEED = 0.8 // 화면에서 슬랫이 흐르는 속도 (m/s, 정격 1배)
export const SLAT_GAP = 1 // 슬랫 간격 (m). buildFactory의 슬랫과 같아야 한다
export const RAMP_SEC = 1 // 0 → 정격까지 걸리는 시간
export const ARROW_GAP = 4 // 흐름 화살표 간격 (m)
export const ARROW_LEN = 1.2 // 흐름 화살표 길이 (m)
export const ARROW_OPACITY = [0.3, 1] // 멈춤 · 흐름
const RATED_HZ = 60
const MAX_FACTOR = 1.5
const LINE_MOVING = new Set(['RUN', 'IDLE'])

// 컨베이어 구역 → 그 구역을 움직이는 컨베이어 설비 ID 목록
export function conveyorDrivers(S) {
  const out = new Map()
  const zones = new Set((S?.runs || []).flatMap((r) => r.items.map((e) => e.id)))
  for (const d of S?.layout?.OTHER_DEVICES || []) {
    if (!/컨베이어/.test(d.type || '')) continue
    for (const zid of zonesOfEquipment(S.layout, d.id, d.zoneId)) {
      if (!zones.has(zid)) continue
      if (!out.has(zid)) out.set(zid, [])
      out.get(zid).push(d.id)
    }
  }
  return out
}

// 설비 하나 → 속도 비율 (0 = 정지)
export function deviceFactor(eq) {
  if (!eq || eq.state !== 'RUN' || eq.comm === 'LOST') return 0
  const hz = Number(eq.values?.output_hz)
  if (eq.values?.output_hz == null || !Number.isFinite(hz)) return 1
  return Math.max(0, Math.min(MAX_FACTOR, hz / RATED_HZ))
}

/**
 * 구역마다 목표 속도 비율.
 * @param S createSceneLayout 결과
 * @param equipments 스토어 설비 { equipId: {state, comm, values} }
 * @param zones 스토어 라인 상태 { zoneId: {state} }
 * @param drivers conveyorDrivers(S) (없으면 새로 계산)
 * @returns {Map<string, number>}
 */
export function conveyorTargets(S, equipments, zones, drivers = conveyorDrivers(S)) {
  const out = new Map()
  for (const run of S?.runs || []) {
    for (const e of run.items) {
      const ids = drivers.get(e.id)
      if (ids?.length) {
        out.set(e.id, Math.max(...ids.map((id) => deviceFactor(equipments?.[id]))))
      } else {
        out.set(e.id, LINE_MOVING.has(zones?.[e.id]?.state) ? 1 : 0)
      }
    }
  }
  return out
}

// 지금 속도를 목표 쪽으로 (RAMP_SEC 동안 0→1). speeds를 고쳐서 돌려준다
export function rampSpeeds(speeds, targets, dt) {
  const step = dt / RAMP_SEC
  for (const [id, target] of targets) {
    const cur = speeds.get(id) ?? 0
    const next = cur < target ? Math.min(target, cur + step) : Math.max(target, cur - step)
    speeds.set(id, next)
  }
  return speeds
}

// 속도 → 윗면 회색 정도 (0 = 흰색, 1 = conveyorRun). 정격 이상은 1
export const tintOf = (v) => Math.max(0, Math.min(1, v))

// 슬랫 위치·윗면 색 갱신. conveyors: [{ zoneId, dir(+1|-1), obj(position.x를 가진 것), baseX, top? }]
// top = { mat: {color.lerpColors(a, b, t)}, from, to } — 없으면 색은 건드리지 않는다
export function advanceConveyors(conveyors, speeds, dt) {
  for (const c of conveyors) {
    const v = speeds.get(c.zoneId) ?? 0
    const t = tintOf(v)
    if (t !== c.tint) {
      if (c.top) c.top.mat.color.lerpColors(c.top.from, c.top.to, t)
      if (c.arrows) {
        const a = c.arrows
        a.mat.color.lerpColors(a.from, a.to, t)
        a.mat.opacity = ARROW_OPACITY[0] + (ARROW_OPACITY[1] - ARROW_OPACITY[0]) * t
      }
      c.tint = t
    }
    if (!v) continue
    const d = v * CONVEYOR_SPEED * dt
    c.phase = ((c.phase ?? 0) + d) % SLAT_GAP
    // 슬랫·화살표는 구역 서쪽 끝부터 간격마다 있다. 0 ≤ 이동 < 간격이라 구역 밖으로 나가지 않는다
    c.obj.position.x = c.baseX + (c.dir > 0 ? c.phase : SLAT_GAP - c.phase)
    if (c.arrows) {
      const a = c.arrows
      a.phase = ((a.phase ?? 0) + d) % ARROW_GAP
      a.obj.position.x = a.baseX + (c.dir > 0 ? a.phase : ARROW_GAP - a.phase)
    }
  }
}

// 컨베이어를 눌렀을 때 고를 것: 그 구역을 움직이는 설비(Q-CV1 등)가 있으면 설비 카드, 없으면 구역 카드
export function conveyorPick(drivers, zoneId) {
  const id = drivers?.get(zoneId)?.[0]
  return id ? { kind: 'equipment', id } : { kind: 'zone', id: zoneId }
}

// 컨베이어 설비 상태 표지: { text, tone } (tone = run·stop·critical·unknown)
const fmtHz = (hz) => (Number.isInteger(hz) ? String(hz) : hz.toFixed(1))
export function driverText(id, eq) {
  if (!eq || eq.comm === 'NONE' || eq.state == null)
    return { text: `${id} 받은 적 없음`, tone: 'unknown' }
  if (eq.comm === 'LOST') return { text: `${id} 통신 끊김`, tone: 'unknown' }
  if (eq.state === 'DOWN') return { text: `${id} 고장`, tone: 'critical' }
  if (eq.state === 'RUN') {
    const hz = Number(eq.values?.output_hz)
    const tail = eq.values?.output_hz != null && Number.isFinite(hz) ? ` · ${fmtHz(hz)}Hz` : ''
    return { text: `${id} 가동${tail}`, tone: 'run' }
  }
  if (eq.state === 'STOP') return { text: `${id} 정지`, tone: 'stop' }
  return { text: `${id} 상태 모름`, tone: 'unknown' }
}
