import { describe, it, expect, vi, afterEach } from 'vitest'
import { connectRealtime, parseFrame, wsUrl } from '../realtime'
import { fetchMasterSheets } from '../masterData'
import { createGenerator, seededRandom } from '../fake/generator'
import { resetFakeGenerator } from '../fake/runtime'

const flush = () => new Promise((r) => setTimeout(r, 0))

describe('realtime', () => {
  afterEach(() => {
    vi.useRealTimers()
    resetFakeGenerator()
  })

  it('wsUrl: http → ws, https → wss, 같은 호스트의 /ws', () => {
    expect(wsUrl({ protocol: 'http:', host: 'localhost:5173' })).toBe('ws://localhost:5173/ws')
    expect(wsUrl({ protocol: 'https:', host: 'ontrack.example' })).toBe('wss://ontrack.example/ws')
  })

  it('parseFrame: 토픽별로 정규화, 배열 본문도 받고, 깨진 JSON·모르는 토픽은 버린다', () => {
    const [m] = parseFrame(
      '/topic/zones',
      '{"zone_id":"BF","state":"RUN","occupied":1,"capacity":2}',
    )
    expect(m).toMatchObject({ kind: 'zone', item: { zoneId: 'BF', bufferUsed: 1 } })
    expect(
      parseFrame('/topic/tasks', '[{"task_id":"T-1"},{"task_id":"T-2"}]').map((x) => x.item.taskId),
    ).toEqual(['T-1', 'T-2'])
    expect(parseFrame('/topic/agvs', '{깨짐')).toEqual([])
    expect(parseFrame('/topic/unknown', '{}')).toEqual([])
  })

  it('fake: 상태 connecting → fake, 0.1초마다 메시지, 끊으면 closed 후 조용', async () => {
    const sheets = await fetchMasterSheets()
    vi.useFakeTimers({ now: Date.parse('2026-11-16T09:00:00+09:00') })
    resetFakeGenerator(
      createGenerator(sheets, {
        now: Date.now(),
        random: seededRandom(1),
        config: { warmupMs: 0, commLossEveryMs: 0 },
      }),
    )
    const statuses = []
    const msgs = []
    const disconnect = connectRealtime({
      onMessage: (kind, item) => msgs.push({ kind, item }),
      onStatus: (s) => statuses.push(s),
    })
    await vi.advanceTimersByTimeAsync(0)
    expect(statuses).toEqual(['connecting', 'fake'])
    await vi.advanceTimersByTimeAsync(2000)
    const agv = msgs.filter((m) => m.kind === 'agv')
    // AGV 6대 × 초당 2번 × 2초 ≈ 24
    expect(agv.length).toBeGreaterThanOrEqual(20)
    expect(agv.length).toBeLessThanOrEqual(28)
    disconnect()
    expect(statuses.at(-1)).toBe('closed')
    const n = msgs.length
    await vi.advanceTimersByTimeAsync(2000)
    expect(msgs.length).toBe(n)
  })

  it('fake: 기본 핸들러만 있어도 오류 없이 연결·끊기', async () => {
    const d = connectRealtime({})
    await flush()
    expect(() => d()).not.toThrow()
  })
})
