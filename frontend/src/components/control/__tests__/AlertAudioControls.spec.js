import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { usePlantStore } from '@/stores/plant'
import { useAlertAudioStore } from '@/stores/alertAudio'
import { useControlLocale } from '@/domain/controlLocale'
import { requestAlertAudio } from '@/api/plant'
import AlertAudioControls from '../AlertAudioControls.vue'

vi.mock('@/api/plant', { spy: true })

const warning = {
  id: '1',
  kind: 'COMM_LOST',
  target: 'AGV-B01',
  targetKind: 'AGV',
  level: 'WARNING',
  state: 'OPEN',
}

let pinia
let wrapper
let plant
let startTone
let frequencies
let sources
let contexts

function receive(alert) {
  plant.applyMessage('alert', alert)
  plant.flush()
}

const wav = () => ({ arrayBuffer: async () => new ArrayBuffer(0) })
const requestedIds = () => vi.mocked(requestAlertAudio).mock.calls.map(([id]) => id)
// 재생 중인 안내 하나를 끝낸다
async function finishPlayback(index) {
  sources[index].onended()
  await flushPromises()
}

function mountControls() {
  return mount(AlertAudioControls, { global: { plugins: [pinia] } })
}

beforeEach(() => {
  pinia = createPinia()
  setActivePinia(pinia)
  plant = usePlantStore()
  startTone = vi.fn()
  frequencies = []
  sources = []
  contexts = 0
  vi.stubGlobal(
    'AudioContext',
    class {
      constructor() {
        contexts++
      }
      currentTime = 0
      state = 'suspended'
      resume = async () => {
        this.state = 'running'
      }
      suspend = async () => {
        this.state = 'suspended'
      }
      close = async () => {}
      decodeAudioData = async () => ({})
      createBufferSource() {
        const source = {
          connect: vi.fn(),
          disconnect: vi.fn(),
          start: vi.fn(() => sources.push(source)),
          stop: vi.fn(() => source.onended?.()),
        }
        return source
      }
      createOscillator() {
        const frequency = { value: 0 }
        return {
          frequency,
          connect: () => {},
          start: () => {
            frequencies.push(frequency.value)
            startTone()
          },
          stop: () => {},
        }
      }
      createGain() {
        return {
          connect: () => {},
          gain: { setValueAtTime: () => {}, exponentialRampToValueAtTime: () => {} },
        }
      }
    },
  )
  vi.mocked(requestAlertAudio).mockReset()
  vi.mocked(requestAlertAudio).mockImplementation(async () => wav())
  wrapper = mountControls()
})

afterEach(async () => {
  wrapper.unmount()
  await useControlLocale().setLanguage('ko', { translate: false })
  vi.unstubAllGlobals()
})

async function enableNarration() {
  await wrapper.get('[data-test="alert-narration"]').trigger('click')
  await flushPromises()
}

