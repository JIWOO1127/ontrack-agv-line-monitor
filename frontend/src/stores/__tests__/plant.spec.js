import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { isReactive } from 'vue'
import { loadGithubSheets, clone } from '@/domain/master/__tests__/loadMaster'

const api = vi.hoisted(() => ({
  sheets: null,
  masterError: null,
  lists: {},
  ackResult: undefined,
  ackError: null,
  disconnect: null,
  handlers: null,
  connectCalls: 0,
}))

vi.mock('@/api/masterData', () => ({
  REQUIRED_SHEETS: [
    'zones',
    'stations',
    'nodes',
    'edges',
    'equipment',
    'agvs',
    'specs',
    'routing',
    'settings',
  ],
  OPTIONAL_SHEETS: [
    'kits',
    'inventory_policy',
    'codes',
    'routes',
    'route_matrix',
    'production_plan',
    'tags',
  ],
  fetchMasterSheets: vi.fn(async () => {
    if (api.masterError) throw api.masterError
    return api.sheets
  }),
}))
vi.mock('@/api/plant', () => {
  const list = (k) => vi.fn(async () => api.lists[k] ?? [])
  return {
    fetchAgvs: list('agvs'),
    fetchEquipments: list('equipments'),
    fetchZones: list('zones'),
    fetchVehicles: list('vehicles'),
    fetchTasks: list('tasks'),
    fetchRecommendations: list('alerts'),
    fetchKitStocks: list('kitStocks'),
    ackRecommendation: vi.fn(async () => {
      if (api.ackError) throw api.ackError
      return api.ackResult
    }),
  }
})
vi.mock('@/api/realtime', () => ({
  connectRealtime: vi.fn((handlers) => {
    api.connectCalls++
    api.handlers = handlers
    handlers.onStatus('fake')
    return api.disconnect
  }),
}))

import { usePlantStore, FLUSH_MS, MASTER_RELOAD_MS, compareAlerts } from '../plant'
import { fetchMasterSheets, REQUIRED_SHEETS } from '@/api/masterData'
import { ackRecommendation, fetchAgvs } from '@/api/plant'

const GH = loadGithubSheets()
const agv = (id, x, extra = {}) => ({
  agvId: id,
  kind: 'BODY',
  x,
  y: 30,
  theta: 0,
  comm: 'OK',
  updatedAt: x,
  ...extra,
})
const alert = (id, extra = {}) => ({
  id,
  kind: 'INSPECTION_IDLE', // 메인 라인 정지 권고는 스토어가 받지 않으므로 권고 종류 중 남은 것을 기본으로 쓴다
  level: 'WARNING',
  state: 'OPEN',
  title: id,
  target: 'BF',
  openedAt: 1,
  updatedAt: 1,
  ...extra,
})

beforeEach(() => {
  setActivePinia(createPinia())
  api.sheets = clone(GH)
  api.masterError = null
  api.lists = {}
  api.ackResult = undefined
  api.ackError = null
  api.disconnect = vi.fn()
  api.handlers = null
  api.connectCalls = 0
})
afterEach(() => {
  vi.useRealTimers()
})

