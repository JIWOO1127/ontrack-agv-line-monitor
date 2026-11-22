import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import {
  addRow,
  deleteRow,
  exportWorkbook,
  fetchVersions,
  importWorkbook,
  resetFakeMasterAdmin,
  updateRow,
} from '../masterAdmin'
import { fetchMasterSheets } from '../masterData'
import { checkRow, normalizeRow, optionsFor } from '@/domain/master/adminFields'

const NEW_AGV = {
  agv_id: 'AGV-B05',
  agv_kind: '차체',
  job: 'BF → 셀 → 검사 차체 이송',
  home_station: 'ST-WAIT-B1',
  charge_zone: 'CH-B',
  battery_low_pct: 20,
  battery_full_pct: 80,
  speed_empty_mps: 1.2,
  speed_loaded_mps: 1.0,
  max_load_kg: 2000,
  comm: 'Wi-Fi, MQTT, VDA 5050',
  note: null,
}

async function rejects(p) {
  try {
    await p
  } catch (e) {
    return e
  }
  throw new Error('실패해야 하는데 성공함')
}

describe('기준정보 관리 (fake 모드)', () => {
  beforeEach(() => {
    vi.unstubAllEnvs()
    resetFakeMasterAdmin()
  })

  it('처음 버전은 v1 (저장소 파일)', async () => {
    const v = await fetchVersions()
    expect(v).toHaveLength(1)
    expect(v[0]).toMatchObject({ version: 1, source: 'FILE' })
  })

  it('AGV 추가 → v2, 기준정보 읽기(3D)에도 보인다', async () => {
    const r = await addRow('agvs', NEW_AGV, { version: 1 })
    expect(r.version).toBe(2)
    expect(r.row).toMatchObject({ agv_id: 'AGV-B05', home_station: 'ST-WAIT-B1' })
    const sheets = await fetchMasterSheets()
    expect(sheets.agvs.rows.map((a) => a.agv_id)).toContain('AGV-B05')
    // 열 순서는 시트 머리글 그대로
    expect(Object.keys(sheets.agvs.rows.at(-1))).toEqual(sheets.agvs.columns)
    const v = await fetchVersions()
    expect(v[0]).toMatchObject({ version: 2, source: 'EDIT', summary: 'AGV AGV-B05 추가' })
  })

  it('같은 추가를 두 번 하면 두 번째는 409, 버전은 그대로', async () => {
    await addRow('agvs', NEW_AGV)
    const e = await rejects(addRow('agvs', NEW_AGV))
    expect(e).toMatchObject({ status: 409, code: 'CONFLICT' })
    expect((await fetchVersions())[0].version).toBe(2)
  })

  it('없는 스테이션·범위 밖 배터리는 400, 필드별 이유', async () => {
    const e = await rejects(
      addRow('agvs', { ...NEW_AGV, home_station: 'ST-WAIT-X', battery_low_pct: 120 }),
    )
    expect(e).toMatchObject({ status: 400, code: 'VALIDATION_ERROR' })
    expect(e.errors.map((x) => x.field)).toContain('battery_low_pct')
    const e2 = await rejects(addRow('agvs', { ...NEW_AGV, home_station: 'ST-WAIT-X' }))
    expect(e2.errors).toEqual([
      expect.objectContaining({
        field: 'home_station',
        reason: expect.stringContaining('ST-WAIT-X'),
      }),
    ])
    expect((await fetchVersions())[0].version).toBe(1) // 실패하면 아무것도 안 바뀜
  })

  it('설비 수정: 바꾼 필드만 보내면 행 전체를 돌려준다', async () => {
    const r = await updateRow('equipment', 'S2-EQ1', {
      equip_name: '파티션 장착 갠트리 (2호기)',
      endpoint: '192.168.0.41:4840',
    })
    expect(r.row).toMatchObject({
      equip_id: 'S2-EQ1',
      equip_name: '파티션 장착 갠트리 (2호기)',
      endpoint: '192.168.0.41:4840',
      zone_id: 'S2',
    })
    expect((await fetchVersions())[0].summary).toContain('equip_name, endpoint')
  })

  it('키 열은 바꿀 수 없다 (400), 없는 행은 404', async () => {
    const e = await rejects(updateRow('equipment', 'S2-EQ1', { equip_id: 'S2-EQ9' }))
    expect(e).toMatchObject({ status: 400 })
    expect(e.errors[0].field).toBe('equip_id')
    expect(await rejects(updateRow('equipment', 'NOPE', { qty: 2 }))).toMatchObject({ status: 404 })
  })

  it('없는 구역으로 바꾸면 400', async () => {
    const e = await rejects(updateRow('equipment', 'S2-EQ1', { zone_id: 'ZZ' }))
    expect(e).toMatchObject({ status: 400 })
    expect(e.errors[0].field).toBe('zone_id')
  })

  it('스테이션이 참조하는 설비 삭제는 409 (이유에 참조하는 곳)', async () => {
    const e = await rejects(deleteRow('equipment', 'BF-EQ1'))
    expect(e).toMatchObject({ status: 409 })
    expect(e.message).toContain('ST-BF-OUT')
  })

  it('참조 없는 설비·AGV 삭제', async () => {
    await addRow('agvs', NEW_AGV)
    const r = await deleteRow('agvs', 'AGV-B05')
    expect(r.version).toBe(3)
    expect((await fetchMasterSheets()).agvs.rows.map((a) => a.agv_id)).not.toContain('AGV-B05')
    expect(await rejects(deleteRow('agvs', 'AGV-B05'))).toMatchObject({ status: 404 })
  })

  it('부품 AGV를 모두 지우면 400 (최소 1대)', async () => {
    await deleteRow('agvs', 'AGV-P01')
    const e = await rejects(deleteRow('agvs', 'AGV-P02'))
    expect(e).toMatchObject({ status: 400 })
    expect(e.errors[0].reason).toContain('부품 AGV')
  })

  it('읽은 버전이 지금과 다르면(If-Match) 409', async () => {
    await addRow('agvs', NEW_AGV, { version: 1 })
    const e = await rejects(updateRow('agvs', 'AGV-B05', { job: 'x' }, { version: 1 }))
    expect(e).toMatchObject({ status: 409 })
    expect(e.message).toContain('v2')
  })

  it('Excel 올리기: xlsx만, 가짜 모드는 버전만 올린다', async () => {
    const bad = await rejects(importWorkbook(new File(['a'], 'm.csv')))
    expect(bad).toMatchObject({ status: 400 })
    expect(bad.errors[0].field).toBe('file')
    const r = await importWorkbook(new File(['a'], 'master.xlsx'))
    expect(r.version).toBe(2)
    expect((await fetchVersions())[0]).toMatchObject({ source: 'IMPORT' })
  })

  it('가짜 모드 내보내기: 지금 사본(고친 행 포함)으로 xlsx를 만든다', async () => {
    const before = await exportWorkbook()
    expect(before.filename).toBe('ontrack-master-data.xlsx')
    expect(before.blob.type).toBe(
      'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
    )
    const bytes = new Uint8Array(await before.blob.arrayBuffer())
    expect([...bytes.subarray(0, 4)]).toEqual([0x50, 0x4b, 0x03, 0x04]) // ZIP
    const text = new TextDecoder().decode(bytes)
    expect(text).toContain('name="구역" sheetId="1"')
    expect(text).toContain('AGV-B01')
  })

  it('고칠 수 없는 시트는 400', async () => {
    expect(await rejects(addRow('zones', {}))).toMatchObject({ status: 400 })
  })
})

