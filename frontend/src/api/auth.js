// 로그인 API (T3-6, docs/api/auth.md). API 호출은 src/api/ 에만 둔다 (AGENTS.md §8).

export class UnauthenticatedError extends Error {}

/** XSRF-TOKEN 쿠키 값. 로그인하면 서버가 새 값으로 바꾼다 */
function csrfCookie() {
  const found = document.cookie.split('; ').find((c) => c.startsWith('XSRF-TOKEN='))
  return found ? decodeURIComponent(found.slice('XSRF-TOKEN='.length)) : null
}

async function errorMessage(res) {
  try {
    const body = await res.json()
    return body.message ?? `HTTP ${res.status}`
  } catch {
    return `HTTP ${res.status}`
  }
}

/** 지금 로그인한 사용자. 로그인 안 했으면 UnauthenticatedError */
export async function fetchMe() {
  const res = await fetch('/api/auth/me')
  if (res.status === 401) throw new UnauthenticatedError()
  if (!res.ok) throw new Error(await errorMessage(res))
  return res.json()
}

/** CSRF 토큰을 받은 뒤 로그인한다. 변경 요청은 X-XSRF-TOKEN 헤더가 있어야 한다 */
export async function login(employeeNo, password) {
  const csrf = await fetch('/api/auth/csrf')
  const { token } = await csrf.json()
  const res = await fetch('/api/auth/login', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': token },
    body: JSON.stringify({ employee_no: employeeNo, password }),
  })
  if (!res.ok) throw new Error(await errorMessage(res))
  return res.json()
}

export async function logout() {
  await fetch('/api/auth/logout', {
    method: 'POST',
    headers: { 'X-XSRF-TOKEN': csrfCookie() ?? '' },
  })
}
