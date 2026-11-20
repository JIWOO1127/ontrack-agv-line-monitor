// 번역 키 카탈로그 (T3-70, docs/api/ui-translations.md).
// - 정적 UI 문구: t('control.alerts.title', params)
// - 기준정보 이름: tm('zone', id, 원문) → 키 master.zone.<id>.name
// - 경보·원인·조치: te(code, params, 원문) → 키 alert.note.<code>
// - 상태 코드: format.status(group, code) → 키 status.<group>.<code>
// 다섯 언어의 키 집합과 자리표시자는 같아야 한다(i18n.spec.js가 검사한다).
import en from './en'
import ja from './ja'
import ko from './ko'
import vi from './vi'
import zhCn from './zh-CN'

export const CATALOGS = { ko, en, ja, 'zh-CN': zhCn, vi }

// Intl에 넘기는 언어 태그
export const LOCALE_TAGS = { ko: 'ko-KR', en: 'en-US', ja: 'ja-JP', 'zh-CN': 'zh-CN', vi: 'vi-VN' }

const PLACEHOLDER = /\{([a-z_][a-z0-9_]*)\}/g

/** 문구 안 자리표시자 이름 목록(정렬, 중복 포함) */
export function placeholders(text) {
  return [...String(text).matchAll(PLACEHOLDER)].map((m) => m[1]).sort()
}

/** 두 문구의 자리표시자가 같은가. Ollama 번역을 쓰기 전에 확인한다 */
export function samePlaceholders(a, b) {
  const x = placeholders(a)
  const y = placeholders(b)
  return x.length === y.length && x.every((name, i) => name === y[i])
}

/** {name}을 resolve(값)으로 바꾼다. 값이 없는 자리표시자는 그대로 둔다 */
export function interpolate(text, params, resolve = String) {
  if (!params) return text
  return text.replace(PLACEHOLDER, (whole, name) =>
    Object.hasOwn(params, name) && params[name] != null ? resolve(params[name]) : whole,
  )
}
