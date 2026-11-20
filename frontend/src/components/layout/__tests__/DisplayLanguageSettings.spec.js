import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { fetchUiTranslations } from '@/api/uiTranslations'
import { useControlLocale } from '@/domain/controlLocale'
import DisplayLanguageSettings from '../DisplayLanguageSettings.vue'

vi.mock('@/api/uiTranslations', () => ({ fetchUiTranslations: vi.fn() }))
vi.mock('@/api/mode', () => ({ apiMode: () => 'server' }))

afterEach(async () => {
  vi.mocked(fetchUiTranslations).mockReset()
  await useControlLocale().setLanguage('ko', { translate: false })
})

describe('display language settings', () => {
  it('tells the operator when only some translation batches loaded and retries them', async () => {
    vi.mocked(fetchUiTranslations)
      .mockResolvedValueOnce({ language: 'ja', source: 'ollama', messages: {}, next_part: 1 })
      .mockResolvedValueOnce({ language: 'ja', source: 'fallback', messages: {}, next_part: null })
    const wrapper = mount(DisplayLanguageSettings)
    await useControlLocale().setLanguage('ja')
    await flushPromises()
    expect(wrapper.get('[data-test="translation-partial"]').text()).toBe(
      '追加の翻訳の一部を読み込めませんでした。残りは標準の文言を使用します。',
    )

    vi.mocked(fetchUiTranslations).mockResolvedValue({
      language: 'ja',
      source: 'ollama',
      messages: {},
      next_part: null,
    })
    await wrapper.get('[data-test="translation-retry"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-test="translation-partial"]').exists()).toBe(false)
    expect(wrapper.find('[data-test="translation-retry"]').exists()).toBe(false)
  })
})