describe('기준정보 관리 (server 모드)', () => {
  let calls
  beforeEach(() => {
    vi.stubEnv('VITE_API_MODE', 'server')
    document.cookie = 'XSRF-TOKEN=tok'
    calls = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url, init) => {
        calls.push({ url, init })
        if (url === '/api/master-data/export') {
          return new Response('xlsx', {
            status: 200,
            headers: {
              'content-type': 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
              'content-disposition': 'attachment; filename="ontrack-master-data.xlsx"',
            },
          })
        }
        if (url.endsWith('/versions'))
          return Response.json({
            items: [
              {
                version: 11,
                applied_at: '2026-11-17T10:00:00+09:00',
                applied_by: '00000001',
                source: 'EDIT',
                summary: 'a',
              },
              {
                version: 12,
                applied_at: '2026-11-17T10:15:30+09:00',
                applied_by: '00000001',
                source: 'IMPORT',
                summary: 'b',
              },
            ],
            total: 2,
          })
        if (init.method === 'DELETE')
          return Response.json(
            {
              status: 409,
              code: 'CONFLICT',
              message: 'ST-S2-N, Q-CV1 태그 3개가 S2-EQ1을 참조합니다',
              errors: [],
            },
            { status: 409 },
          )
        return Response.json(
          { version: 13, applied_at: '2026-11-17T10:20:00+09:00', row: JSON.parse(init.body) },
          { status: init.method === 'POST' ? 201 : 200 },
        )
      }),
    )
  })
  afterEach(() => {
    vi.unstubAllGlobals()
    vi.unstubAllEnvs()
    document.cookie = 'XSRF-TOKEN=; expires=Thu, 01 Jan 1970 00:00:00 GMT'
  })

  it('버전 목록: 최근 것이 위, 시각은 ms', async () => {
    const v = await fetchVersions()
    expect(v.map((x) => x.version)).toEqual([12, 11])
    expect(v[0]).toMatchObject({ source: 'IMPORT', appliedBy: '00000001' })
    expect(v[0].appliedAt).toBe(Date.parse('2026-11-17T10:15:30+09:00'))
  })

  it('추가는 POST rows + If-Match + CSRF', async () => {
    const r = await addRow('agvs', NEW_AGV, { version: 12 })
    expect(r.version).toBe(13)
    const c = calls.at(-1)
    expect(c.url).toBe('/api/master-data/agvs/rows')
    expect(c.init.method).toBe('POST')
    expect(c.init.headers['If-Match']).toBe('12')
    expect(c.init.headers['X-XSRF-TOKEN']).toBe('tok')
  })

  it('수정은 PATCH rows/{id}, 바꾼 필드만', async () => {
    await updateRow('equipment', 'S2-EQ1', { endpoint: '192.168.0.41:4840' })
    const c = calls.at(-1)
    expect(c.url).toBe('/api/master-data/equipment/rows/S2-EQ1')
    expect(c.init.method).toBe('PATCH')
    expect(JSON.parse(c.init.body)).toEqual({ endpoint: '192.168.0.41:4840' })
    expect(c.init.headers['If-Match']).toBeUndefined()
  })

  it('삭제 409는 서버 이유를 그대로', async () => {
    const e = await rejects(deleteRow('equipment', 'S2-EQ1', { version: 12 }))
    expect(e).toMatchObject({
      status: 409,
      message: 'ST-S2-N, Q-CV1 태그 3개가 S2-EQ1을 참조합니다',
    })
  })

  it('내보내기는 파일 이름을 헤더에서 읽는다', async () => {
    const { blob, filename } = await exportWorkbook()
    expect(filename).toBe('ontrack-master-data.xlsx')
    expect(await blob.text()).toBe('xlsx')
  })
})