describe('start / stop', () => {
  it('기준정보 → 배치, REST 처음 값, 실시간 연결', async () => {
    api.lists.agvs = [agv('AGV-B01', 10)]
    api.lists.alerts = [alert('R1')]
    const s = usePlantStore()
    await s.start()
    expect(s.masterError).toBeNull()
    expect(s.layout.CELL_IDS).toEqual(['S1', 'S2', 'S3', 'S4'])
    expect(isReactive(s.layout)).toBe(false) // markRaw: 깊은 반응형을 만들지 않음
    expect(s.agvs['AGV-B01'].x).toBe(10)
    expect(s.alerts.R1.state).toBe('OPEN')
    expect(s.realtimeStatus).toBe('fake')
    expect(api.connectCalls).toBe(1)
  })

  it('두 번 start해도 연결은 하나', async () => {
    const s = usePlantStore()
    await Promise.all([s.start(), s.start()])
    await s.start()
    expect(api.connectCalls).toBe(1)
  })

  it('stop: 연결을 끊고 버퍼를 버림, 다시 start 가능', async () => {
    vi.useFakeTimers()
    const s = usePlantStore()
    await s.start()
    s.applyMessage('agv', agv('AGV-B01', 1))
    s.stop()
    vi.advanceTimersByTime(FLUSH_MS * 2)
    expect(api.disconnect).toHaveBeenCalledTimes(1)
    expect(s.agvs['AGV-B01']).toBeUndefined()
    expect(s.realtimeStatus).toBe('closed')
    await s.start()
    expect(api.connectCalls).toBe(2)
  })

  it('stop이 start 도중에 오면 늦게 끝난 start는 연결하지 않음', async () => {
    const s = usePlantStore()
    const p = s.start()
    s.stop()
    await p
    expect(api.connectCalls).toBe(0)
  })

  it('기준정보가 틀리면 layout null + masterError(틀린 곳 목록)', async () => {
    api.sheets.edges.rows[0].to_node = 'N_NOPE'
    const s = usePlantStore()
    await s.start()
    expect(s.layout).toBeNull()
    expect(s.masterError.message).toMatch(/틀린 곳/)
    expect(s.masterError.errors.some((e) => /없는 노드/.test(e.message))).toBe(true)
    expect(api.connectCalls).toBe(1) // 실시간 값은 계속 받음
  })

  it('기준정보를 못 받으면 masterError', async () => {
    api.masterError = new Error('네트워크')
    const s = usePlantStore()
    await s.start()
    expect(s.layout).toBeNull()
    expect(s.masterError.message).toMatch(/네트워크/)
  })

  it('없어도 되는 시트가 빠져도 배치를 만듦', async () => {
    delete api.sheets.tags
    delete api.sheets.route_matrix
    const s = usePlantStore()
    await s.start()
    expect(s.masterError).toBeNull()
    expect(s.layout).not.toBeNull()
  })

  it('REST 하나가 실패해도 나머지는 채움', async () => {
    const plant = await import('@/api/plant')
    plant.fetchZones.mockRejectedValueOnce(new Error('500'))
    api.lists.agvs = [agv('A', 1)]
    const s = usePlantStore()
    await s.start()
    expect(s.zones).toEqual({})
    expect(s.agvs.A).toBeTruthy()
  })
})

describe('applyMessage — 200ms 갱신 제한', () => {
  beforeEach(() => vi.useFakeTimers())

  it('바로 반영하지 않고 200ms 뒤 한 번에, 같은 대상은 마지막 값만', () => {
    const s = usePlantStore()
    s.applyMessage('agv', agv('A', 1))
    s.applyMessage('agv', agv('A', 2))
    s.applyMessage('agv', agv('A', 3))
    s.applyMessage('equipment', { equipId: 'S1-EQ1', state: 'DOWN' })
    expect(s.agvs.A).toBeUndefined()
    vi.advanceTimersByTime(FLUSH_MS - 1)
    expect(s.agvs.A).toBeUndefined()
    vi.advanceTimersByTime(1)
    expect(s.agvs.A.x).toBe(3)
    expect(s.equipments['S1-EQ1'].state).toBe('DOWN')
  })

  it('200ms 안에 여러 번 반영되지 않음 (반영 횟수 = 시간 / 200ms)', () => {
    const s = usePlantStore()
    const seen = []
    let last
    for (let t = 0; t < 1000; t += 50) {
      s.applyMessage('agv', agv('A', t))
      vi.advanceTimersByTime(50)
      const x = s.agvs.A?.x
      if (x !== last) {
        seen.push(x)
        last = x
      }
    }
    expect(seen.length).toBeLessThanOrEqual(1000 / FLUSH_MS)
    expect(seen.length).toBeGreaterThanOrEqual(1000 / FLUSH_MS - 1)
  })

  it('task: 늦게 온 옛 revision은 새 값을 덮지 않음, 같거나 큰 revision은 반영', () => {
    const s = usePlantStore()
    const t = (status, revision) => ({ taskId: 'T-1', status, revision })
    s.applyMessage('task', t('TO_DROPOFF', 3))
    vi.advanceTimersByTime(FLUSH_MS)
    s.applyMessage('task', t('ASSIGNED', 1))
    vi.advanceTimersByTime(FLUSH_MS)
    expect(s.tasks['T-1'].status).toBe('TO_DROPOFF')
    s.applyMessage('task', t('UNLOADING', 4))
    vi.advanceTimersByTime(FLUSH_MS)
    expect(s.tasks['T-1'].status).toBe('UNLOADING')
    s.applyMessage('task', { taskId: 'T-1', status: 'COMPLETED', revision: null })
    vi.advanceTimersByTime(FLUSH_MS)
    expect(s.tasks['T-1'].status).toBe('COMPLETED')
  })

  it('같은 값이 두 번 와도 결과 같음', () => {
    const s = usePlantStore()
    const a = alert('R1')
    s.applyMessage('alert', a)
    vi.advanceTimersByTime(FLUSH_MS)
    s.applyMessage('alert', { ...a })
    vi.advanceTimersByTime(FLUSH_MS)
    expect(Object.keys(s.alerts)).toEqual(['R1'])
    expect(s.alerts.R1).toEqual(a)
  })

  it('id 없는 값·모르는 kind·빈 값은 버림', () => {
    const s = usePlantStore()
    expect(s.applyMessage('agv', { x: 1 })).toBe(false)
    expect(s.applyMessage('robot', { agvId: 'A' })).toBe(false)
    expect(s.applyMessage('agv', null)).toBe(false)
    expect(s.applyMessage('zone', { zoneId: '' })).toBe(false)
    vi.advanceTimersByTime(FLUSH_MS)
    expect(s.agvs).toEqual({})
    expect(s.zones).toEqual({})
  })

  it('실시간 연결 handler가 applyMessage로 이어짐', async () => {
    const s = usePlantStore()
    await s.start()
    api.handlers.onMessage('vehicle', { bodyNo: 'PV5-1', status: 'IN_PROGRESS' })
    api.handlers.onStatus('open')
    expect(s.realtimeStatus).toBe('open')
    vi.advanceTimersByTime(FLUSH_MS)
    expect(s.vehicles['PV5-1'].status).toBe('IN_PROGRESS')
  })

  it('다시 연결되면 REST 목록을 다시 받는다 (처음 연결은 다시 받지 않음)', async () => {
    api.lists.agvs = [agv('AGV-B01', 10)]
    const s = usePlantStore()
    await s.start()
    api.lists.agvs = [agv('AGV-B01', 99)]
    api.handlers.onStatus('open')
    for (let i = 0; i < 10; i++) await Promise.resolve() // 가짜 시계: 마이크로태스크만 비운다
    expect(s.agvs['AGV-B01'].x).toBe(10)
    api.handlers.onStatus('closed')
    api.handlers.onStatus('open')
    for (let i = 0; i < 10; i++) await Promise.resolve() // 가짜 시계: 마이크로태스크만 비운다
    expect(s.agvs['AGV-B01'].x).toBe(99)
  })
})