describe('live alert sound', () => {
  it('starts muted, skips existing alerts, and sounds only for a new warning or critical upgrade', async () => {
    receive(warning)
    expect(startTone).not.toHaveBeenCalled()
    await wrapper.get('[data-test="alert-sound"]').trigger('click')
    await flushPromises()
    plant.alerts['2'] = { ...warning, id: '2' }
    receive({ ...warning, id: '2' })
    expect(startTone).not.toHaveBeenCalled()

    receive({ ...warning, id: '3' })
    receive({ ...warning, id: '3' })
    receive({ ...warning, id: '3', level: 'CRITICAL' })
    receive({ ...warning, id: '3' })
    receive({ ...warning, id: '3', level: 'CRITICAL' })
    receive({ ...warning, id: '3', level: 'CRITICAL', state: 'ACKED' })
    receive({ ...warning, id: '3', level: 'CRITICAL', state: 'CLEARED' })
    expect(frequencies).toEqual([440, 880, 660])
  })

  it('keeps sound and narration settings across navigation with one AudioContext and subscription', async () => {
    await wrapper.get('[data-test="alert-sound"]').trigger('click')
    await enableNarration()
    wrapper.unmount() // 관제 → 이력·계획·관리
    receive({ ...warning, id: '4' })
    wrapper = mountControls() // 다시 관제
    await flushPromises()

    expect(wrapper.get('[data-test="alert-sound"]').attributes('aria-pressed')).toBe('true')
    expect(wrapper.get('[data-test="alert-narration"]').attributes('aria-pressed')).toBe('true')
    receive({
      ...warning,
      id: '5',
      kind: 'EQUIP_FAULT',
      targetKind: 'EQUIPMENT',
      level: 'CRITICAL',
    })
    await flushPromises()
    expect(contexts).toBe(1)
    expect(frequencies).toEqual([440, 880, 660])
    expect(requestedIds()).toEqual(['4'])
    await finishPlayback(0)
    expect(requestedIds()).toEqual(['4', '5'])
  })

  it('starts muted again in a new browser session without storing audio settings', async () => {
    const setItem = vi.fn()
    vi.stubGlobal('localStorage', { getItem: () => null, setItem })
    vi.stubGlobal('sessionStorage', { getItem: () => null, setItem })
    await wrapper.get('[data-test="alert-sound"]').trigger('click')
    await enableNarration()
    expect(setItem).not.toHaveBeenCalled()

    wrapper.unmount()
    pinia = createPinia() // 새로고침
    setActivePinia(pinia)
    plant = usePlantStore()
    wrapper = mountControls()
    expect(wrapper.get('[data-test="alert-sound"]').attributes('aria-pressed')).toBe('false')
    expect(wrapper.get('[data-test="alert-narration"]').attributes('aria-pressed')).toBe('false')
    receive({ ...warning, id: '6' })
    await flushPromises()
    expect(startTone).not.toHaveBeenCalled() // 새로고침 전에 켠 소리는 이어지지 않는다
    expect(requestAlertAudio).not.toHaveBeenCalled()
  })

  it('returns to muted when the operator signs out', async () => {
    const { useSessionStore } = await import('@/stores/session')
    const session = useSessionStore()
    session.user = { employeeNo: '20261116', role: 'OPERATOR' }
    await flushPromises()
    await wrapper.get('[data-test="alert-sound"]').trigger('click')
    await enableNarration()
    session.user = null
    await flushPromises()
    expect(useAlertAudioStore().soundEnabled).toBe(false)
    expect(useAlertAudioStore().narrationEnabled).toBe(false)
  })
})

