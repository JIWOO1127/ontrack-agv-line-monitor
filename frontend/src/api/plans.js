// 투입 계획 (interface.md §4)
// server: POST /api/plans (multipart, 필드 이름 file) → 검증 결과, POST /api/plans/{plan_id}/releases, GET /api/plans
// fake  : CSV를 브라우저에서 같은 규칙으로 검증하고 메모리에 둔다. 기준정보 투입 계획 시트가 발행된 계획 하나로 미리 들어 있다.
import { apiMode } from './mode'
import { ApiError, itemsOf, request } from './http'
import { mapPlanCheck, mapPlanItem } from './mappers'
import { fetchMasterSheets } from './masterData'
import { hashText, validateCsvText } from './fake/planCsv'

const isServer = () => apiMode() === 'server'

/* ───────── fake 저장소 ───────── */
let fake = null // { plans: Map<planId, plan>, byHash: Map<hash, planId>, specs: string[], seedPlanId }

async function fakeStore() {
  if (fake) return fake
  const sheets = await fetchMasterSheets()
  const specs = (sheets.specs?.rows ?? []).map((r) => r.spec_code).filter(Boolean)
  const plans = new Map()
  let seedPlanId = null
  const rows = sheets.production_plan?.rows ?? []
  if (rows.length && rows[0].plan_id) {
    seedPlanId = rows[0].plan_id
    const t = Date.now()
    plans.set(seedPlanId, {
      planId: seedPlanId,
      version: 1,
      status: 'RELEASED',
      total: rows.reduce((s, r) => s + (Number(r.qty) || 0), 0),
      createdAt: t - 3600_000,
      releasedAt: t - 3500_000,
      rowCount: rows.length,
    })
  }
  fake = { plans, byHash: new Map(), specs, seedPlanId }
  return fake
}

// 테스트용
export function resetFakePlans() {
  fake = null
}

// 서버 목록 항목과 같은 모양. 진행률(released·done)은 이번 통합에서 뺀다(PM, docs/api/plans.md 1) → null
function publicPlan(p) {
  return {
    planId: p.planId,
    version: p.version,
    status: p.status,
    rowCount: p.rowCount,
    total: p.total,
    released: null,
    done: null,
    createdAt: p.createdAt,
    releasedAt: p.releasedAt,
  }
}

export async function readFileText(file) {
  if (typeof file?.text === 'function') return file.text()
  if (typeof file?.arrayBuffer === 'function')
    return new TextDecoder('utf-8').decode(await file.arrayBuffer())
  return new Promise((resolve, reject) => {
    const r = new FileReader()
    r.onload = () => resolve(String(r.result ?? ''))
    r.onerror = () => reject(r.error)
    r.readAsText(file, 'utf-8')
  })
}

async function fakeUpload(file) {
  const store = await fakeStore()
  const text = await readFileText(file)
  if (!text.replace(/^﻿/, '').trim()) {
    return {
      ok: false,
      planId: null,
      rowCount: 0,
      errors: [{ row: null, field: 'file', reason: '빈 파일입니다' }],
      duplicate: false,
    }
  }
  const hash = await hashText(text)
  const known = store.byHash.get(hash)
  if (known && store.plans.has(known)) {
    // 같은 파일을 두 번 올려도 계획은 하나 (파일 해시로 확인)
    return {
      ok: true,
      planId: known,
      rowCount: store.plans.get(known).rowCount,
      errors: [],
      duplicate: true,
    }
  }
  const res = validateCsvText(text, { specs: store.specs })
  if (!res.ok)
    return {
      ok: false,
      planId: res.planId,
      rowCount: res.rowCount,
      errors: res.errors,
      duplicate: false,
    }

  // 같은 plan_id, 다른 파일 → 409 (발행 여부와 관계없이 덮어쓰지 않음, docs/api/plans.md 2.4)
  if (store.plans.has(res.planId)) {
    throw new ApiError({
      status: 409,
      code: 'CONFLICT',
      message: `이미 같은 plan_id의 다른 파일이 있습니다 (${res.planId}). 새 plan_id로 올려 주세요`,
    })
  }
  store.plans.set(res.planId, {
    planId: res.planId,
    version: 1,
    status: 'VALIDATED',
    total: res.items.reduce((s, it) => s + it.qty, 0),
    createdAt: Date.now(),
    releasedAt: null,
    rowCount: res.rowCount,
  })
  store.byHash.set(hash, res.planId)
  return { ok: true, planId: res.planId, rowCount: res.rowCount, errors: [], duplicate: false }
}

/* ───────── 공개 함수 ───────── */

/**
 * CSV 올리기 → 검증 결과. 검증 실패도 던지지 않고 {ok:false, errors}로 돌려준다.
 * @returns {Promise<{ok:boolean, planId:string|null, rowCount:number, errors:{row:number|null, field:string, reason:string}[], duplicate:boolean}>}
 */
export async function uploadPlan(file) {
  if (!isServer()) return fakeUpload(file)
  const form = new FormData()
  form.append('file', file)
  try {
    return mapPlanCheck(await request('POST', '/api/plans', { form }))
  } catch (e) {
    if (
      e instanceof ApiError &&
      e.status === 400 &&
      (e.code === 'PLAN_INVALID' || e.code === 'VALIDATION_ERROR')
    ) {
      return mapPlanCheck({
        ok: false,
        errors: e.errors.length ? e.errors : [{ row: null, field: '', reason: e.message }],
      })
    }
    throw e
  }
}

/** 검증된 계획 발행. 이미 발행했으면 ApiError 409 CONFLICT. @returns {Promise<object|null>} PlanItem */
export async function releasePlan(planId) {
  if (isServer()) {
    const body = await request('POST', `/api/plans/${encodeURIComponent(planId)}/releases`)
    return body && typeof body === 'object' ? mapPlanItem(body) : null
  }
  const store = await fakeStore()
  const p = store.plans.get(planId)
  if (!p)
    throw new ApiError({
      status: 404,
      code: 'NOT_FOUND',
      message: `계획 ${planId}을(를) 찾을 수 없습니다.`,
    })
  if (p.status !== 'VALIDATED')
    throw new ApiError({ status: 409, code: 'CONFLICT', message: '이미 발행된 계획입니다.' })
  p.status = 'RELEASED'
  p.releasedAt = Date.now()
  return publicPlan(p)
}

/** 계획 목록과 진행률 (최근 것이 위). @returns {Promise<object[]>} PlanItem[] */
export async function fetchPlans() {
  if (isServer())
    return itemsOf(await request('GET', '/api/plans'))
      .map(mapPlanItem)
      .filter(Boolean)
  const store = await fakeStore()
  return [...store.plans.values()]
    .map((p) => publicPlan(p))
    .sort((a, b) => b.createdAt - a.createdAt)
}
