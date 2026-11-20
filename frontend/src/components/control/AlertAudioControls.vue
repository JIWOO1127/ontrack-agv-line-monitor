<script setup>
// 경보음·자동 낭독 버튼. 상태와 재생은 앱 단위 스토어(useAlertAudioStore)가 갖고 있어
// 관제 화면을 떠났다 돌아와도 설정이 유지된다.
import { storeToRefs } from 'pinia'
import { useControlLocale } from '@/domain/controlLocale'
import { useAlertAudioStore } from '@/stores/alertAudio'

const { t, narrationAvailable } = useControlLocale()
const audio = useAlertAudioStore()
const {
  soundEnabled: audioEnabled,
  narrationEnabled: speechEnabled,
  soundStarting: audioStarting,
  narrationStarting: speechStarting,
  soundError: audioError,
  narrationError: speechError,
} = storeToRefs(audio)
const supported = audio.supported
const toggleAudio = () => audio.toggleSound()
const toggleSpeech = () => audio.toggleNarration()
</script>

<template>
  <div
    class="audio-controls"
    :aria-label="t('경보 음성 설정', 'Alert audio settings', '警報音声の設定', '警报语音设置')"
  >
    <button
      type="button"
      data-test="alert-sound"
      :aria-pressed="audioEnabled"
      :disabled="!supported || audioStarting"
      @click="toggleAudio"
    >
      {{ t('경보음', 'Sound', '警報音', '警报声') }}
    </button>
    <button
      type="button"
      data-test="alert-narration"
      :aria-pressed="speechEnabled"
      :disabled="!supported || speechStarting || !narrationAvailable"
      :title="
        narrationAvailable
          ? undefined
          : t(
              '일본어 자동 낭독은 지원하지 않습니다.',
              'Narration is not available in Japanese.',
              '日本語の自動読み上げは対応していません。',
              '不支持日语自动播报。',
              'Không hỗ trợ đọc tự động bằng tiếng Nhật.',
            )
      "
      @click="toggleSpeech"
    >
      {{ t('자동 낭독', 'Narration', '自動読み上げ', '自动播报') }}
    </button>
    <span v-if="audioError" class="audio-error" role="status">
      {{
        t(
          '경보음을 켜지 못했습니다.',
          'Alert sound could not be enabled.',
          '警報音を有効にできませんでした。',
          '无法启用警报声。',
          'Không thể bật âm báo.',
        )
      }}
    </span>
    <span v-if="speechError" class="audio-error" role="status">
      {{
        t(
          '경보 음성을 재생하지 못했습니다.',
          'Alert narration could not be played.',
          '警報音声を再生できませんでした。',
          '无法播放警报语音。',
          'Không thể phát giọng đọc cảnh báo.',
        )
      }}
    </span>
  </div>
</template>

<style scoped>
.audio-controls {
  display: flex;
  align-items: center;
  gap: 4px;
  position: relative;
}
button {
  padding: 3px 6px;
  border: 1px solid var(--line-strong);
  border-radius: var(--radius);
  color: var(--text);
  background: var(--surface);
  font: inherit;
  font-size: var(--fs-sm);
  white-space: nowrap;
  cursor: pointer;
}
button[aria-pressed='true'] {
  background: var(--text);
  color: var(--surface);
}
button:disabled {
  cursor: default;
  opacity: 0.6;
}
.audio-error {
  position: absolute;
  top: calc(100% + 4px);
  right: 0;
  padding: 4px 8px;
  background: var(--surface);
  border: 1px solid var(--line);
  white-space: nowrap;
}
</style>
