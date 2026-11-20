// 경보음·자동 낭독 (T3-70). 화면(관제 → 이력 → 관제)을 옮겨도 설정·AudioContext·실시간 구독이 남도록
// 앱 단위 스토어에 둔다. 저장소(localStorage 등)에는 쓰지 않는다: 새로고침·새 브라우저 세션은 다시 음소거로 시작하고,
// 브라우저 정책상 처음 켤 때는 사용자 클릭이 필요하다.
import { defineStore } from 'pinia'
import { ref, watch } from 'vue'
import { requestAlertAudio } from '@/api/plant'
import { MAIN_BLOCKED_ID, isMainLineBlocked } from '@/domain/lineBlocked'
import { audibleAlert, isNarratedAlert, playAlertTone } from '@/domain/alertAudio'
import { useControlLocale } from '@/domain/controlLocale'
import { createNarrationQueue } from '@/domain/narrationQueue'
import { usePlantStore } from './plant'
import { useSessionStore } from './session'

const audioContextClass = () => globalThis.AudioContext ?? globalThis.webkitAudioContext

export const useAlertAudioStore = defineStore('alertAudio', () => {
  const plant = usePlantStore()
  const session = useSessionStore()
  const { narrationLanguage, narrationAvailable } = useControlLocale()

  const soundEnabled = ref(false)
  const narrationEnabled = ref(false)
  const soundStarting = ref(false)
  const narrationStarting = ref(false)
  const soundError = ref(false)
  const narrationError = ref(false)
  const supported = Boolean(audioContextClass())
  const highestById = new Map()
  let context = null // 경보음과 낭독이 함께 쓰는 하나뿐인 AudioContext

  async function startContext() {
    context ??= new (audioContextClass())()
    await context.resume()
    return context.state === 'running'
  }

  function suspendIfIdle() {
    if (context && !soundEnabled.value && !narrationEnabled.value)
      void context.suspend().catch(() => {})
  }

  async function toggleSound() {
    soundError.value = false
    if (soundEnabled.value) {
      soundEnabled.value = false
      suspendIfIdle()
      return
    }
    soundStarting.value = true
    try {
      soundEnabled.value = await startContext()
    } catch {
      soundError.value = true
    } finally {
      soundStarting.value = false
    }
  }

  async function toggleNarration() {
    narrationError.value = false
    if (narrationEnabled.value) {
      narrationEnabled.value = false
      queue.cancel()
      suspendIfIdle()
      return
    }
    narrationStarting.value = true
    try {
      narrationEnabled.value = await startContext()
    } catch {
      narrationError.value = true
    } finally {
      narrationStarting.value = false
    }
  }

  async function playAudio(audio, signal) {
    if (!audio) throw new Error('Alert audio unavailable')
    const buffer = await context.decodeAudioData(await audio.arrayBuffer())
    if (signal.aborted) return
    await new Promise((resolve) => {
      const source = context.createBufferSource()
      const stop = () => {
        try {
          source.stop()
        } catch {
          // 이미 끝난 재생
        }
        resolve()
      }
      source.buffer = buffer
      source.connect(context.destination)
      source.onended = () => {
        signal.removeEventListener('abort', stop)
        source.disconnect()
        resolve()
      }
      signal.addEventListener('abort', stop, { once: true })
      source.start()
    })
  }

  const queue = createNarrationQueue({
    fetchAudio: (alert, signal) => requestAlertAudio(alert.id, narrationLanguage.value, { signal }),
    play: playAudio,
    // 대기하는 동안 확인·해제·격상됐으면 그 안내는 건너뛴다
    isCurrent: (alert) => {
      // 메인 라인 막힘은 화면에 묶은 경보 하나만 있어서, 구역별 원본은 그 경보로 상태를 본다
      const now = plant.alerts[isMainLineBlocked(alert) ? MAIN_BLOCKED_ID : alert.id]
      return now?.state === 'OPEN' && now.level === alert.level
    },
    onError: () => (narrationError.value = true),
    onPlayed: () => (narrationError.value = false),
  })

  function onRealtimeAlert(alert, previous) {
    if (alert.state === 'CLEARED') queue.remove(alert.id)
    if (!audibleAlert(alert, previous, highestById)) return
    if (soundEnabled.value && context?.state === 'running') playAlertTone(context, alert.level)
    // 낭독하지 않는 언어(일본어)에서는 요청하지 않는다. 언어를 바꾸면 아래 watch가 대기열을 비운다
    if (narrationEnabled.value && narrationAvailable.value && isNarratedAlert(alert))
      queue.enqueue(alert)
  }

  // 스토어는 앱에 하나라 구독도 하나다
  plant.onRealtimeAlert(onRealtimeAlert)
  watch(narrationLanguage, () => queue.cancel())

  // 로그아웃하면 다음 사용자를 위해 음소거로 돌아간다
  function reset() {
    queue.cancel()
    soundEnabled.value = false
    narrationEnabled.value = false
    soundError.value = false
    narrationError.value = false
    suspendIfIdle()
  }
  watch(
    () => session.isLoggedIn,
    (loggedIn) => {
      if (!loggedIn) reset()
    },
  )

  return {
    supported,
    soundEnabled,
    narrationEnabled,
    soundStarting,
    narrationStarting,
    soundError,
    narrationError,
    toggleSound,
    toggleNarration,
    reset,
  }
})
