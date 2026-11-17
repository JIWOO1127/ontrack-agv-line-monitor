// 관제 요원 계정 관리 (docs/api/auth.md, ADMIN만)
// server: GET /api/users?page=&size= → {items, total}, POST /api/users {employee_no, name, password}, PATCH /api/users/{employee_no} {active}
// fake  : 메모리 목록. 서버와 같은 규칙으로 검사한다(8자리 사번, 이름 50자, 비밀번호 영문+숫자).
import { apiMode } from './mode'
import { ApiError, itemsOf, request } from './http'
import { mapUser } from './mappers'
import { EMPLOYEE_NO_RE } from './auth'

const isServer = () => apiMode() === 'server'
export const PAGE_SIZE = 20

/* ───────── 검사 (서버 CreateUserRequest와 같은 규칙) ───────── */
const PASSWORD_RE = /^(?=.*[A-Za-z])(?=.*\d).+$/
const PASSWORD_MAX_BYTES = 72

/** @returns {{field:string, reason:string}[]} */
export function checkNewUser({ employeeNo, name, password }) {
  const errors = []
  const no = String(employeeNo ?? '').trim()
  const nm = String(name ?? '').trim()
  const pw = String(password ?? '')
  if (!no) errors.push({ field: 'employee_no', reason: '사번을 입력하세요.' })
  else if (!EMPLOYEE_NO_RE.test(no))
    errors.push({ field: 'employee_no', reason: '사번은 8자리 숫자여야 합니다.' })
  if (!nm) errors.push({ field: 'name', reason: '이름을 입력하세요.' })
  else if (nm.length > 50) errors.push({ field: 'name', reason: '이름은 50자 이하여야 합니다.' })
  if (!pw.trim()) errors.push({ field: 'password', reason: '비밀번호를 입력하세요.' })
  else if (!PASSWORD_RE.test(pw))
    errors.push({
      field: 'password',
      reason: '비밀번호는 영문과 숫자를 각각 하나 이상 포함해야 합니다.',
    })
  else if (new TextEncoder().encode(pw).length > PASSWORD_MAX_BYTES)
    errors.push({ field: 'password', reason: '비밀번호가 너무 깁니다.' })
  return errors
}

/* ───────── fake ───────── */
let fakeUsers = null

function seed() {
  const t = Date.now()
  return [
    {
      employeeNo: '20261101',
      name: '관제 요원 1',
      active: true,
      createdAt: t - 86400_000 * 3,
      lastLoginAt: t - 3600_000,
    },
    {
      employeeNo: '20261102',
      name: '관제 요원 2',
      active: true,
      createdAt: t - 86400_000 * 2,
      lastLoginAt: null,
    },
    {
      employeeNo: '20261103',
      name: '관제 요원 3',
      active: false,
      createdAt: t - 86400_000,
      lastLoginAt: null,
    },
  ]
}
function store() {
  if (!fakeUsers) fakeUsers = seed()
  return fakeUsers
}

// 테스트용
export function resetFakeUsers() {
  fakeUsers = null
}

/* ───────── 공개 함수 ───────── */

/** @returns {Promise<{items: object[], total: number}>} 사번 오름차순 */
export async function fetchUsers({ page = 0, size = PAGE_SIZE } = {}) {
  if (isServer()) {
    const body = await request('GET', '/api/users', { query: { page, size } })
    const items = itemsOf(body).map(mapUser).filter(Boolean)
    return { items, total: Number(body?.total ?? items.length) }
  }
  const all = [...store()].sort((a, b) => a.employeeNo.localeCompare(b.employeeNo))
  return {
    items: all.slice(page * size, page * size + size).map((u) => ({ ...u })),
    total: all.length,
  }
}

/** 관제 요원 발급. 400(errors), 409 USER_ALREADY_EXISTS */
export async function createUser({ employeeNo, name, password }) {
  if (isServer()) {
    const body = await request('POST', '/api/users', {
      json: {
        employee_no: String(employeeNo ?? '').trim(),
        name: String(name ?? '').trim(),
        password,
      },
    })
    return mapUser(body)
  }
  const errors = checkNewUser({ employeeNo, name, password })
  if (errors.length)
    throw new ApiError({
      status: 400,
      code: 'VALIDATION_ERROR',
      message: '요청 값이 올바르지 않습니다.',
      errors,
    })
  const no = String(employeeNo).trim()
  if (store().some((u) => u.employeeNo === no))
    throw new ApiError({
      status: 409,
      code: 'USER_ALREADY_EXISTS',
      message: '이미 있는 사번입니다.',
    })
  const u = {
    employeeNo: no,
    name: String(name).trim(),
    active: true,
    createdAt: Date.now(),
    lastLoginAt: null,
  }
  store().push(u)
  return { ...u }
}

/** 사용/중지. 중지하면 그 사람의 로그인 세션이 모두 끊긴다(서버). */
export async function setUserActive(employeeNo, active) {
  if (isServer())
    return mapUser(
      await request('PATCH', `/api/users/${encodeURIComponent(employeeNo)}`, {
        json: { active: !!active },
      }),
    )
  const u = store().find((x) => x.employeeNo === String(employeeNo))
  if (!u) throw new ApiError({ status: 404, code: 'USER_NOT_FOUND', message: '없는 사번입니다.' })
  u.active = !!active
  return { ...u }
}