describe('서버 값을 기준정보로 채우기', () => {
  it('차량: 기록된 공정만 와도 12단계 틀, AGV: 위치 없으면 홈 스테이션', async () => {
    const s = usePlantStore()
    api.lists.vehicles = [
      {
        bodyNo: 'PV5-1',
        spec: 'CARGO',
        status: 'IN_PROGRESS',
        steps: [{ seq: 1, stepId: 'IN', label: '', hasResult: false, attempts: [{ round: 1 }] }],
      },
    ]
    api.lists.agvs = [agv('AGV-B01', null, { x: null, y: null, comm: 'NONE' })]
    await s.start()
    expect(s.vehicles['PV5-1'].steps).toHaveLength(12)
    expect(s.vehicles['PV5-1'].steps[0].attempts).toHaveLength(1)
    const home = s.layout.nodeById[s.layout.AGV_FLEET.find((a) => a.id === 'AGV-B01').homeNode]
    expect(s.agvs['AGV-B01']).toMatchObject({ x: home.x, y: home.y, comm: 'NONE' })
  })
})

describe('경보 게터', () => {
  it('openAlerts: 해제 뺌, 미확인 위 → CRITICAL 위 → 최근 위', () => {
    const s = usePlantStore()
    s.alerts = {
      a: alert('a', { state: 'ACKED', level: 'CRITICAL', updatedAt: 9 }),
      b: alert('b', { level: 'WARNING', updatedAt: 5 }),
      c: alert('c', { level: 'CRITICAL', updatedAt: 1 }),
      d: alert('d', { state: 'CLEARED' }),
      e: alert('e', { kind: 'EQUIP_DOWN', level: 'WARNING', updatedAt: 7 }),
    }
    expect(s.openAlerts.map((x) => x.id)).toEqual(['c', 'e', 'b', 'a'])
  })

  it('recommendations: 권고 2종만, 해제는 맨 아래', () => {
    const s = usePlantStore()
    s.alerts = {
      a: alert('a', { state: 'CLEARED' }),
      b: alert('b', { kind: 'INSPECTION_IDLE' }),
      c: alert('c', { kind: 'COMM_LOST' }),
    }
    expect(s.recommendations.map((x) => x.id)).toEqual(['b', 'a'])
    expect(compareAlerts(alert('x'), alert('y', { state: 'CLEARED' }))).toBeLessThan(0)
  })
})

