// 서버 호출 공통 (AGENTS.md §8: API 호출은 src/api/ 에만).
// - 세션 쿠키(JSESSIONID)를 쓰므로 같은 주소(origin)로만 부른다. 개발은 vite, 배포는 nginx가 /api 를 백엔드로 넘긴다.
// - 변경 요청(POST·PUT·PATCH·DELETE)에는 CSRF 토큰을 X-XSRF-TOKEN 헤더로 붙인다 (docs/api/auth.md).
// - 오류는 공통 오류 형식 {status, code, message, errors, ts} 를 ApiError 로 바꿔 던진다.

const MUTATING = new Set(['POST', 'PUT', 'PATCH', 'DELETE'])
const CSRF_COOKIE = 'XSRF-TOKEN'
const DEFAULT_CSRF_HEADER = 'X-XSRF-TOKEN'

export class ApiError extends Error {
  constructor({
    status = 0,
    code = 'UNKNOWN',
    message = '요청을 처리하지 못했습니다.',
    errors = [],
  } = {}) {
    super(message)
    this.name = 'ApiError'
    this.status = status
    this.code = code
    this.errors = Array.isArray(errors) ? errors : []
  }
}

// 서버가 공통 형식으로 답하지 않았을 때(프록시 오류 등) 쓸 코드
const CODE_BY_STATUS = {
  400: 'VALIDATION_ERROR',
  401: 'UNAUTHENTICATED',
  403: 'FORBIDDEN',
  404: 'NOT_FOUND',
  405: 'METHOD_NOT_ALLOWED',
  409: 'CONFLICT',
  500: 'INTERNAL_ERROR',
}
const MESSAGE_BY_STATUS = {
  401: '로그인이 필요합니다.',
  403: '권한이 없습니다.',
  404: '찾을 수 없습니다.',
  409: '이미 처리된 요청입니다.',
}

/* ───────── 401 처리 ─────────
 * 로그인이 풀리면(401) 등록된 함수를 부른다. main.js 에서 세션 스토어 + 라우터로 연결한다. */
let unauthorizedHandler = null
export function setUnauthorizedHandler(fn) {
  unauthorizedHandler = typeof fn === 'function' ? fn : null
}

/* ───────── CSRF ───────── */
let csrf = { headerName: DEFAULT_CSRF_HEADER, token: null }

export function readCookie(name) {
  if (typeof document === 'undefined') return null
  const hit = document.cookie
    .split(';')
    .map((s) => s.trim())
    .find((s) => s.startsWith(`${name}=`))
  return hit ? decodeURIComponent(hit.slice(name.length + 1)) : null
}

// GET /api/auth/csrf → {header_name, parameter_name, token}. 쿠키 XSRF-TOKEN 도 같이 생긴다.
export async function refreshCsrf() {
  const body = await request('GET', '/api/auth/csrf', { skipAuthRedirect: true })
  csrf = {
    headerName: body?.header_name || DEFAULT_CSRF_HEADER,
    token: body?.token ?? null,
  }
  return csrf.token
}

// 로그인하면 토큰이 새로 발급되므로(쿠키) 쿠키 값을 먼저 본다.
export function currentCsrf() {
  return { headerName: csrf.headerName, token: readCookie(CSRF_COOKIE) || csrf.token }
}

export async function ensureCsrf() {
  const now = currentCsrf()
  if (now.token) return now
  await refreshCsrf()
  return currentCsrf()
}

// 테스트용: 모듈 상태 초기화
export function resetHttpState() {
  csrf = { headerName: DEFAULT_CSRF_HEADER, token: null }
  unauthorizedHandler = null
}

/* ───────── 요청 ───────── */
function buildUrl(url, query) {
  if (!query) return url
  const params = new URLSearchParams()
  for (const [k, v] of Object.entries(query)) {
    if (v === undefined || v === null || v === '') continue
    params.append(k, String(v))
  }
  const qs = params.toString()
  if (!qs) return url
  return url + (url.includes('?') ? '&' : '?') + qs
}

