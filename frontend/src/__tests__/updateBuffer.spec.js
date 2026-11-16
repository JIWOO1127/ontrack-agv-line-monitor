import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { createUpdateBuffer } from '../realtime/updateBuffer'

const EQ = '/topic/equipments'
const run = { equip_id: 'S1-PLC1', state: 'RUN' }

describe('updateBuffer: 화면 갱신 제한 (AGENTS.md §8)', () => {
  let apply
  let buffer

  beforeEach(() => {
    vi.useFakeTimers()
    apply = vi.fn()
    buffer = createUpdateBuffer({ apply, idField: { [EQ]: 'equip_id' }, intervalMs: 500 })
  })

  afterEach(() => {
    buffer.stop()
    vi.useRealTimers()
  })

  it('같은 변경이 두 번 오면 화면 갱신은 한 번', () => {
    buffer.push(EQ, run)
    buffer.push(EQ, { ...run })

    vi.advanceTimersByTime(500)

    expect(apply).toHaveBeenCalledTimes(1)
    expect(apply).toHaveBeenCalledWith([{ channel: EQ, item: run }])
  })

  it('이미 화면에 있는 값과 같은 것이 다시 오면 갱신하지 않는다', () => {
    buffer.push(EQ, run)
    vi.advanceTimersByTime(500)

    buffer.push(EQ, { ...run })
    vi.advanceTimersByTime(500)

    expect(apply).toHaveBeenCalledTimes(1)
  })

  it('0.5초 안에 여러 번 바뀌면 마지막 값 하나로 한 번에 갱신한다', () => {
    buffer.push(EQ, run)
    buffer.push(EQ, { ...run, state: 'IDLE' })
    buffer.push(EQ, { ...run, state: 'FAULT' })

    vi.advanceTimersByTime(499)
    expect(apply).not.toHaveBeenCalled()

    vi.advanceTimersByTime(1)
    expect(apply).toHaveBeenCalledTimes(1)
    expect(apply.mock.calls[0][0]).toEqual([{ channel: EQ, item: { ...run, state: 'FAULT' } }])
  })

  it('여러 설비가 바뀌어도 0.5초에 한 번 묶어서 갱신한다', () => {
    buffer.push(EQ, run)
    buffer.push(EQ, { equip_id: 'S2-EQ1', state: 'RUN' })

    vi.advanceTimersByTime(500)

    expect(apply).toHaveBeenCalledTimes(1)
    expect(apply.mock.calls[0][0]).toHaveLength(2)
  })

  it('REST로 채운 값과 같은 메시지는 갱신하지 않는다', () => {
    buffer.seed(EQ, [run])

    buffer.push(EQ, { ...run })
    vi.advanceTimersByTime(500)

    expect(apply).not.toHaveBeenCalled()
  })

  it('기다리는 동안 화면 값과 같은 값으로 되돌아오면 갱신하지 않는다', () => {
    buffer.seed(EQ, [run])

    buffer.push(EQ, { ...run, state: 'IDLE' })
    buffer.push(EQ, { ...run }) // 마지막 값이 화면 값과 같다
    vi.advanceTimersByTime(500)

    expect(apply).not.toHaveBeenCalled()
  })
})