describe('메인 라인 정지 위험(LINE_STOP_RISK)은 화면에 그대로 둔다', () => {
  it('REST 처음 값과 실시간 메시지 모두 반영하고, 같은 메시지가 두 번 와도 결과가 같다', async () => {
    api.lists.alerts = [alert('S', { kind: 'LINE_STOP_RISK' })]
    const s = usePlantStore()
    await s.start()
    expect(Object.keys(s.alerts)).toEqual(['S'])
    vi.useFakeTimers()
    expect(s.applyMessage('alert', alert('S', { kind: 'LINE_STOP_RISK' }))).toBe(true)
    expect(s.applyMessage('alert', alert('S', { kind: 'LINE_STOP_RISK' }))).toBe(true)
    vi.advanceTimersByTime(FLUSH_MS)
    expect(Object.keys(s.alerts)).toEqual(['S'])
  })
})

describe('메인 라인 막힘은 구역이 여럿이어도 경보 하나로 묶는다', () => {
  const blocked = (id, zone, extra = {}) =>
    alert(id, {
      kind: 'LINE_BLOCKED',
      level: 'CRITICAL',
      target: zone,
      title: `${zone} 막힘`,
      causes: [`${zone} 막힘`],
      ...extra,
    })

  it('REST 처음 값: M2·M5 막힘은 경보 하나(대상 M2)로 묶고, BF 막힘은 묶지 않고 별도 경보로 둔다', async () => {
    api.lists.alerts = [blocked('a', 'M2'), blocked('b', 'M5'), blocked('c', 'BF')]
    const s = usePlantStore()
    await s.start()
    const open = s.openAlerts.filter((x) => x.kind === 'LINE_BLOCKED')
    expect(open.map((x) => x.id).sort()).toEqual(['LINE_BLOCKED:MAIN', 'c'])
    expect(s.alerts['LINE_BLOCKED:MAIN']).toMatchObject({
      target: 'M2',
      title: '메인 라인 막힘',
      targetLabel: 'M2·M5 구간',
      causes: ['M2·M5 구간에서 차체가 다음 구역으로 넘어가지 못함'],
    })
    expect(s.alerts.c).toMatchObject({ kind: 'LINE_BLOCKED', target: 'BF', level: 'CRITICAL' })
    expect(s.alerts.a).toBeUndefined() // 구역별 원본은 화면 목록에 두지 않는다
  })

  it('REST 처음 값: M5 경보가 아직 없어도 BF 막힘은 화면에 남는다', async () => {
    api.lists.alerts = [blocked('c', 'BF')]
    const s = usePlantStore()
    await s.start()
    expect(Object.keys(s.alerts)).toEqual(['c'])
  })

  it('실시간: 구역이 하나씩 막히고 풀린다 → 경보는 하나, 다 풀리면 해제', () => {
    vi.useFakeTimers()
    const s = usePlantStore()
    s.applyMessage('alert', blocked('a', 'M2'))
    vi.advanceTimersByTime(FLUSH_MS)
    s.applyMessage('alert', blocked('b', 'M4', { updatedAt: 5 }))
    vi.advanceTimersByTime(FLUSH_MS)
    expect(Object.keys(s.alerts)).toEqual(['LINE_BLOCKED:MAIN'])
    expect(s.alerts['LINE_BLOCKED:MAIN'].targetLabel).toBe('M2·M4 구간')

    s.applyMessage('alert', blocked('a', 'M2', { state: 'CLEARED', clearedAt: 6, updatedAt: 6 }))
    vi.advanceTimersByTime(FLUSH_MS)
    expect(s.alerts['LINE_BLOCKED:MAIN']).toMatchObject({ state: 'OPEN', target: 'M4' })

    s.applyMessage('alert', blocked('b', 'M4', { state: 'CLEARED', clearedAt: 9, updatedAt: 9 }))
    vi.advanceTimersByTime(FLUSH_MS)
    expect(s.alerts['LINE_BLOCKED:MAIN'].state).toBe('CLEARED')
    expect(s.openAlerts).toEqual([])
  })

  it('실시간: BF 막힘은 메인 라인 경보와 별개로 반영한다 (M5 경보가 늦게 와도 빠지지 않는다)', () => {
    vi.useFakeTimers()
    const s = usePlantStore()
    expect(s.applyMessage('alert', blocked('c', 'BF'))).toBe(true)
    vi.advanceTimersByTime(FLUSH_MS)
    expect(Object.keys(s.alerts)).toEqual(['c'])
    s.applyMessage('alert', blocked('a', 'M5', { causes: ['M5 막힘 (물류(BF 만차))'] }))
    vi.advanceTimersByTime(FLUSH_MS)
    expect(Object.keys(s.alerts).sort()).toEqual(['LINE_BLOCKED:MAIN', 'c'])
    expect(s.alerts['LINE_BLOCKED:MAIN'].causes).toContain('M5 막힘 (물류(BF 만차))')
    // BF 막힘이 풀리면 BF 경보만 해제되고 메인 라인 경보는 그대로 열려 있다
    s.applyMessage('alert', blocked('c', 'BF', { state: 'CLEARED', clearedAt: 9, updatedAt: 9 }))
    vi.advanceTimersByTime(FLUSH_MS)
    expect(s.alerts.c.state).toBe('CLEARED')
    expect(s.alerts['LINE_BLOCKED:MAIN'].state).toBe('OPEN')
    // BF의 다른 경보(통신 끊김 등)도 그대로 반영한다
    s.applyMessage('alert', alert('w', { kind: 'COMM_LOST', target: 'BF', level: 'WARNING' }))
    vi.advanceTimersByTime(FLUSH_MS)
    expect(s.alerts.w).toBeTruthy()
  })

  it('같은 BF 막힘 메시지가 두 번 와도 결과가 같고, 확인하면 BF 경보만 확인함이 된다', async () => {
    vi.useFakeTimers()
    const s = usePlantStore()
    s.applyMessage('alert', blocked('c', 'BF'))
    s.applyMessage('alert', blocked('c', 'BF'))
    vi.advanceTimersByTime(FLUSH_MS)
    expect(Object.keys(s.alerts)).toEqual(['c'])
    ackRecommendation.mockClear()
    api.ackResult = null
    await s.ackAlert('c')
    expect(ackRecommendation.mock.calls.map((x) => x[0])).toEqual(['c'])
  })

  it('같은 메시지가 두 번 와도 결과가 같다', () => {
    vi.useFakeTimers()
    const s = usePlantStore()
    s.applyMessage('alert', blocked('a', 'M2'))
    s.applyMessage('alert', blocked('a', 'M2'))
    vi.advanceTimersByTime(FLUSH_MS)
    const once = JSON.stringify(s.alerts)
    s.applyMessage('alert', blocked('a', 'M2'))
    vi.advanceTimersByTime(FLUSH_MS)
    expect(JSON.stringify(s.alerts)).toBe(once)
  })

  it('확인하면 열린 구역 경보를 모두 서버에 확인하고, 묶은 경보가 확인함이 된다', async () => {
    vi.useFakeTimers()
    const s = usePlantStore()
    s.applyMessage('alert', blocked('a', 'M2'))
    s.applyMessage('alert', blocked('b', 'M5'))
    s.applyMessage('alert', blocked('z', 'M3', { state: 'CLEARED', clearedAt: 2 })) // 해제된 것은 확인하지 않음
    vi.advanceTimersByTime(FLUSH_MS)
    ackRecommendation.mockClear()
    api.ackResult = null
    const r = await s.ackAlert('LINE_BLOCKED:MAIN')
    expect(ackRecommendation.mock.calls.map((c) => c[0]).sort()).toEqual(['a', 'b'])
    expect(r.state).toBe('ACKED')
    expect(s.alerts['LINE_BLOCKED:MAIN'].state).toBe('ACKED')
    // 확인한 뒤 같은 구역의 예전 OPEN 값이 늦게 와도 덮지 않는 것은 서버 값이 ACKED로 돌아오기 때문(여기서는 두 번 눌러도 같음)
    await s.ackAlert('LINE_BLOCKED:MAIN')
    expect(s.alerts['LINE_BLOCKED:MAIN'].state).toBe('ACKED')
  })

  it('확인했는데 새 구역이 막히면 다시 열림(확인 필요)', () => {
    vi.useFakeTimers()
    const s = usePlantStore()
    s.applyMessage(
      'alert',
      blocked('a', 'M2', { state: 'ACKED', ackedBy: '관제 요원', ackedAt: 3 }),
    )
    vi.advanceTimersByTime(FLUSH_MS)
    expect(s.alerts['LINE_BLOCKED:MAIN'].state).toBe('ACKED')
    s.applyMessage('alert', blocked('b', 'M5'))
    vi.advanceTimersByTime(FLUSH_MS)
    expect(s.alerts['LINE_BLOCKED:MAIN'].state).toBe('OPEN')
  })

  it('다시 받은 목록에 없는 구역 경보는 지운다', async () => {
    api.lists.alerts = [blocked('a', 'M2'), blocked('b', 'M5')]
    const s = usePlantStore()
    await s.start()
    api.lists.alerts = [blocked('b', 'M5')]
    api.handlers.onStatus('open') // 첫 open
    api.handlers.onStatus('open') // 다시 연결 → 목록 다시 받기
    await vi.waitFor(() => expect(s.alerts['LINE_BLOCKED:MAIN'].targetLabel).toBe('M5 구간'))
  })
})

