import { request } from './http'
import { apiMode } from './mode'

export function fetchUiTranslations(language, part) {
  if (apiMode() !== 'server') return Promise.resolve(null)
  return request('GET', `/api/ui-translations/${encodeURIComponent(language)}`, { query: { part } })
}