async function readBody(res) {
  if (res.status === 204) return null
  const type = (res.headers?.get?.('content-type') || '').toLowerCase()
  const text = await res.text()
  if (!text) return null
  if (type.includes('json') || /^[[{]/.test(text.trim())) {
    try {
      return JSON.parse(text)
    } catch {
      return text
    }
  }
  return text
}

// 서버 오류 본문 → ApiError
export function toApiError(status, body) {
  if (body && typeof body === 'object' && typeof body.code === 'string') {
    return new ApiError({
      status: Number(body.status) || status,
      code: body.code,
      message: body.message || MESSAGE_BY_STATUS[status] || `요청이 실패했습니다 (${status})`,
      errors: body.errors,
    })
  }
  return new ApiError({
    status,
    code: CODE_BY_STATUS[status] || (status >= 500 ? 'INTERNAL_ERROR' : `HTTP_${status}`),
    message: MESSAGE_BY_STATUS[status] || `요청이 실패했습니다 (${status})`,
  })
}

/**
 * 서버를 부르고 본문을 돌려준다(JSON이면 객체, 204면 null).
 * @param {string} method 'GET' | 'POST' | ...
 * @param {string} url '/api/...'
 * @param {{ json?: any, form?: FormData, query?: object, headers?: object, skipAuthRedirect?: boolean, signal?: AbortSignal }} [opts]
 *   headers: 더 붙일 헤더 (예: If-Match)
 */
export async function request(method, url, opts = {}) {
  const { json, form, query, headers, skipAuthRedirect = false, signal } = opts
  const m = String(method).toUpperCase()
  return send(m, url, { json, form, query, headers, skipAuthRedirect, signal }, true)
}

async function send(m, url, opts, retryCsrf) {
  const { json, form, query, skipAuthRedirect, signal } = opts
  const headers = { Accept: 'application/json', ...opts.headers }
  let body
  if (form !== undefined)
    body = form // Content-Type(경계값)은 브라우저가 붙인다
  else if (json !== undefined) {
    headers['Content-Type'] = 'application/json'
    body = JSON.stringify(json)
  }
  if (MUTATING.has(m)) {
    const { headerName, token } = await ensureCsrf()
    if (token) headers[headerName] = token
  }

  let res
  try {
    const init = { method: m, headers, credentials: 'same-origin', signal }
    if (body !== undefined) init.body = body
    res = await fetch(buildUrl(url, query), init)
  } catch (e) {
    if (e?.name === 'AbortError') throw e
    throw new ApiError({ status: 0, code: 'NETWORK_ERROR', message: '서버에 연결할 수 없습니다.' })
  }

  const data = await readBody(res)
  if (res.ok) return data

  const err = toApiError(res.status, data)
  // CSRF 토큰이 오래됐을 수 있다 → 한 번만 새로 받아 다시 보낸다.
  if (MUTATING.has(m) && err.status === 403 && err.code === 'FORBIDDEN' && retryCsrf) {
    csrf.token = null
    try {
      await refreshCsrf()
    } catch {
      throw err
    }
    return send(m, url, opts, false)
  }
  if (err.status === 401 && !skipAuthRedirect && unauthorizedHandler) unauthorizedHandler(err)
  throw err
}

/**
 * 파일 내려받기(GET). 성공하면 {blob, filename}, 실패하면 JSON 오류 본문을 ApiError로 던진다.
 * filename은 Content-Disposition에서 읽고, 없으면 fallbackName.
 */
export async function requestBlob(
  url,
  { fallbackName = 'download', skipAuthRedirect = false, signal } = {},
) {
  let res
  try {
    res = await fetch(url, { method: 'GET', credentials: 'same-origin', signal })
  } catch (e) {
    if (e?.name === 'AbortError') throw e
    throw new ApiError({ status: 0, code: 'NETWORK_ERROR', message: '서버에 연결할 수 없습니다.' })
  }
  if (!res.ok) {
    const err = toApiError(res.status, await readBody(res))
    if (err.status === 401 && !skipAuthRedirect && unauthorizedHandler) unauthorizedHandler(err)
    throw err
  }
  const cd = res.headers?.get?.('content-disposition') || ''
  const m = /filename\*=UTF-8''([^;]+)|filename="?([^";]+)"?/i.exec(cd)
  const filename = m ? decodeURIComponent(m[1] || m[2]) : fallbackName
  return { blob: await res.blob(), filename }
}

// 목록 응답 {items, total} 또는 배열 → 배열
export function itemsOf(body) {
  if (Array.isArray(body)) return body
  if (body && Array.isArray(body.items)) return body.items
  return []
}