describe('focusAlert (3D BF 카드 → 경보 서랍)', () => {
  it('누를 때마다 번호가 올라가고 경보 id를 문자열로 담는다. 같은 경보를 다시 눌러도 새 신호', () => {
    const s = usePlantStore()
    expect(s.alertFocus).toEqual({ seq: 0, id: null })
    s.focusAlert(12)
    expect(s.alertFocus).toEqual({ seq: 1, id: '12' })
    s.focusAlert(12)
    expect(s.alertFocus).toEqual({ seq: 2, id: '12' })
  })

  it('id가 없으면(경보 없음) id는 null — 서랍만 열라는 신호', () => {
    const s = usePlantStore()
    s.focusAlert()
    s.focusAlert(null)
    expect(s.alertFocus).toEqual({ seq: 2, id: null })
  })
})

describe('select / clearSelection', () => {
  it('선택·같은 것 다시·잘못된 kind·해제', () => {
    const s = usePlantStore()
    s.select('agv', 'AGV-B01')
    const first = s.selected
    expect(first).toEqual({ kind: 'agv', id: 'AGV-B01' })
    s.select('agv', 'AGV-B01')
    expect(s.selected).toBe(first)
    s.select('equipment', 'S1-EQ1')
    expect(s.selected).toEqual({ kind: 'equipment', id: 'S1-EQ1' })
    s.select('robot', 'X')
    expect(s.selected).toBeNull()
    s.select('zone', 'BF')
    s.select('vehicle', '')
    expect(s.selected).toBeNull()
    s.select('vehicle', 'PV5-1')
    s.clearSelection()
    expect(s.selected).toBeNull()
  })
})

