<script setup>
import { apiMode } from '@/api/mode'
import { CONTROL_LANGUAGES, useControlLocale } from '@/domain/controlLocale'

const props = defineProps({ translate: { type: Boolean, default: true } })
const { language, setLanguage, retry, status, t } = useControlLocale()
const isServer = apiMode() === 'server'
</script>

<template>
  <details class="settings" data-test="control-settings">
    <summary>{{ t('설정', 'Settings', '設定', '设置') }}</summary>
    <div class="settings-panel">
      <label>
        {{ t('화면 언어', 'Display language', '表示言語', '显示语言') }}
        <select
          :value="language"
          data-test="control-language"
          @change="setLanguage($event.target.value, { translate: props.translate })"
        >
          <option v-for="(name, locale) in CONTROL_LANGUAGES" :key="locale" :value="locale">
            {{ name }}
          </option>
        </select>
      </label>
      <template v-if="props.translate && language !== 'ko'">
        <p v-if="status === 'loading'" role="status">
          {{
            t('번역을 불러오는 중…', 'Loading translations…', '翻訳を読み込み中…', '正在加载翻译…')
          }}
        </p>
        <template v-else-if="status === 'fallback' || status === 'partial'">
          <p v-if="status === 'partial'" role="status" data-test="translation-partial">
            {{
              t(
                '추가 번역 일부를 불러오지 못했습니다. 나머지는 기본 문구를 사용합니다.',
                'Some additional translations could not be loaded. Using built-in labels for the rest.',
                '追加の翻訳の一部を読み込めませんでした。残りは標準の文言を使用します。',
                '部分补充翻译未能加载，其余使用内置文字。',
                'Không tải được một phần bản dịch bổ sung. Phần còn lại dùng nội dung có sẵn.',
              )
            }}
          </p>
          <p v-else role="status">
            {{
              t(
                '추가 번역을 불러오지 못해 기본 문구를 사용합니다.',
                'Additional translations are unavailable. Using built-in labels.',
                '追加の翻訳を読み込めないため、標準の文言を使用します。',
                '无法加载补充翻译，正在使用内置文字。',
                'Không tải được bản dịch bổ sung. Đang dùng nội dung có sẵn.',
              )
            }}
          </p>
          <button v-if="isServer" type="button" data-test="translation-retry" @click="retry">
            {{ t('다시 시도', 'Retry', '再試行', '重试', 'Thử lại') }}
          </button>
        </template>
      </template>
    </div>
  </details>
</template>

<style scoped>
.settings {
  position: relative;
  white-space: nowrap;
  font-size: var(--fs-sm);
}
.settings summary {
  padding: 4px 7px;
  border: 1px solid var(--line-strong);
  border-radius: var(--radius);
  cursor: pointer;
}
.settings-panel {
  position: absolute;
  z-index: 20;
  top: calc(100% + 6px);
  right: 0;
  width: 220px;
  padding: 10px;
  border: 1px solid var(--line-strong);
  border-radius: var(--radius);
  background: var(--surface);
  box-shadow: var(--shadow);
  white-space: normal;
}
.settings-panel label {
  display: grid;
  gap: 4px;
}
.settings-panel p {
  margin: 8px 0 0;
  color: var(--text-2);
}
.settings-panel select,
.settings-panel button {
  padding: 3px;
  border: 1px solid var(--line-strong);
  border-radius: var(--radius);
  background: var(--surface);
  color: var(--text);
  font: inherit;
}
.settings-panel button {
  margin-top: 4px;
}
</style>
