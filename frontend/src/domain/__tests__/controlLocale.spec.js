import { beforeEach, afterEach, describe, expect, it, vi } from 'vitest'
import {
  BUSY_RETRY_LIMIT,
  BUSY_RETRY_MS,
  CONTROL_LANGUAGES,
  useControlLocale,
} from '../controlLocale'
import { VI_MESSAGES } from '../viMessages'
import { fetchUiTranslations } from '@/api/uiTranslations'

vi.mock('@/api/uiTranslations', () => ({ fetchUiTranslations: vi.fn() }))

const {
  language,
  narrationLanguage,
  narrationAvailable,
  setLanguage,
  restoreLanguage,
  retry,
  status,
  t,
} = useControlLocale()
const messages = { Control: '管制' }

beforeEach(() => {
  vi.mocked(fetchUiTranslations).mockReset()
})

afterEach(async () => {
  await setLanguage('ko')
  vi.unstubAllGlobals()
})

describe('control locale', () => {
  it('restores the stored language and looks up English source keys', async () => {
    vi.stubGlobal('localStorage', { getItem: () => 'ja', setItem: vi.fn() })
    vi.mocked(fetchUiTranslations).mockResolvedValue({ language: 'ja', source: 'ollama', messages })
    await restoreLanguage()
    expect(language.value).toBe('ja')
    expect(fetchUiTranslations).toHaveBeenCalledWith('ja')
    expect(t('관제', 'Control')).toBe('管制')
    expect(t('이력', 'History')).toBe('History')
  })

  it('ignores an older translation response after another language is selected', async () => {
    let resolveJapanese
    vi.mocked(fetchUiTranslations).mockImplementation((locale) =>
      locale === 'ja'
        ? new Promise((resolve) => (resolveJapanese = resolve))
        : Promise.resolve({
            language: locale,
            source: 'ollama',
            messages: { Control: 'Điều khiển' },
          }),
    )
    const old = setLanguage('ja')
    await setLanguage('vi')
    resolveJapanese({ language: 'ja', source: 'ollama', messages })
    await old
    expect(language.value).toBe('vi')
    expect(t('관제', 'Control')).toBe('Điều khiển')
  })

  it('uses English when unavailable and can retry the same language', async () => {
    vi.mocked(fetchUiTranslations)
      .mockRejectedValueOnce(new Error('offline'))
      .mockResolvedValueOnce({ language: 'ja', source: 'ollama', messages })
    await setLanguage('ja')
    expect(status.value).toBe('fallback')
    expect(t('관제', 'Control')).toBe('Control')
    await retry()
    expect(status.value).toBe('ready')
    expect(t('관제', 'Control')).toBe('管制')
  })

  it('keeps the selected Japanese or Simplified Chinese UI while Ollama is unavailable', async () => {
    vi.mocked(fetchUiTranslations).mockResolvedValue({ source: 'fallback', messages: {} })
    await setLanguage('ja')
    expect(t('설정', 'Settings', '設定', '设置')).toBe('設定')
    await setLanguage('zh-CN')
    expect(t('설정', 'Settings', '設定', '设置')).toBe('设置')
  })

  it('persists the choice on the login screen without a protected translation request', async () => {
    await setLanguage('ja', { translate: false })
    expect(language.value).toBe('ja')
    expect(fetchUiTranslations).not.toHaveBeenCalled()
  })

  it.each(Object.keys(CONTROL_LANGUAGES))(
    'restores %s from localStorage and narrates in the same language',
    async (locale) => {
      const store = new Map()
      vi.stubGlobal('localStorage', {
        getItem: (k) => store.get(k) ?? null,
        setItem: (k, v) => store.set(k, v),
      })
      vi.mocked(fetchUiTranslations).mockResolvedValue({ source: 'fallback', messages: {} })
      await setLanguage(locale)
      await setLanguage('ko')
      store.set('ontrack.control.language', locale)
      await restoreLanguage()
      expect(language.value).toBe(locale)
      expect(narrationLanguage.value).toBe(locale)
    },
  )

  it('offers narration in every language except Japanese', async () => {
    vi.mocked(fetchUiTranslations).mockResolvedValue({ source: 'fallback', messages: {} })
    const expected = { ko: true, en: true, ja: false, 'zh-CN': true, vi: true }
    for (const [locale, available] of Object.entries(expected)) {
      await setLanguage(locale)
      expect(narrationAvailable.value).toBe(available)
    }
  })

  it('keeps every language on its built-in labels when Ollama fails, times out, or is busy', async () => {
    const settings = ['설정', 'Settings', '設定', '设置']
    const expected = { ko: '설정', en: 'Settings', ja: '設定', 'zh-CN': '设置', vi: 'Cài đặt' }
    const failures = [
      () => Promise.reject(new Error('timeout')),
      () => Promise.resolve({ source: 'fallback', messages: {} }),
      () => Promise.resolve({ language: 'vi', source: 'ollama', messages: [] }),
      () => Promise.resolve(null),
    ]
    for (const failure of failures) {
      vi.mocked(fetchUiTranslations).mockImplementation(failure)
      for (const [locale, text] of Object.entries(expected)) {
        await setLanguage(locale)
        expect(language.value).toBe(locale)
        expect(t(...settings)).toBe(text)
      }
    }
  })

  it('skips a failed batch, keeps loading the rest, and marks the result partial', async () => {
    vi.mocked(fetchUiTranslations).mockImplementation((locale, part = 0) =>
      Promise.resolve(
        [
          { language: locale, source: 'ollama', messages: { Control: '管制' }, next_part: 1 },
          { language: locale, source: 'fallback', messages: {}, next_part: 2 },
          { language: locale, source: 'ollama', messages: { History: '履歴' }, next_part: null },
        ][part],
      ),
    )
    await setLanguage('ja')
    expect(fetchUiTranslations).toHaveBeenCalledTimes(3)
    expect(t('관제', 'Control')).toBe('管制')
    expect(t('이력', 'History')).toBe('履歴')
    expect(status.value).toBe('partial')
  })

  it('marks the result partial when a later batch request errors, and can reload it', async () => {
    vi.mocked(fetchUiTranslations)
      .mockResolvedValueOnce({ language: 'ja', source: 'ollama', messages, next_part: 1 })
      .mockRejectedValueOnce(new Error('offline'))
    await setLanguage('ja')
    expect(status.value).toBe('partial')
    expect(t('관제', 'Control')).toBe('管制')

    vi.mocked(fetchUiTranslations).mockResolvedValue({ language: 'ja', source: 'ollama', messages })
    await restoreLanguage()
    expect(status.value).toBe('ready')
  })

  it('waits and asks again for the same batch while the server is busy', async () => {
    vi.useFakeTimers()
    try {
      vi.mocked(fetchUiTranslations)
        .mockResolvedValueOnce({ language: 'vi', source: 'ollama', messages: {}, next_part: 1 })
        .mockResolvedValueOnce({ language: 'vi', source: 'busy', messages: {}, next_part: 2 })
        .mockResolvedValueOnce({
          language: 'vi',
          source: 'ollama',
          messages: { 'Only in Ollama': 'Chỉ có trong Ollama' },
          next_part: null,
        })
      const loading = setLanguage('vi')
      await vi.advanceTimersByTimeAsync(BUSY_RETRY_MS)
      await loading
      expect(vi.mocked(fetchUiTranslations).mock.calls.map((call) => call[1])).toEqual([
        undefined,
        1,
        1,
      ])
      expect(status.value).toBe('ready')
      expect(t('올라마만', 'Only in Ollama')).toBe('Chỉ có trong Ollama')
    } finally {
      vi.useRealTimers()
    }
  })

  it('stops waiting on a batch that stays busy and moves on', async () => {
    vi.useFakeTimers()
    try {
      vi.mocked(fetchUiTranslations).mockImplementation((locale, part = 0) =>
        Promise.resolve(
          part === 0
            ? { language: locale, source: 'busy', messages: {}, next_part: 1 }
            : { language: locale, source: 'ollama', messages, next_part: null },
        ),
      )
      const loading = setLanguage('ja')
      await vi.advanceTimersByTimeAsync(BUSY_RETRY_MS * (BUSY_RETRY_LIMIT + 1))
      await loading
      expect(fetchUiTranslations).toHaveBeenCalledTimes(BUSY_RETRY_LIMIT + 2)
      expect(status.value).toBe('partial')
      expect(t('관제', 'Control')).toBe('管制')
    } finally {
      vi.useRealTimers()
    }
  })

  it('uses reviewed Vietnamese first and Ollama only for labels without one', async () => {
    vi.mocked(fetchUiTranslations).mockResolvedValue({
      language: 'vi',
      source: 'ollama',
      messages: { Settings: 'Thiết lập', 'Only in Ollama': 'Chỉ có trong Ollama' },
    })
    await setLanguage('vi')
    expect(t('설정', 'Settings', '設定', '设置')).toBe('Cài đặt')
    expect(t('올라마만', 'Only in Ollama')).toBe('Chỉ có trong Ollama')
    expect(t('없는 문구', 'Missing label')).toBe('Missing label')
    expect(t('5개', '5 items', '5 件', '5 项', '5 mục')).toBe('5 mục')
  })

  it('has a reviewed Vietnamese label for every English source label in the app', () => {
    const sources = import.meta.glob(['/src/**/*.{js,vue}', '!/src/**/__tests__/**'], {
      query: '?raw',
      import: 'default',
      eager: true,
    })
    // t('한국어', 'English', …), ['한국어', 'English', '日本語', '中文'], 키: ['English', '日本語', '中文']
    const q = String.raw`'(?:[^'\\]|\\.)*'|"(?:[^"\\]|\\.)*"`
    const arg = String.raw`\s*,\s*(?:${q}|\x60(?:[^\x60\\]|\\.)*\x60)`
    // 다섯 번째 인자로 베트남어를 직접 넘기는 호출(m[2])은 표가 필요 없다
    const call = new RegExp(String.raw`\bt\(\s*(?:${q})\s*,\s*(${q})(?:${arg}){2}(${arg})?`, 'g')
    const cjk = /[぀-ヿ一-鿿]/
    const four = new RegExp(
      String.raw`\[\s*(?:${q})\s*,\s*(${q})\s*,\s*(?:${q})\s*,\s*(?:${q})\s*,?\s*\]`,
      'g',
    )
    const three = new RegExp(
      String.raw`[\p{L}\w'"]\s*:\s*\[\s*(${q})\s*,\s*(?:${q})\s*,\s*(?:${q})\s*,?\s*\]`,
      'gu',
    )
    const unquote = (literal) =>
      literal.startsWith('"')
        ? JSON.parse(literal)
        : literal.slice(1, -1).replace(/\\(['"\\])/g, '$1')
    const missing = new Set()
    for (const [path, text] of Object.entries(sources)) {
      // api/fake는 가짜 데이터라 화면 문구 표가 아니다
      if (path.includes('/api/') || path.endsWith('viMessages.js')) continue
      for (const pattern of [call, four, three]) {
        for (const m of text.matchAll(pattern)) {
          if (pattern === call ? m[2] : !cjk.test(m[0])) continue
          const english = unquote(m[1])
          // 식별자·코드 값(COMPLETED 등)은 화면 문구가 아니다
          if (!/[a-z]/.test(english)) continue
          if (!Object.hasOwn(VI_MESSAGES, english)) missing.add(`${path}: ${english}`)
        }
      }
    }
    expect([...missing]).toEqual([])
  })
})