describe('ackAlert', () => {
  it('서버가 돌려준 경보로 바꿈', async () => {
    const s = usePlantStore()
    s.alerts = { R1: alert('R1') }
    api.ackResult = alert('R1', { state: 'ACKED', ackedBy: '관제 요원' })
    const r = await s.ackAlert('R1')
    expect(r.state).toBe('ACKED')
    expect(s.alerts.R1.ackedBy).toBe('관제 요원')
  })

  it('본문 없이 성공하면 ACKED로 표시, 두 번 눌러도 같음', async () => {
    const s = usePlantStore()
    s.alerts = { R1: alert('R1') }
    api.ackResult = null
    await s.ackAlert('R1')
    const at = s.alerts.R1.ackedAt
    await s.ackAlert('R1')
    expect(s.alerts.R1.state).toBe('ACKED')
    expect(s.alerts.R1.ackedAt).toBe(at)
  })

  it('버퍼에 남은 예전 OPEN 값이 확인을 덮지 않음', async () => {
    vi.useFakeTimers()
    const s = usePlantStore()
    s.alerts = { R1: alert('R1') }
    s.applyMessage('alert', alert('R1'))
    api.ackResult = null
    await s.ackAlert('R1')
    vi.advanceTimersByTime(FLUSH_MS)
    expect(s.alerts.R1.state).toBe('ACKED')
  })

  it('실패하면 throw, 상태는 그대로', async () => {
    const s = usePlantStore()
    s.alerts = { R1: alert('R1') }
    api.ackError = new Error('403')
    await expect(s.ackAlert('R1')).rejects.toThrow('403')
    expect(s.alerts.R1.state).toBe('OPEN')
  })

  it('409(이미 확인·해제): 던지지 않고 목록을 다시 받아 지금 상태를 보인다', async () => {
    const s = usePlantStore()
    s.alerts = { R1: alert('R1') }
    api.ackError = Object.assign(new Error('이미 확인한 경보입니다.'), { status: 409 })
    api.lists.alerts = [alert('R1', { state: 'ACKED', ackedBy: '00000002' })]
    const r = await s.ackAlert('R1')
    expect(r.state).toBe('ACKED')
    expect(s.alerts.R1.ackedBy).toBe('00000002')
  })
})

