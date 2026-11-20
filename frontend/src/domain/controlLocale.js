import { computed, ref, shallowRef } from 'vue'
import { fetchUiTranslations } from '@/api/uiTranslations'
import { CATALOGS, LOCALE_TAGS, interpolate, samePlaceholders } from '@/i18n'
import { VI_MESSAGES } from './viMessages'

const key = 'ontrack.control.language'
export const CONTROL_LANGUAGES = {
  ko: '한국어',
  en: 'English',
  ja: '日本語',
  'zh-CN': '简体中文',
  vi: 'Tiếng Việt',
}
const supported = (value) => (Object.hasOwn(CONTROL_LANGUAGES, value) ? value : 'ko')

function readLanguage() {
  try {
    const saved = globalThis.localStorage?.getItem(key)
    return saved ? supported(saved) : null
  } catch {
    return null
  }
}

const language = ref(readLanguage() ?? 'ko')
// 자동 낭독도 화면 언어를 그대로 쓴다 (vi 포함, 서버가 같은 언어 음성으로 만든다)
const narrationLanguage = computed(() => language.value)
// 일본어는 낭독하지 않는다: 서버 음성 엔진(eSpeak NG ja)이 한자를 읽지 못한다 (AlertSpeechService)
const NARRATION_LANGUAGES = new Set(['ko', 'en', 'zh-CN', 'vi'])
const narrationAvailable = computed(() => NARRATION_LANGUAGES.has(language.value))
// idle | loading | ready(모든 묶음) | partial(일부 묶음만) | fallback(하나도 못 받음)
const status = ref('idle')
const messages = shallowRef({})
let loadSequence = 0

/** 서버가 다른 묶음을 번역 중(busy)이면 이만큼 기다렸다 같은 묶음을 다시 요청한다. 묶음 하나는 최대 45초 */
export const BUSY_RETRY_MS = 3000
export const BUSY_RETRY_LIMIT = 20

const wait = (ms) => new Promise((resolve) => setTimeout(resolve, ms))
const isMessages = (value) => Boolean(value) && typeof value === 'object' && !Array.isArray(value)

async function loadLanguage(locale, translate = true) {
  const sequence = ++loadSequence
  const current = () => sequence === loadSequence
  language.value = locale
  messages.value = {}
  if (locale === 'ko') {
    status.value = 'ready'
    return
  }
  if (!translate) {
    status.value = 'idle'
    return
  }

  status.value = 'loading'
  let loaded = 0
  let failed = 0
  let busy = 0
  let part = 0
  while (part != null) {
    let result
    try {
      result = await (part === 0 ? fetchUiTranslations(locale) : fetchUiTranslations(locale, part))
    } catch {
      result = null // 다음 묶음 번호를 모르므로 여기서 멈춘다
    }
    if (!current()) return
    const sameLanguage = result?.language === locale
    if (sameLanguage && result.source === 'busy' && busy < BUSY_RETRY_LIMIT) {
      busy++
      await wait(BUSY_RETRY_MS)
      if (!current()) return
      continue
    }
    busy = 0
    if (sameLanguage && result.source === 'ollama' && isMessages(result.messages)) {
      messages.value = { ...messages.value, ...result.messages }
      loaded++
    } else {
      failed++ // 실패한 묶음만 건너뛰고 다음 묶음을 받는다
    }
    const next = result?.next_part
    part = Number.isInteger(next) && next === part + 1 ? next : null
  }
  status.value = failed === 0 ? 'ready' : loaded > 0 ? 'partial' : 'fallback'
}

const KEY = /^[a-z][A-Za-z0-9_-]*(?:\.[A-Za-z0-9_-]+)+$/
const isKeyCall = (first, second) =>
  typeof first === 'string' &&
  KEY.test(first) &&
  (second === undefined || (typeof second === 'object' && second !== null))
const warned = new Set()

// 키 하나의 문구: Ollama 검증 캐시 → 선택 언어 기본 문구 → 영어 기본 문구.
// 한국어 화면은 Ollama 번역을 쓰지 않는다. Ollama 문구는 자리표시자가 영어와 같을 때만 쓴다.
function lookup(key) {
  const locale = language.value
  const base = CATALOGS[locale]?.[key]
  const english = CATALOGS.en[key]
  const cached = locale === 'ko' ? null : messages.value[key]
  if (
    typeof cached === 'string' &&
    cached.trim() &&
    samePlaceholders(cached, english ?? base ?? '')
  )
    return cached
  return base ?? english ?? null
}

// 자리표시자 값: 문자열·숫자는 그대로, {key, params}는 번역, {items, join}은 각각 번역해 잇는다
function resolveParam(value) {
  if (value && typeof value === 'object') {
    if (Array.isArray(value.items)) return value.items.map(resolveParam).join(value.join ?? '')
    if (typeof value.key === 'string') return translateKey(value.key, value.params)
  }
  return String(value)
}

