import { describe, it, expect, vi, afterEach, beforeAll } from 'vitest'
import * as plant from '../plant'
import { fetchMasterSheets } from '../masterData'
import { createGenerator, seededRandom } from '../fake/generator'
import { resetFakeGenerator } from '../fake/runtime'

const T0 = Date.parse('2026-11-16T09:00:00+09:00')

describe('plant 조회 (fake 모드)', () => {
  let gen
  beforeAll(async () => {
    gen = createGenerator(await fetchMasterSheets(), {
      now: T0,
      random: seededRandom(9),
      config: { commLossEveryMs: 0 },
    })
    resetFakeGenerator(gen)
  })

  it('목록 함수는 정규화 모양 배열을 돌려준다', async () => {
    const [agvs, eq, zones, vehicles, tasks] = await Promise.all([
      plant.fetchAgvs(),
      plant.fetchEquipments(),
      plant.fetchZones(),
      plant.fetchVehicles(),
      plant.fetchTasks(),
    ])
    expect(agvs.length).toBe(6)
    expect(agvs[0]).toHaveProperty('agvId')
    expect(agvs[0]).toHaveProperty('theta')
    expect(eq.find((e) => e.equipId === 'Q-CV1').source).toBe('REAL')
    expect(zones.some((z) => z.zoneId === 'BF')).toBe(true)
    expect(vehicles.length).toBeGreaterThan(0)
    expect(Array.isArray(tasks)).toBe(true)
  })

  it('fetchVehicle: 있으면 차량, 없으면 404', async () => {
    const [v] = await plant.fetchVehicles()
    expect((await plant.fetchVehicle(v.bodyNo)).bodyNo).toBe(v.bodyNo)
    await expect(plant.fetchVehicle('PV5-없음')).rejects.toMatchObject({
      status: 404,
      code: 'NOT_FOUND',
    })
  })

  it('권고 목록과 확인 (두 번 확인해도 같은 결과), 없는 id는 404', async () => {
    gen.tick(T0 + 40_000)
    const recs = await plant.fetchRecommendations()
    expect(recs.length).toBeGreaterThan(0)
    for (const r of recs) expect(['LINE_STOP_RISK', 'INSPECTION_IDLE']).toContain(r.kind)
    const a1 = await plant.ackRecommendation(recs[0].id)
    const a2 = await plant.ackRecommendation(recs[0].id)
    expect(a1.state).toBe('ACKED')
    expect(a2).toEqual(a1)
    await expect(plant.ackRecommendation('없음')).rejects.toMatchObject({ status: 404 })
  })
})

describe('plant 조회 (server 모드)', () => {
  afterEach(() => {
    vi.unstubAllEnvs()
    vi.restoreAllMocks()
  })

  it('/api/agvs {items,total} → 정규화, task 필터는 snake_case 쿼리', async () => {
    vi.stubEnv('VITE_API_MODE', 'server')
    const f = vi.fn(async () => ({
      status: 200,
      ok: true,
      headers: new Headers({ 'content-type': 'application/json' }),
      text: async () =>
        JSON.stringify({ items: [{ agv_id: 'AGV-B02', x: 1, y: 2, theta: 0 }], total: 1 }),
    }))
    globalThis.fetch = f
    const agvs = await plant.fetchAgvs()
    expect(agvs[0]).toMatchObject({ agvId: 'AGV-B02', kind: 'BODY', x: 1, y: 2 })
    await plant.fetchTasks({ agvId: 'AGV-B02' })
    expect(f.mock.calls[1][0]).toBe('/api/tasks?agv_id=AGV-B02')
  })
})