// 서버 Excel 올리기는 두 단계다: dry_run=true로 검증 → 응답 current_version을 If-Match에 넣어 반영
// (backend MasterDataImportController: 반영은 If-Match 필수, docs/api/master-data-admin.md 3.5)
describe('Excel 올리기 (server 모드)', () => {
  let calls
  let preview
  const file = () => new File(['xlsx'], 'master-data-loop.xlsx')
  beforeEach(() => {
    vi.stubEnv('VITE_API_MODE', 'server')
    document.cookie = 'XSRF-TOKEN=tok'
    calls = []
    preview = { ok: true, errors: [], warnings: [], sheets: [], current_version: 3 }
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url, init) => {
        calls.push({ url, init })
        if (url.includes('dry_run=true')) return Response.json(preview)
        return Response.json({
          version: preview.current_version + 1,
          applied_at: '2026-11-22T16:30:00+09:00',
          changed: true,
        })
      }),
    )
  })
  afterEach(() => {
    vi.unstubAllGlobals()
    vi.unstubAllEnvs()
    document.cookie = 'XSRF-TOKEN=; expires=Thu, 01 Jan 1970 00:00:00 GMT'
  })

  it('서버 모드 업로드는 dry_run → If-Match 반영 두 번 요청한다', async () => {
    const r = await importWorkbook(file())
    expect(calls).toHaveLength(2)
    const [check, apply] = calls
    expect(check.url).toBe('/api/master-data/imports?dry_run=true')
    expect(check.init.method).toBe('POST')
    expect(check.init.headers['If-Match']).toBeUndefined()
    expect(check.init.body.get('file').name).toBe('master-data-loop.xlsx')
    expect(apply.url).toBe('/api/master-data/imports')
    expect(apply.init.method).toBe('POST')
    expect(apply.init.headers['If-Match']).toBe('3')
    expect(apply.init.headers['X-XSRF-TOKEN']).toBe('tok')
    expect(apply.init.body.get('file').name).toBe('master-data-loop.xlsx')
    expect(r.version).toBe(4)
  })

  it('dry_run에 오류가 있으면 반영 요청을 보내지 않는다', async () => {
    preview = {
      ok: false,
      errors: [
        { sheet: 'agvs', row: 2, field: 'home_station', reason: '없는 스테이션: ST-WAIT-X' },
      ],
      warnings: [],
      sheets: [],
      current_version: 3,
    }
    const e = await rejects(importWorkbook(file()))
    expect(calls).toHaveLength(1)
    // 화면(MasterSheetsTab)은 400 + errors[{sheet,row,field,reason}]를 틀린 곳 표로 보여 준다
    expect(e).toMatchObject({ status: 400, code: 'VALIDATION_ERROR' })
    expect(e.errors).toEqual(preview.errors)
  })

  it('버전 0일 때도 If-Match: 0을 보낸다', async () => {
    preview.current_version = 0
    const r = await importWorkbook(file())
    expect(calls).toHaveLength(2)
    expect(calls[1].init.headers['If-Match']).toBe('0')
    expect(r.version).toBe(1)
  })
})