function translateKey(key, params) {
  const text = lookup(key)
  if (text == null) {
    if (import.meta.env?.DEV && !warned.has(key)) {
      warned.add(key)
      console.warn(`[i18n] 번역 키 없음: ${key}`)
    }
    return key
  }
  return interpolate(text, params, resolveParam)
}

/** 기준정보 이름. 키 master.<type>.<id>.name, 없으면 원문(fallback). ID 없는 자유 입력은 원문 그대로 */
export function tm(type, id, fallback, params) {
  if (id == null || id === '') return fallback ?? ''
  const key = `master.${type}.${id}.name`
  const locale = language.value
  const cached = locale === 'ko' ? null : messages.value[key]
  if (typeof cached === 'string' && cached.trim()) return interpolate(cached, params, resolveParam)
  const text = CATALOGS[locale]?.[key] ?? (locale === 'ko' ? null : CATALOGS.en[key])
  return text == null ? (fallback ?? String(id)) : interpolate(text, params, resolveParam)
}

/**
 * 경보·원인·조치. code는 alert.note.<code> 키(형식이 여러 개면 'AGV_LAST_NODE.NODE'처럼 나눈다).
 * 한국어 화면은 서버 원문(fallback)을 그대로 보인다. 모르는 code는 원문을 보인다.
 */
export function te(code, params, fallback) {
  const key = `alert.note.${code}`
  if (language.value === 'ko' && fallback != null) return fallback
  if (code == null || lookup(key) == null) return fallback ?? String(code ?? '')
  return translateKey(key, params)
}

const KST = 'Asia/Seoul'
const tag = () => LOCALE_TAGS[language.value] ?? 'ko-KR'
const isNumber = (v) => typeof v === 'number' && Number.isFinite(v)

export const format = {
  /** 상태 코드 → 선택 언어 이름. 키가 없으면 코드 그대로 */
  status(group, code) {
    if (code == null) return '—'
    const key = `status.${group}.${code}`
    return lookup(key) == null ? String(code) : translateKey(key)
  },
  /** 날짜·시각(한국 시간). style: 'datetime' | 'time' | 'date' */
  date(value, style = 'datetime') {
    const ms =
      value instanceof Date
        ? value.getTime()
        : typeof value === 'string'
          ? Date.parse(value)
          : value
    if (!isNumber(ms)) return '—'
    const options = { timeZone: KST, hour12: false }
    if (style !== 'time')
      Object.assign(options, { year: 'numeric', month: '2-digit', day: '2-digit' })
    if (style !== 'date')
      Object.assign(options, { hour: '2-digit', minute: '2-digit', second: '2-digit' })
    return new Intl.DateTimeFormat(tag(), options).format(ms)
  },
  /** 숫자(선택 언어의 자릿수 구분) */
  number(value, options) {
    return isNumber(value) ? new Intl.NumberFormat(tag(), options).format(value) : '—'
  },
}

export function useControlLocale() {
  function setLanguage(value, { translate = true } = {}) {
    const locale = supported(value)
    try {
      globalThis.localStorage?.setItem(key, locale)
    } catch {
      // 저장소를 사용할 수 없어도 선택한 언어는 바로 적용한다.
    }
    return loadLanguage(locale, translate)
  }

  function restoreLanguage() {
    const saved = readLanguage() ?? language.value
    if (
      status.value === 'idle' ||
      status.value === 'fallback' ||
      status.value === 'partial' ||
      saved !== language.value
    )
      return loadLanguage(saved)
  }

  const retry = () => loadLanguage(language.value)
  // ko·en·ja·zh-CN·vi 기본 문구. vi를 생략하면 영어 문구를 키로 정적 베트남어 표(VI_MESSAGES)를 찾는다.
  function legacy(ko, en, ja, zhCn, vi) {
    if (language.value === 'ko') return ko
    const translated = Object.hasOwn(messages.value, en) ? messages.value[en] : null
    const usable = typeof translated === 'string' && translated.trim() && translated !== en
    if (language.value === 'vi') {
      // 검수한 정적 문구가 먼저다. Ollama 번역은 정적 문구가 없는 곳만 채운다.
      const bundled =
        vi ?? (typeof en === 'string' && Object.hasOwn(VI_MESSAGES, en) ? VI_MESSAGES[en] : null)
      if (bundled) return bundled
      return usable ? translated : (en ?? ko)
    }
    const bundled = language.value === 'ja' ? ja : language.value === 'zh-CN' ? zhCn : en
    if (usable) return translated
    return bundled ?? en ?? ko
  }

  // t(key, params): 번역 키. 예전 t(ko, en, ja, zhCn, vi) 호출도 그대로 받는다(두 번째 인자가 문자열이면 예전 방식).
  function t(first, ...rest) {
    if (isKeyCall(first, rest[0])) return translateKey(first, rest[0])
    return legacy(first, ...rest)
  }

  return {
    language,
    narrationLanguage,
    narrationAvailable,
    setLanguage,
    restoreLanguage,
    retry,
    status,
    t,
    tm,
    te,
    format,
  }
}
