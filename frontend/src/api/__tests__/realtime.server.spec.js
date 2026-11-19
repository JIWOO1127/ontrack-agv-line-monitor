// 서버 모드 실시간 연결: STOMP Client를 가짜로 바꿔 구독 토픽과 메시지 전달만 본다.
import { describe, it, expect, vi, beforeEach } from 'vitest'

const stomp = vi.hoisted(() => ({ client: null }))

vi.mock('@stomp/stompjs', () => ({
  Client: class {
    constructor(config) {
      this.config = config
      this.subs = {}
      stomp.client = this
    }
    activate() {}
    deactivate() {}
    subscribe(destination, cb) {
      this.subs[destination] = cb
    }
  },
}))
vi.mock('../mode', () => ({ apiMode: () => 'server', isFakeMode: () => false }))

import { connectRealtime, parseMasterDataFrame, MASTER_DATA_TOPIC } from '../realtime'

beforeEach(() => {
  stomp.client = null
})

describe('realtime (server) — 기준정보 변경 알림', () => {
  it('parseMasterDataFrame: version·applied_at → {version, appliedAt}, 틀린 본문은 null', () => {
    expect(
      parseMasterDataFrame('{"version":2,"applied_at":"2026-11-18T10:00:00.000+09:00"}'),
    ).toEqual({ version: 2, appliedAt: '2026-11-18T10:00:00.000+09:00' })
    expect(parseMasterDataFrame('{"version":0}')).toEqual({ version: 0, appliedAt: null })
    expect(parseMasterDataFrame('{깨짐')).toBeNull()
    expect(parseMasterDataFrame('{}')).toBeNull()
    expect(parseMasterDataFrame('{"version":"2"}')).toBeNull()
    expect(parseMasterDataFrame('{"version":-1}')).toBeNull()
    expect(parseMasterDataFrame('null')).toBeNull()
  })

  it('연결되면 /topic/master-data도 구독하고, 받은 알림을 onMasterData로 넘긴다', () => {
    const got = []
    const msgs = []
    connectRealtime({
      onMessage: (kind, item) => msgs.push({ kind, item }),
      onMasterData: (m) => got.push(m),
    })
    stomp.client.config.onConnect()
    expect(Object.keys(stomp.client.subs)).toContain(MASTER_DATA_TOPIC)
    expect(MASTER_DATA_TOPIC).toBe('/topic/master-data')

    stomp.client.subs[MASTER_DATA_TOPIC]({ body: '{"version":3,"applied_at":null}' })
    stomp.client.subs[MASTER_DATA_TOPIC]({ body: '{깨짐' }) // 버린다
    expect(got).toEqual([{ version: 3, appliedAt: null }])
    expect(msgs).toEqual([]) // 실시간 값(onMessage)으로 섞이지 않는다
  })

  it('onMasterData가 없어도 알림을 받으면 오류 없음', () => {
    connectRealtime({ onMessage: () => {} })
    stomp.client.config.onConnect()
    expect(() =>
      stomp.client.subs[MASTER_DATA_TOPIC]({ body: '{"version":1,"applied_at":null}' }),
    ).not.toThrow()
  })
})