describe('adminFields', () => {
  it('normalizeRow: 빈 칸은 null, 숫자 칸은 숫자', () => {
    expect(normalizeRow('agvs', { agv_id: ' AGV-1 ', battery_low_pct: '20', note: '' })).toEqual({
      agv_id: 'AGV-1',
      battery_low_pct: 20,
      note: null,
    })
  })

  it('checkRow: 필수·숫자·충전 진입 < 완료·ID 빈칸', () => {
    const errs = checkRow(
      'agvs',
      normalizeRow('agvs', { ...NEW_AGV, agv_id: 'A 1', battery_low_pct: 90, max_load_kg: 'x' }),
    )
    const fields = errs.map((e) => e.field)
    expect(fields).toContain('agv_id')
    expect(fields).toContain('battery_low_pct')
    expect(fields).toContain('max_load_kg')
    expect(checkRow('agvs', { job: 'x' }, { partial: true })).toEqual([])
  })

  it('optionsFor: 대기 스테이션은 AGV 종류로 거른다, 충전 구역만', async () => {
    resetFakeMasterAdmin()
    const sheets = await fetchMasterSheets()
    const f = { options: 'stationsOfKind' }
    const part = optionsFor(f, sheets, { agv_kind: '부품' }).map((o) => o.value)
    expect(part).toContain('ST-WAIT-P1')
    expect(part).not.toContain('ST-WAIT-B1')
    expect(optionsFor({ options: 'chargeZones' }, sheets).map((o) => o.value)).toEqual([
      'CH-A',
      'CH-B',
    ])
  })
})