describe('camera', () => {
  it('명령 번호가 올라감', () => {
    const s = usePlantStore()
    s.camera('top')
    s.camera('top')
    expect(s.cameraCommand).toEqual({ seq: 2, name: 'top' })
  })
})

// 서버가 빈 기준정보(버전 0)일 때: 필수 시트는 200 + 빈 rows (docs/api/master-data-admin.md)
function emptySheets() {
  const out = clone(GH)
  for (const name of REQUIRED_SHEETS) out[name] = { ...out[name], rows: [] }
  return out
}
const drain = async () => {
  for (let i = 0; i < 10; i++) await Promise.resolve() // 가짜 시계: 마이크로태스크만 비운다
}

describe('reloadMaster — 기준정보 변경 알림(/topic/master-data)', () => {
  beforeEach(() => vi.useFakeTimers())

  it('알림 1번 → 300ms 뒤 기준정보 다시 받기 1번, 배치 교체', async () => {
    const s = usePlantStore()
    await s.start()
    const before = s.layout
    fetchMasterSheets.mockClear()
    s.reloadMaster()
    await vi.advanceTimersByTimeAsync(MASTER_RELOAD_MS - 1)
    expect(fetchMasterSheets).toHaveBeenCalledTimes(0) // 바로 받지 않는다
    await vi.advanceTimersByTimeAsync(1)
    await drain()
    expect(fetchMasterSheets).toHaveBeenCalledTimes(1)
    expect(s.layout).not.toBe(before)
    expect(s.layout.CELL_IDS).toEqual(['S1', 'S2', 'S3', 'S4'])
  })

  it('300ms 안에 알림 3번 → 다시 받기 1번', async () => {
    const s = usePlantStore()
    await s.start()
    fetchMasterSheets.mockClear()
    s.reloadMaster()
    await vi.advanceTimersByTimeAsync(100)
    s.reloadMaster()
    await vi.advanceTimersByTimeAsync(100)
    s.reloadMaster()
    await vi.advanceTimersByTimeAsync(MASTER_RELOAD_MS * 3)
    await drain()
    expect(fetchMasterSheets).toHaveBeenCalledTimes(1)
  })

  it('실시간 연결의 기준정보 알림이 reloadMaster로 이어짐', async () => {
    const s = usePlantStore()
    await s.start()
    fetchMasterSheets.mockClear()
    api.handlers.onMasterData({ version: 2, appliedAt: '2026-11-18T10:00:00+09:00' })
    await vi.advanceTimersByTimeAsync(MASTER_RELOAD_MS)
    await drain()
    expect(fetchMasterSheets).toHaveBeenCalledTimes(1)
  })

  it('필수 시트가 모두 비면 masterEmpty (오류 아님), layout null', async () => {
    api.sheets = emptySheets()
    const s = usePlantStore()
    await s.start()
    expect(s.masterEmpty).toBe(true)
    expect(s.masterError).toBeNull()
    expect(s.layout).toBeNull()
    expect(api.connectCalls).toBe(1) // 알림을 받으려면 연결은 연다
  })

  it('빈 기준정보로 시작 → 알림 → 새로고침 없이 배치가 생기고 masterEmpty 해제', async () => {
    api.sheets = emptySheets()
    const s = usePlantStore()
    await s.start()
    api.sheets = clone(GH)
    api.handlers.onMasterData({ version: 1, appliedAt: null })
    await vi.advanceTimersByTimeAsync(MASTER_RELOAD_MS)
    await drain()
    expect(s.masterEmpty).toBe(false)
    expect(s.masterError).toBeNull()
    expect(s.layout.CELL_IDS).toEqual(['S1', 'S2', 'S3', 'S4'])
  })

  it('필수 시트 일부만 비면 빈 상태가 아니라 masterError', async () => {
    api.sheets.edges.rows = []
    const s = usePlantStore()
    await s.start()
    expect(s.masterEmpty).toBe(false)
    expect(s.masterError).not.toBeNull()
  })

  it('stop하면 기다리던 다시 받기는 하지 않는다', async () => {
    const s = usePlantStore()
    await s.start()
    fetchMasterSheets.mockClear()
    s.reloadMaster()
    s.stop()
    await vi.advanceTimersByTimeAsync(MASTER_RELOAD_MS * 2)
    expect(fetchMasterSheets).toHaveBeenCalledTimes(0)
  })

  it('늦게 끝난 옛 다시 받기는 새 결과를 덮지 않는다', async () => {
    const s = usePlantStore()
    await s.start()
    // 첫 다시 받기: 응답이 늦게 온다(빈 기준정보)
    let releaseOld
    fetchMasterSheets.mockImplementationOnce(
      () => new Promise((resolve) => (releaseOld = () => resolve(emptySheets()))),
    )
    s.reloadMaster()
    await vi.advanceTimersByTimeAsync(MASTER_RELOAD_MS)
    // 둘째 다시 받기: 먼저 끝난다(정상 기준정보)
    s.reloadMaster()
    await vi.advanceTimersByTimeAsync(MASTER_RELOAD_MS)
    await drain()
    const fresh = s.layout
    releaseOld()
    await drain()
    expect(s.layout).toBe(fresh)
    expect(s.masterEmpty).toBe(false)
  })
})

