import { afterEach, describe, expect, it, vi } from 'vitest'
import { fetchAlertHistory } from '../history'
import { fetchMasterSheets } from '../masterData'
import { createGenerator, seededRandom } from '../fake/generator'
import { resetFakeGenerator } from '../fake/runtime'

const T0 = Date.parse('2026-11-16T09:00:00+09:00')

describe('경보 이력 (fake 모드)', () => {
  afterEach(() => resetFakeGenerator())

  it('관제 목록에서 지운 해제 경보도 이력에 남고, 해제 시각이 있다', async () => {
    const gen = createGenerator(await fetchMasterSheets(), {
      now: T0,
      random: seededRandom(3),
      config: { keepClosedMs: 1000 },
    })
    resetFakeGenerator(gen)
    for (let t = T0; t <= T0 + 20 * 60_000; t += 500) gen.tick(t) // 관제 화면처럼 조금씩 진행

    const shown = gen.snapshot().alerts.map((a) => a.id)
    const hist = await fetchAlertHistory()
    const cleared = hist.filter((a) => a.state === 'CLEARED')
    expect(cleared.length).toBeGreaterThan(0)
    // 관제 목록(snapshot)에는 없지만 이력에는 있는 해제 경보
    expect(cleared.some((a) => !shown.includes(a.id))).toBe(true)
    for (const a of cleared) expect(a.clearedAt).toBeGreaterThanOrEqual(a.openedAt)
    // 최근 바뀐 것이 앞
    for (let i = 1; i < hist.length; i++)
      expect(hist[i - 1].updatedAt).toBeGreaterThanOrEqual(hist[i].updatedAt)
    // 해제 경보 보관은 50건까지
    expect(cleared.filter((a) => !shown.includes(a.id)).length).toBeLessThanOrEqual(50)
  })
})

describe('경보 이력 (server 모드)', () => {
  afterEach(() => {
    vi.unstubAllEnvs()
    vi.restoreAllMocks()
  })

  it('GET /api/recommendations 를 정규화해서 돌려준다', async () => {
    vi.stubEnv('VITE_API_MODE', 'server')
    const body = {
      items: [
        {
          id: 12,
          type: 'EQUIP_FAULT',
          level: 'CRITICAL',
          status: 'CLEARED',
          target: 'M1-EQ1',
          target_kind: 'EQUIPMENT',
          margin_s: null,
          margin_state: null,
          calc: null,
          causes: [],
          actions: [],
          opened_at: '2026-11-16T18:02:10+09:00',
          updated_at: '2026-11-16T18:04:10+09:00',
          acked_by: '20261116',
          acked_at: '2026-11-16T18:03:00+09:00',
          cleared_at: '2026-11-16T18:04:10+09:00',
        },
      ],
      total: 1,
    }
    globalThis.fetch = vi.fn().mockResolvedValue({
      status: 200,
      ok: true,
      headers: new Headers({ 'content-type': 'application/json' }),
      text: async () => JSON.stringify(body),
    })
    const [a] = await fetchAlertHistory()
    expect(globalThis.fetch.mock.calls[0][0]).toBe('/api/recommendations')
    expect(a).toMatchObject({
      id: '12',
      kind: 'EQUIP_FAULT',
      state: 'CLEARED',
      target: 'M1-EQ1',
      ackedBy: '20261116',
    })
    expect((a.clearedAt - a.openedAt) / 1000).toBe(120)
  })
})
