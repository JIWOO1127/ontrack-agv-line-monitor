import { describe, expect, it } from 'vitest'
import { ALERT_KIND_LABEL } from '@/components/control/format'
import { buildShift, shiftForAi } from '../shift'

const MIN = 60_000
const T0 = Date.parse('2026-11-20T08:00:00+09:00')
const NOW = T0 + 8 * 60 * MIN // 16:00
const period = { from: T0, to: NOW, label: '오늘 주간조 08:00 ~ 16:00' }
const at = (min) => T0 + min * MIN

const veh = (n, zone, extra = {}) => ({
  bodyNo: `PV5-261120-${String(n).padStart(4, '0')}`,
  spec: 'CARGO',
  status: 'IN_PROGRESS',
  currentZone: zone,
  createdAt: at(10),
  finishedAt: null,
  steps: [],
  ...extra,
})
const done = (n, endMin) =>
  veh(n, null, { status: 'DONE', finishedAt: at(endMin), createdAt: at(endMin - 60) })
const alert = (kind, level, state, target, openedMin) => ({
  kind,
  level,
  state,
  target,
  openedAt: at(openedMin),
  updatedAt: at(openedMin),
})
const agv = (agvId, pct, extra = {}) => ({
  agvId,
  batteryPct: pct,
  charging: false,
  driving: false,
  ...extra,
})
const equip = (equipId, zoneId, state, sinceMin, events = []) => ({
  equipId,
  zoneId,
  state,
  stateSince: sinceMin == null ? null : at(sinceMin),
  recentEvents: events,
})

const MASTER = [
  {
    name: 'zones',
    rows: [
      { zone_id: 'IN', zone_name: '차체 투입', zone_type: '입출', seq: 1 },
      { zone_id: 'M1', zone_name: '도어 탈거', zone_type: '컨베이어', seq: 2 },
      { zone_id: 'M3', zone_name: '크래시패드', zone_type: '컨베이어', seq: 4 },
      { zone_id: 'BF', zone_name: '분기 버퍼 (2칸)', zone_type: '버퍼', seq: 7 },
      { zone_id: 'S1', zone_name: '패신저 셀', zone_type: '셀', seq: 8 },
      { zone_id: 'S3', zone_name: 'WAV 셀', zone_type: '셀', seq: 10 },
      { zone_id: 'Q1', zone_name: '갭·단차', zone_type: '검사', seq: 12 },
    ],
  },
  { name: 'settings', rows: [{ item: 'BF 버퍼 칸 수', value: 2 }] },
  {
    name: 'agvs',
    rows: [
      { agv_id: 'AGV-B01', battery_low_pct: 20 },
      { agv_id: 'AGV-P02', battery_low_pct: 20 },
    ],
  },
  { name: 'kits', rows: [{ kit_code: 'KIT-S3', kit_name: '램프·고정장치 세트' }] },
]

const sources = (over = {}) => ({
  vehicles: {
    ok: true,
    items: [
      veh(1, 'M1'),
      veh(2, 'M3'),
      veh(3, 'M3'),
      veh(4, 'BF'),
      veh(5, 'S1'),
      done(6, 100),
      done(7, 400),
      done(8, 600),
    ],
  },
  alerts: {
    ok: true,
    items: [
      alert('LINE_BLOCKED', 'WARNING', 'OPEN', 'BF', 480 - 8),
      alert('EQUIP_FAULT', 'CRITICAL', 'ACKED', 'S1-PLC1', 480 - 108),
      alert('EQUIP_FAULT', 'WARNING', 'CLEARED', 'M1-EQ1', 100),
    ],
  },
  tasks: {
    ok: true,
    items: [
      { status: 'TO_PICKUP', type: 'KIT_SUPPLY' },
      {
        status: 'BLOCKED',
        type: 'BODY_TRANSFER',
        agvId: 'AGV-B02',
        fromStation: 'BF',
        toStation: 'S2',
        blockCause: 'LOAD_MISMATCH',
      },
      { status: 'COMPLETED', type: 'KIT_SUPPLY' },
    ],
  },
  kitStocks: {
    ok: true,
    items: [
      { zoneId: 'S3', kitCode: 'KIT-S3', qty: 1, maxQty: 4, reorderPoint: 1 },
      { zoneId: 'S1', kitCode: 'KIT-S1', qty: 6, maxQty: 8, reorderPoint: 3 },
    ],
  },
  agvs: {
    ok: true,
    items: [
      agv('AGV-P02', 19),
      agv('AGV-B01', 86, { driving: true }),
      agv('AGV-B04', 15, { charging: true }),
    ],
  },
  equipments: {
    ok: true,
    items: [
      equip('S1-PLC1', 'S1', 'DOWN', 360, [{ ts: at(360), type: 'FAULT' }]),
      equip('S3-EQ1', 'S3', 'STOP', 440),
      equip('M1-EQ1', 'M1', 'RUN', null),
      equip('M3-EQ1', 'M3', 'IDLE', null),
    ],
  },
  master: { ok: true, items: MASTER },
  ...over,
})
const data = (over) => ({ fetchedAt: NOW, sources: sources(over) })