// T3-VVV: 미등록(서버 기준정보 버전 0)이면 관제 화면에 장비·차량·AGV를 하나도 넣지 않는다.
// DB에 옛 상태가 남아 REST·실시간이 값을 주더라도 그리지 않고, 등록 알림 뒤 목록을 다시 받아 그린다
describe('미등록(빈 기준정보)이면 목록·실시간 값을 넣지 않는다', () => {
  beforeEach(() => vi.useFakeTimers())

  const fillServer = () => {
    api.lists.agvs = [agv('AGV-B01', 10)]
    api.lists.equipments = [{ equipId: 'S1-PLC1', state: 'RUN' }]
    api.lists.vehicles = [{ bodyNo: 'PV5-261122-0001', spec: 'CARGO' }]
  }

  it('기준정보가 있으면 지금과 같이 목록·실시간 값을 넣는다', async () => {
    fillServer()
    const s = usePlantStore()
    await s.start()
    expect(Object.keys(s.agvs)).toEqual(['AGV-B01'])
    expect(Object.keys(s.equipments)).toEqual(['S1-PLC1'])
    expect(Object.keys(s.vehicles)).toEqual(['PV5-261122-0001'])
    expect(s.applyMessage('agv', agv('AGV-B02', 20))).toBe(true)
    await vi.advanceTimersByTimeAsync(FLUSH_MS)
    expect(s.agvs['AGV-B02'].x).toBe(20)
  })

  it('미등록이면 REST가 값을 줘도 비어 있고 실시간 값도 버린다', async () => {
    fillServer()
    api.sheets = emptySheets()
    const s = usePlantStore()
    await s.start()
    expect(s.masterEmpty).toBe(true)
    expect(s.agvs).toEqual({})
    expect(s.equipments).toEqual({})
    expect(s.vehicles).toEqual({})
    expect(s.applyMessage('agv', agv('AGV-B02', 20))).toBe(false)
    await vi.advanceTimersByTimeAsync(FLUSH_MS)
    expect(s.agvs).toEqual({})
    expect(api.connectCalls).toBe(1) // 등록 알림을 받으려면 연결은 연다
  })

  it('등록 알림을 받으면 기준정보와 목록을 다시 받아 그린다', async () => {
    fillServer()
    api.sheets = emptySheets()
    const s = usePlantStore()
    await s.start()
    fetchAgvs.mockClear()

    api.sheets = clone(GH)
    api.handlers.onMasterData({ version: 1, appliedAt: null })
    await vi.advanceTimersByTimeAsync(MASTER_RELOAD_MS)
    await drain()

    expect(s.layout.CELL_IDS).toEqual(['S1', 'S2', 'S3', 'S4'])
    expect(fetchAgvs).toHaveBeenCalledTimes(1)
    expect(Object.keys(s.agvs)).toEqual(['AGV-B01'])
    expect(Object.keys(s.vehicles)).toEqual(['PV5-261122-0001'])
    expect(s.applyMessage('agv', agv('AGV-B02', 20))).toBe(true)
    await vi.advanceTimersByTimeAsync(FLUSH_MS)
    expect(s.agvs['AGV-B02'].x).toBe(20)
  })
})
