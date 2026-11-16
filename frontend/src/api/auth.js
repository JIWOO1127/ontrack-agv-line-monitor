// 로그인·내 정보·로그아웃 (docs/api/auth.md)
// server: POST /api/auth/login {employee_no, password} → {employee_no, name, role}, GET /api/auth/me, POST /api/auth/logout
// fake  : 서버 없이 시연·개발용. 8자리 숫자 사번이면 통과, 비밀번호가 'admin'이면 ADMIN, 아니면 OPERATOR.
import { apiMode } from './mode'
import { ApiError, refreshCsrf, request } from './http'
import { mapSession } from './mappers'

export const EMPLOYEE_NO_RE = /^\d{8}$/

// 로그인 화면에 보여 줄 안내 (가짜 모드에서만)
export const FAKE_LOGIN_HINT =
  '가짜 데이터 모드: 8자리 숫자 사번이면 들어갑니다. 비밀번호를 admin 으로 넣으면 관리자, 그 밖은 관제 요원입니다.'

/* ───────── fake ───────── */
const FAKE_KEY = 'ontrack.fakeSession'
let fakeUser = null

function readFakeStore() {
  try {
    const raw = sessionStorage.getItem(FAKE_KEY)
    return raw ? JSON.parse(raw) : null
  } catch {
    return null
  }
}
function writeFakeStore(user) {
  try {
    if (user) sessionStorage.setItem(FAKE_KEY, JSON.stringify(user))
    else sessionStorage.removeItem(FAKE_KEY)
  } catch {
    // 저장소를 못 쓰면(사생활 보호 창 등) 메모리에만 둔다
  }
}

// 가짜 모드에서 지금 로그인한 사람 (권고 확인자 기록 등에 씀)
export function fakeCurrentUser() {
  if (!fakeUser) fakeUser = readFakeStore()
  return fakeUser
}

function fakeLogin(employeeNo, password) {
  const no = String(employeeNo ?? '').trim()
  if (!EMPLOYEE_NO_RE.test(no)) {
    throw new ApiError({
      status: 400,
      code: 'VALIDATION_ERROR',
      message: '요청 값이 올바르지 않습니다.',
      errors: [{ field: 'employee_no', reason: '사번은 8자리 숫자여야 합니다.' }],
    })
  }
  if (!password) {
    throw new ApiError({
      status: 401,
      code: 'INVALID_CREDENTIALS',
      message: '사번 또는 비밀번호가 맞지 않습니다.',
    })
  }
  const isAdmin = password === 'admin'
  fakeUser = {
    employeeNo: no,
    name: isAdmin ? '관리자' : `관제 요원 ${no.slice(-4)}`,
    role: isAdmin ? 'ADMIN' : 'OPERATOR',
  }
  writeFakeStore(fakeUser)
  return { ...fakeUser }
}

/* ───────── 공개 함수 ───────── */

/** @returns {Promise<{employeeNo:string, name:string, role:'OPERATOR'|'ADMIN'}>} */
export async function login(employeeNo, password) {
  if (apiMode() !== 'server') return fakeLogin(employeeNo, password)
  await refreshCsrf() // 로그인도 CSRF 토큰이 필요하다
  const body = await request('POST', '/api/auth/login', {
    json: { employee_no: String(employeeNo ?? '').trim(), password: password ?? '' },
    skipAuthRedirect: true, // 로그인 실패 401은 화면이 직접 보여 준다
  })
  return mapSession(body)
}

/** 로그인 안 했으면 null. @returns {Promise<object|null>} */
export async function me() {
  if (apiMode() !== 'server') {
    const u = fakeCurrentUser()
    return u ? { ...u } : null
  }
  try {
    return mapSession(await request('GET', '/api/auth/me', { skipAuthRedirect: true }))
  } catch (e) {
    if (e instanceof ApiError && e.status === 401) return null
    throw e
  }
}

export async function logout() {
  if (apiMode() !== 'server') {
    fakeUser = null
    writeFakeStore(null)
    return
  }
  await request('POST', '/api/auth/logout', { skipAuthRedirect: true })
}