describe('alert narration queue', () => {
  const SUPPORTED = [
    { kind: 'LINE_STOP_RISK', targetKind: 'ZONE', target: 'BF' },
    { kind: 'INSPECTION_IDLE', targetKind: 'EQUIPMENT', target: 'Q-CV1' },
    { kind: 'LINE_BLOCKED', targetKind: 'ZONE', target: 'M5', level: 'CRITICAL' },
    { kind: 'EQUIP_FAULT', targetKind: 'EQUIPMENT', target: 'M1-EQ1', level: 'CRITICAL' },
    { kind: 'INV_TRIP', targetKind: 'EQUIPMENT', target: 'Q-CV1', level: 'CRITICAL' },
    { kind: 'COMM_LOST', targetKind: 'AGV', target: 'AGV-B01' },
    { kind: 'COMM_LOST', targetKind: 'EQUIPMENT', target: 'M1-EQ1' },
    { kind: 'COMM_LOST', targetKind: 'ZONE', target: 'M5' },
  ]

  it('narrates every supported alert kind in the selected language, one after another', async () => {
    await useControlLocale().setLanguage('vi', { translate: false })
    await enableNarration()
    receive({ ...warning, id: 'x', kind: 'UNKNOWN_KIND' })
    SUPPORTED.forEach((alert, i) => receive({ ...warning, ...alert, id: String(10 + i) }))
    await flushPromises()
    for (let i = 0; i < SUPPORTED.length; i++) {
      expect(requestAlertAudio).toHaveBeenLastCalledWith(String(10 + i), 'vi', {
        signal: expect.any(AbortSignal),
      })
      await finishPlayback(i)
    }
    expect(requestedIds()).toEqual(SUPPORTED.map((_, i) => String(10 + i)))
  })

  it('plays a duplicate message once and an escalation to critical again', async () => {
    await enableNarration()
    receive(warning)
    receive(warning)
    await flushPromises()
    await finishPlayback(0)
    receive({ ...warning, state: 'ACKED' })
    receive({ ...warning, level: 'CRITICAL' })
    receive({ ...warning, level: 'CRITICAL' })
    await flushPromises()
    await finishPlayback(1)
    expect(requestedIds()).toEqual(['1', '1'])
    expect(sources).toHaveLength(2)
  })

  it('plays queued alerts first in, first out without interrupting the current one', async () => {
    await enableNarration()
    receive({ ...warning, id: 'a' })
    receive({ ...warning, id: 'b' })
    receive({ ...warning, id: 'c' })
    await flushPromises()
    expect(requestedIds()).toEqual(['a'])
    expect(sources[0].stop).not.toHaveBeenCalled()
    await finishPlayback(0)
    expect(requestedIds()).toEqual(['a', 'b'])
    await finishPlayback(1)
    await finishPlayback(2)
    expect(requestedIds()).toEqual(['a', 'b', 'c'])
  })

  it('skips a waiting narration that was acknowledged before it played', async () => {
    await enableNarration()
    receive({ ...warning, id: 'a' })
    receive({ ...warning, id: 'b' })
    await flushPromises()
    receive({ ...warning, id: 'b', state: 'ACKED' })
    await finishPlayback(0)
    expect(requestedIds()).toEqual(['a'])
    expect(sources).toHaveLength(1)
  })

  it('drops a waiting narration when its alert is cleared', async () => {
    await enableNarration()
    receive({ ...warning, id: 'a' })
    receive({ ...warning, id: 'b' })
    receive({ ...warning, id: 'c' })
    receive({ ...warning, id: 'b', state: 'CLEARED' })
    await flushPromises()
    await finishPlayback(0)
    await finishPlayback(1)
    expect(requestedIds()).toEqual(['a', 'c'])
  })

  it('cancels the current request and the queue when the language changes', async () => {
    let pending
    vi.mocked(requestAlertAudio).mockImplementationOnce(
      (id, language, { signal }) => (pending = signal) && new Promise(() => {}),
    )
    await enableNarration()
    receive({ ...warning, id: 'a' })
    receive({ ...warning, id: 'b' })
    await flushPromises()
    await useControlLocale().setLanguage('zh-CN', { translate: false })
    await flushPromises()
    expect(pending.aborted).toBe(true)
    receive({ ...warning, id: 'c' })
    await flushPromises()
    expect(requestAlertAudio).toHaveBeenLastCalledWith('c', 'zh-CN', expect.anything())
    expect(requestedIds()).toEqual(['a', 'c'])
  })

  it('does not narrate on the Japanese screen and disables the narration button there', async () => {
    await enableNarration()
    await useControlLocale().setLanguage('ja', { translate: false })
    await flushPromises()
    receive({ ...warning, id: 'a' })
    await flushPromises()
    expect(requestAlertAudio).not.toHaveBeenCalled()
    expect(startTone).not.toHaveBeenCalled()
    const button = wrapper.get('[data-test="alert-narration"]')
    expect(button.attributes('disabled')).toBeDefined()
    expect(button.attributes('title')).toBe('日本語の自動読み上げは対応していません。')
    expect(wrapper.find('[role="status"]').exists()).toBe(false)

    await useControlLocale().setLanguage('en', { translate: false })
    await flushPromises()
    receive({ ...warning, id: 'b' })
    await flushPromises()
    expect(requestedIds()).toEqual(['b'])
  })

  it('stops playback and clears the queue when narration is turned off', async () => {
    await enableNarration()
    receive({ ...warning, id: 'a' })
    receive({ ...warning, id: 'b' })
    await flushPromises()
    await wrapper.get('[data-test="alert-narration"]').trigger('click')
    await flushPromises()
    expect(sources[0].stop).toHaveBeenCalled()
    receive({ ...warning, id: 'c' })
    await flushPromises()
    expect(requestedIds()).toEqual(['a'])
  })

  it('moves on to the next alert after a failed one and shows a translated error', async () => {
    vi.mocked(requestAlertAudio)
      .mockRejectedValueOnce(new Error('offline'))
      .mockResolvedValueOnce(null)
    await useControlLocale().setLanguage('vi', { translate: false })
    await wrapper.get('[data-test="alert-sound"]').trigger('click')
    await enableNarration()
    receive({ ...warning, id: 'a' })
    receive({ ...warning, id: 'b' })
    receive({ ...warning, id: 'c' })
    await flushPromises()
    expect(requestedIds()).toEqual(['a', 'b', 'c'])
    expect(startTone).toHaveBeenCalledTimes(3)
    expect(wrapper.get('[role="status"]').text()).toBe('Không thể phát giọng đọc cảnh báo.')
    await finishPlayback(0)
    expect(wrapper.find('[role="status"]').exists()).toBe(false)
  })
})
