import { describe, it, expect } from 'vitest'
import { validateMaster } from '../validate'
import { loadGithubSheets, loadLoopSheets, clone } from './loadMaster'

const gh = loadGithubSheets()

describe('validateMaster — GitHub 세트', () => {
  it('오류 0건', () => {
    const v = validateMaster(gh)
    expect(v.errors).toEqual([])
  })

  it('두 번 검사해도 같은 결과, 입력은 바뀌지 않음', () => {
    const before = JSON.stringify(gh)
    expect(validateMaster(gh)).toEqual(validateMaster(gh))
    expect(JSON.stringify(gh)).toBe(before)
  })
})

describe('validateMaster — 화면 표시용 느슨한 검사 (strict: false, optional)', () => {
  const OPTIONAL = [
    'kits',
    'inventory_policy',
    'codes',
    'routes',
    'route_matrix',
    'production_plan',
    'tags',
  ]

  it('없어도 되는 시트가 빠지면 경고만', () => {
    const s = clone(gh)
    for (const k of OPTIONAL) delete s[k]
    const v = validateMaster(s, { optional: OPTIONAL, strict: false })
    expect(v.errors).toEqual([])
    expect(v.warnings.some((w) => /없어도 됨/.test(w.message))).toBe(true)
  })

  it('행 키에서 만든 열 목록(순서 다름·null 열 빠짐)은 경고만', () => {
    const s = clone(gh)
    s.edges.columns = [...s.edges.columns].reverse().filter((c) => c !== 'traffic_zone')
    const v = validateMaster(s, { strict: false })
    expect(v.errors).toEqual([])
    expect(v.warnings.some((w) => w.sheet === 'edges' && /열이 없어/.test(w.message))).toBe(true)
  })

  it('꼭 필요한 시트가 빠지거나 참조가 틀리면 여전히 오류', () => {
    const s = clone(gh)
    delete s.zones
    expect(
      validateMaster(s, { optional: OPTIONAL, strict: false }).errors.some((e) =>
        /시트가 없습니다/.test(e.message),
      ),
    ).toBe(true)
    const s2 = clone(gh)
    s2.edges.rows[0].to_node = 'N_NOPE'
    expect(
      validateMaster(s2, { strict: false }).errors.some((e) => /없는 노드/.test(e.message)),
    ).toBe(true)
  })
})

describe('validateMaster — 비었거나 형식이 틀림', () => {
  it('null·빈 객체', () => {
    expect(validateMaster(null).errors.length).toBeGreaterThan(0)
    const v = validateMaster({})
    expect(v.errors.filter((e) => /시트가 없습니다/.test(e.message)).length).toBe(16)
  })
})

// 일부러 망가뜨린 세트 → 기대한 오류가 나와야 함 (목업 확인 스크립트와 같은 경우)
const BROKEN = [
  ['간선이 없는 노드 참조', (s) => (s.edges.rows[0].to_node = 'N_NOPE'), /없는 노드/],
  ['스테이션이 없는 구역 참조', (s) => (s.stations.rows[0].zone_id = 'ZZ'), /없는 구역/],
  ['ID 겹침', (s) => (s.nodes.rows[1].node_id = s.nodes.rows[0].node_id), /겹칩니다/],
  ['사양 비율 합 ≠ 1', (s) => (s.specs.rows[0].ratio = 0.5), /비율 합/],
  ['재고 순서 틀림', (s) => (s.inventory_policy.rows[0].reorder_point = 99), /재주문점/],
  ['라우팅 순번 틀림', (s) => (s.routing.rows[2].seq = 9), /순번/],
  [
    '새 빈틈 (설비 → 없는 구역)',
    (s) => (s.equipment.rows[0].zone_id = 'X9'),
    /참조 대상이 없습니다/,
  ],
  [
    '셀 키트 도킹 없음',
    (s) => {
      s.stations.rows = s.stations.rows.filter((r) => r.station_id !== 'ST-S3-S')
      s.nodes.rows = s.nodes.rows.filter((n) => n.node_id !== 'D_S3S')
      s.edges.rows = s.edges.rows.filter((e) => e.to_node !== 'D_S3S')
      s.route_matrix.rows = s.route_matrix.rows.filter(
        (r) => r.from_station !== 'ST-S3-S' && r.to_station !== 'ST-S3-S',
      )
    },
    /키트 도킹/,
  ],
  [
    '차체 AGV 0대',
    (s) => (s.agvs.rows = s.agvs.rows.filter((a) => a.agv_kind !== '차체')),
    /차체 AGV가 1대/,
  ],
  ['노드 좌표 숫자 아님', (s) => (s.nodes.rows[0].x = '가운데'), /숫자가 아닙니다/],
  [
    '통로망 끊김',
    (s) => {
      s.edges.rows = s.edges.rows.filter((e) => !(e.from_node === 'N_CH2' && e.to_node === 'N_CH3'))
      s.route_matrix.rows = []
    },
    /끊겨/,
  ],
  ['시트 빠짐', (s) => delete s.zones, /시트가 없습니다/],
  ['열 이름 다름', (s) => (s.kits.rows[0] = { ...s.kits.rows[0], extra: 1 }), /열 이름/],
  [
    '꼭 필요한 열 없음',
    (s) => (s.nodes.columns = s.nodes.columns.filter((c) => c !== 'network')),
    /꼭 필요한 열/,
  ],
  [
    '거리표 경로가 간선 아님',
    (s) => (s.route_matrix.rows[0].node_path = 'D_BF → V_S1 → D_CHB1'),
    /간선 없음|경로/,
  ],
  ['간선 방향 값 다름', (s) => (s.edges.rows[0].direction = '왕복'), /양방향.*단방향/],
  ['상용 제품명 남음', (s) => (s.tags.rows[1].access = 'SMWP 쓰기'), /상용 제품명/],
  ['구역 크기 0', (s) => (s.zones.rows[0].w = 0), /0보다 커야/],
]

describe('validateMaster — 망가뜨린 세트', () => {
  it.each(BROKEN)('%s', (_name, breakIt, expected) => {
    const s = clone(gh)
    breakIt(s)
    const v = validateMaster(s)
    expect(v.errors.length).toBeGreaterThan(0)
    expect(v.errors.some((e) => expected.test(e.message))).toBe(true)
  })

  it('오류마다 sheet·row·field·message가 있음', () => {
    const s = clone(gh)
    s.edges.rows[0].to_node = 'N_NOPE'
    const e = validateMaster(s).errors.find((x) => /없는 노드/.test(x.message))
    expect(e).toMatchObject({ sheet: 'edges', row: 2, field: 'to_node' })
  })
})

describe('validateMaster — 단방향 순환로 지도 (T3-109)', () => {
  const loop = loadLoopSheets()

  it('오류 0건', () => {
    expect(validateMaster(loop).errors).toEqual([])
  })

  it('거리표 경로가 단방향 간선을 거꾸로 지나면 오류', () => {
    const s = clone(loop)
    // 첫 행 경로를 뒤집고 출발·도착도 바꾼다 → 시작·끝은 맞고 간선만 거꾸로
    const r = s.route_matrix.rows[0]
    r.node_path = r.node_path
      .split('→')
      .map((p) => p.trim())
      .reverse()
      .join(' → ')
    ;[r.from_station, r.to_station] = [r.to_station, r.from_station]
    const errs = validateMaster(s).errors
    expect(errs.some((e) => e.sheet === 'route_matrix' && /거꾸로/.test(e.message))).toBe(true)
    expect(errs.some((e) => /경로 시작|경로 끝/.test(e.message))).toBe(false)
  })
})
