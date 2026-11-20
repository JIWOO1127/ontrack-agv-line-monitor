import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { CATALOGS, interpolate, placeholders } from '..'
import { format, te, tm, useControlLocale } from '@/domain/controlLocale'
import { parseAlertNote } from '@/components/control/displayText'
import { NOTES } from '@/components/control/__tests__/alertNoteSamples'
import { fetchUiTranslations } from '@/api/uiTranslations'

vi.mock('@/api/uiTranslations', () => ({ fetchUiTranslations: vi.fn() }))

const { language, setLanguage, t } = useControlLocale()
const LANGUAGES = Object.keys(CATALOGS)
const HANGUL = /[가-힣]/

beforeEach(() => {
  vi.mocked(fetchUiTranslations).mockReset()
})
afterEach(() => setLanguage('ko', { translate: false }))

describe('base catalogs', () => {
  it('has the same keys in all five languages', () => {
    const keys = Object.keys(CATALOGS.ko).sort()
    expect(LANGUAGES).toEqual(['ko', 'en', 'ja', 'zh-CN', 'vi'])
    for (const locale of LANGUAGES) expect(Object.keys(CATALOGS[locale]).sort()).toEqual(keys)
  })

  it('keeps the same placeholders and no empty values in every language', () => {
    for (const [key, text] of Object.entries(CATALOGS.ko)) {
      for (const locale of LANGUAGES) {
        const translated = CATALOGS[locale][key]
        expect(translated.trim(), `${locale} ${key}`).not.toBe('')
        expect(placeholders(translated), `${locale} ${key}`).toEqual(placeholders(text))
      }
    }
  })

  it('does not leave Korean in other languages', () => {
    for (const locale of ['en', 'ja', 'zh-CN', 'vi'])
      for (const [key, text] of Object.entries(CATALOGS[locale]))
        expect(text, `${locale} ${key}`).not.toMatch(HANGUL)
  })
})

describe('t, tm, te, format', () => {
  it('replaces parameters and resolves nested keys', async () => {
    await setLanguage('ja', { translate: false })
    expect(t('alert.part.remainingNodes', { count: 3 })).toBe(' · 残りノード 3')
    expect(t('alert.part.remainingNodes', { count: { key: 'alert.word.unknown' } })).toBe(
      ' · 残りノード 不明',
    )
    expect(interpolate('{a} {b}', { a: 1 })).toBe('1 {b}')
  })

  it('still accepts the old t(ko, en, ja, zh, vi) calls', async () => {
    await setLanguage('vi', { translate: false })
    expect(t('설정', 'Settings', '設定', '设置')).toBe('Cài đặt')
    expect(t('5개', '5 items', '5 件', '5 项', '5 mục')).toBe('5 mục')
  })

  it('falls back to English, then to the key, for an unknown key', async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {})
    await setLanguage('vi', { translate: false })
    expect(t('control.not.there')).toBe('control.not.there')
    expect(warn).toHaveBeenCalledWith(expect.stringContaining('control.not.there'))
    warn.mockRestore()
  })

  it('formats status codes in each language and keeps unknown codes', async () => {
    const expected = {
      ko: '진행 불가',
      en: 'Blocked',
      ja: '進行不可',
      'zh-CN': '无法进行',
      vi: 'Bị chặn',
    }
    for (const [locale, text] of Object.entries(expected)) {
      await setLanguage(locale, { translate: false })
      expect(format.status('task', 'BLOCKED')).toBe(text)
      expect(format.status('task', 'NEW_STATUS')).toBe('NEW_STATUS')
    }
  })

  it('formats dates in Korea time and numbers by language', async () => {
    const ms = Date.parse('2026-11-19T01:02:03Z')
    await setLanguage('en', { translate: false })
    expect(format.date(ms, 'time')).toBe('10:02:03')
    expect(format.number(12345.5)).toBe('12,345.5')
    await setLanguage('vi', { translate: false })
    expect(format.number(12345.5)).toBe('12.345,5')
    expect(format.date(null)).toBe('—')
  })

  it('translates master data names by ID and shows the original otherwise', async () => {
    vi.mocked(fetchUiTranslations).mockResolvedValue({
      language: 'ja',
      source: 'ollama',
      messages: { 'master.zone.S2.name': 'セル S2' },
    })
    await setLanguage('ja')
    expect(tm('zone', 'S2', '셀 S2')).toBe('セル S2')
    expect(tm('zone', 'S9', '셀 S9')).toBe('셀 S9')
    expect(tm('zone', null, '메모')).toBe('메모')
    await setLanguage('ko', { translate: false })
    expect(tm('zone', 'S2', '셀 S2')).toBe('셀 S2')
  })

  it('renders alert notes from code and params and keeps unknown codes as the original', async () => {
    await setLanguage('zh-CN', { translate: false })
    expect(te('CELL_FULL', { body_no: 'PV5-1', cell_id: 'S2', seconds: 41, faults: '' })).toBe(
      'BF最前方 PV5-1 的目标工位 S2 作业中，剩余41秒',
    )
    expect(te('SOMETHING_NEW', {}, '원문')).toBe('원문')
    await setLanguage('ko', { translate: false })
    expect(te('CELL_FULL', {}, '서버 원문')).toBe('서버 원문')
  })

  it('reproduces every server message from its Korean template', async () => {
    for (const [code, text] of NOTES) {
      const parsed = parseAlertNote(text, code)
      expect(parsed).not.toBeNull()
      expect(te(parsed.code, parsed.params)).toBe(text)
    }
  })
})

describe('Ollama cache', () => {
  it('merges validated Ollama text over the base catalog', async () => {
    vi.mocked(fetchUiTranslations).mockResolvedValue({
      language: 'vi',
      source: 'ollama',
      messages: { 'status.task.BLOCKED': 'Không thể tiếp tục' },
    })
    await setLanguage('vi')
    expect(format.status('task', 'BLOCKED')).toBe('Không thể tiếp tục')
    expect(format.status('task', 'FAILED')).toBe('Thất bại')
  })

  it('ignores Ollama text that lost a placeholder', async () => {
    vi.mocked(fetchUiTranslations).mockResolvedValue({
      language: 'en',
      source: 'ollama',
      messages: { 'alert.part.remainingNodes': ' · nodes left' },
    })
    await setLanguage('en')
    expect(t('alert.part.remainingNodes', { count: 2 })).toBe(' · remaining nodes 2')
  })

  it.each(LANGUAGES)('keeps %s on its base catalog when Ollama fails', async (locale) => {
    vi.mocked(fetchUiTranslations).mockImplementation(() => Promise.reject(new Error('timeout')))
    await setLanguage(locale)
    expect(language.value).toBe(locale)
    expect(format.status('alert.level', 'CRITICAL')).toBe(
      CATALOGS[locale]['status.alert.level.CRITICAL'],
    )
  })
})