describe('buildShift', () => {
  it('정상: 이번 교대 완료·라인 안 차량·열린 경보·키트 임박을 현재 값으로 센다', () => {
    const r = buildShift(data(), period)
    expect(r.status).toBe('ok')
    expect(r.kpi).toMatchObject({
      doneThisShift: 2, // 18시에 끝난 차량은 이번 교대(08~16시) 밖
      wip: 5,
      alertsOpen: 2, // 해제된 것은 뺀다
      alertsCritical: 1,
      alertsWarning: 1,
      alertsUnacked: 1, // OPEN 하나 (ACKED는 확인함)
      kitSoon: 1,
    })
  })

  it('라인 그림: 구역 묶음·차량 수·상태 글자(대기 많음·고장·정지·버퍼 칸)', () => {
    const r = buildShift(data(), period)
    const g = Object.fromEntries(r.sections.line.groups.map((x) => [x.id, x.cells]))
    expect(r.sections.line.groups.map((x) => x.label)).toEqual([
      '메인 라인',
      '분기 버퍼',
      '셀',
      '검사',
    ])
    const cell = (grp, id) => g[grp].find((c) => c.id === id)
    expect(cell('main', 'IN')).toMatchObject({ count: 0, text: '비어 있음' })
    expect(cell('main', 'M1')).toMatchObject({ count: 1, text: '정상' })
    expect(cell('main', 'M3')).toMatchObject({ count: 2, state: 'crowded', text: '대기 많음' })
    expect(cell('buffer', 'BF')).toMatchObject({ count: 1, text: '2칸 중 1' })
    expect(cell('cell', 'S1')).toMatchObject({ count: 1, state: 'fault', text: '고장' }) // 설비 고장이 우선
    expect(cell('cell', 'S3')).toMatchObject({ count: 0, state: 'stop', text: '정지' })
    expect(r.sections.line.total).toBe(5)
    expect(r.sections.line.faultZones).toEqual(['S1'])
  })

  it('버퍼가 가득 차면 만차라고 글자로 쓴다', () => {
    const src = sources()
    src.vehicles.items = [veh(1, 'BF'), veh(2, 'BF')]
    const r = buildShift({ fetchedAt: NOW, sources: src }, period)
    const bf = r.sections.line.groups.find((g) => g.id === 'buffer').cells[0]
    expect(bf).toMatchObject({ count: 2, state: 'crowded', text: '2칸 중 2 (만차)' })
  })

  it('경보: 위험 먼저, 같은 등급이면 오래 열린 순, 열린 분', () => {
    const r = buildShift(data(), period)
    expect(r.sections.alerts.open.map((a) => [a.level, a.openMin, a.acked])).toEqual([
      ['CRITICAL', 108, true],
      ['WARNING', 8, false],
    ])
    expect(r.sections.alerts.open[0].kindLabel).toBe(ALERT_KIND_LABEL.EQUIP_FAULT ?? 'EQUIP_FAULT')
  })

  it('AGV: 기준정보 배터리 기준 미만, 충전 중은 기준 미만으로 세지 않는다', () => {
    const r = buildShift(data(), period)
    const rows = Object.fromEntries(r.sections.agvs.rows.map((x) => [x.agvId, x]))
    expect(rows['AGV-P02']).toMatchObject({ pct: 19, lowPct: 20, below: true, status: '기준 미만' })
    expect(rows['AGV-B01']).toMatchObject({ below: false, status: '운행 중' })
    expect(rows['AGV-B04']).toMatchObject({ status: '충전 중' }) // 기준 정보에 행이 없어 기준은 null
    expect(r.sections.agvs.belowCount).toBe(1)
    expect(r.sections.agvs.rows.map((x) => x.agvId)).toEqual(['AGV-B01', 'AGV-B04', 'AGV-P02'])
  })

  it('키트: 재주문점 이하면 임박, 이름은 기준정보', () => {
    const r = buildShift(data(), period)
    const s3 = r.sections.kits.rows.find((x) => x.zoneId === 'S3')
    expect(s3).toMatchObject({
      label: 'S3 램프·고정장치 세트',
      qty: 1,
      max: 4,
      reorder: 1,
      soon: true,
    })
    expect(r.sections.kits.rows.find((x) => x.zoneId === 'S1').soon).toBe(false)
  })

  it('설비: 상태별 개수, 멈춘 설비는 고장 먼저·지속 분, 고장 합계는 이번 교대 기간으로', () => {
    const r = buildShift(data(), period)
    expect(r.sections.equipment.counts).toMatchObject({ RUN: 1, IDLE: 1, STOP: 1, DOWN: 1 })
    expect(r.sections.equipment.stopped.map((e) => [e.equipId, e.minutes])).toEqual([
      ['S1-PLC1', 120],
      ['S3-EQ1', 40],
    ])
    expect(r.sections.equipment.downTotalMin).toBe(120) // 06:00부터 16:00 기준 지금 값으로 2시간
    expect(r.kpi.downEquip).toBe(1)
  })

  it('운송 작업: 끝난 작업은 빼고 막힌 작업만 보여 준다', () => {
    const r = buildShift(data(), period)
    expect(r.sections.tasks.active).toBe(2)
    expect(r.sections.tasks.blocked).toEqual([
      { type: 'BODY_TRANSFER', agvId: 'AGV-B02', from: 'BF', to: 'S2', cause: 'LOAD_MISMATCH' },
    ])
  })

  it('메모 제안과 인수 확인 목록은 지금 값에서 만든다', () => {
    const r = buildShift(data(), period)
    expect(r.suggestions).toEqual(
      expect.arrayContaining(['S1-PLC1 고장 계속', 'AGV-P02 배터리 19%', 'KIT-S3 재고 1']),
    )
    expect(r.suggestions.length).toBeLessThanOrEqual(6)
    expect(r.checklist[0]).toContain('열린 경보 2건')
    expect(r.checklist[0]).toContain('확인 안 한 1건')
    expect(r.checklist.some((c) => c.includes('고장 공정(S1)'))).toBe(true)
    expect(r.checklist.at(-1)).toBe('위 메모를 읽었다')
  })

  it('같은 입력을 두 번 넣거나 차체 번호가 중복돼도 결과가 같다', () => {
    const once = buildShift(data(), period)
    const dup = sources()
    dup.vehicles.items = [...dup.vehicles.items, ...dup.vehicles.items]
    const twice = buildShift({ fetchedAt: NOW, sources: dup }, period)
    expect(twice.kpi).toEqual(once.kpi)
    expect(twice.sections.line).toEqual(once.sections.line)
  })

  it('빈 값: 차량·경보·재고가 없어도 깨지지 않고 확인 목록은 메모만 남는다', () => {
    const empty = {
      vehicles: { ok: true, items: [] },
      alerts: { ok: true, items: [] },
      tasks: { ok: true, items: [] },
      kitStocks: { ok: true, items: [] },
      agvs: { ok: true, items: [] },
      equipments: { ok: true, items: [] },
      master: { ok: true, items: MASTER },
    }
    const r = buildShift({ fetchedAt: NOW, sources: empty }, period)
    expect(r.status).toBe('ok')
    expect(r.kpi).toMatchObject({ doneThisShift: 0, wip: 0, alertsOpen: 0, kitSoon: 0 })
    expect(r.suggestions).toEqual([])
    expect(r.checklist).toEqual(['라인 안 차량 0대을 확인했다', '위 메모를 읽었다'])
  })

  it('원천 일부 실패: 그 칸만 조회 실패, 나머지는 그대로', () => {
    const r = buildShift(
      data({ kitStocks: { ok: false, error: '404' }, agvs: { ok: false, error: '500' } }),
      period,
    )
    expect(r.status).toBe('ok')
    expect(r.sections.kits).toMatchObject({ status: 'error', error: '404' })
    expect(r.sections.agvs.status).toBe('error')
    expect(r.sections.alerts.status).toBe('ok')
    expect(r.kpi.kitSoon).toBeNull()
    expect(
      r.coverage
        .filter((c) => !c.ok)
        .map((c) => c.key)
        .sort(),
    ).toEqual(['agvs', 'kitStocks'])
  })

  it('원천이 모두 실패하면 error', () => {
    const bad = Object.fromEntries(
      ['vehicles', 'alerts', 'tasks', 'kitStocks', 'agvs', 'equipments', 'master'].map((k) => [
        k,
        { ok: false, error: 'x' },
      ]),
    )
    expect(buildShift({ fetchedAt: NOW, sources: bad }, period).status).toBe('error')
  })

  it('기준정보가 없으면 차량이 있는 구역만 한 묶음으로 보인다', () => {
    const r = buildShift(data({ master: { ok: false, error: '404' } }), period)
    expect(r.sections.line.groups).toHaveLength(1)
    expect(r.sections.line.groups[0].cells.map((c) => c.id)).toEqual(['BF', 'M1', 'M3', 'S1'])
  })

  it('AI 요약에는 차체 번호·설비·AGV ID가 없다', () => {
    const json = JSON.stringify(shiftForAi(buildShift(data(), period)))
    expect(json).not.toMatch(/PV5-\d{6}-\d+/)
    expect(json).not.toMatch(/AGV-[A-Z]\d+/)
    expect(json).not.toContain('S1-PLC1')
    expect(json).toContain('"report":"shift"')
  })
})
