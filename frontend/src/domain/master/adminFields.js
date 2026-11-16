// 관리 화면(/admin)에서 행 단위로 고치는 시트의 폼 정의와 간단한 값 검사. vue 없이 쓰는 순수 모듈.
// 명세: docs/api/master-data-admin.md 3장 (이번에 여는 시트: agvs, equipment)
// 참조·중복 같은 전체 검사는 서버(가짜 모드는 validateMaster)가 한다. 여기서는 폼에서 바로 알 수 있는 것만 본다.

// 시트 → 키 열, 화면 이름
export const EDITABLE_SHEETS = {
  agvs: { key: 'agv_id', label: 'AGV' },
  equipment: { key: 'equip_id', label: '설비' },
}

export const AGV_KINDS = ['차체', '부품']

/*
 * 필드 정의
 *  type: text | number | select | textarea
 *  options: 선택 목록 출처 (optionsFor 참고) 또는 값 배열
 *  suggest: 직접 써도 되고 기존 값을 고를 수도 있는 목록 출처
 *  list: 표에 보일 열인지
 */
export const FIELDS = {
  agvs: [
    { key: 'agv_id', label: 'AGV ID', type: 'text', required: true, list: true },
    {
      key: 'agv_kind',
      label: '종류',
      type: 'select',
      options: AGV_KINDS,
      required: true,
      list: true,
    },
    { key: 'job', label: '하는 일', type: 'text', list: true },
    {
      key: 'home_station',
      label: '대기 스테이션',
      type: 'select',
      options: 'stationsOfKind',
      required: true,
      list: true,
    },
    {
      key: 'charge_zone',
      label: '충전 구역',
      type: 'select',
      options: 'chargeZones',
      required: true,
      list: true,
    },
    {
      key: 'battery_low_pct',
      label: '충전 진입 (%)',
      type: 'number',
      min: 0,
      max: 100,
      required: true,
      list: true,
    },
    {
      key: 'battery_full_pct',
      label: '충전 완료 (%)',
      type: 'number',
      min: 0,
      max: 100,
      required: true,
      list: true,
    },
    { key: 'speed_empty_mps', label: '빈 차 속도 (m/s)', type: 'number', positive: true },
    { key: 'speed_loaded_mps', label: '적재 속도 (m/s)', type: 'number', positive: true },
    { key: 'max_load_kg', label: '최대 적재 (kg)', type: 'number', min: 0 },
    { key: 'comm', label: '통신', type: 'text' },
    { key: 'note', label: '메모', type: 'textarea' },
  ],
  equipment: [
    { key: 'equip_id', label: '설비 ID', type: 'text', required: true, list: true },
    { key: 'equip_name', label: '설비 이름', type: 'text', required: true, list: true },
    {
      key: 'equip_type',
      label: '종류',
      type: 'text',
      suggest: 'equipTypes',
      required: true,
      list: true,
    },
    { key: 'zone_id', label: '구역', type: 'select', options: 'zones', required: true, list: true },
    { key: 'qty', label: '수량', type: 'number', min: 1, int: true, list: true },
    { key: 'task', label: '하는 일', type: 'text' },
    { key: 'material', label: '자재', type: 'text' },
    { key: 'data_source', label: '데이터 출처', type: 'text', list: true },
    { key: 'signals', label: '신호', type: 'text' },
    { key: 'protocol', label: '프로토콜', type: 'text' },
    { key: 'endpoint', label: '접속 주소', type: 'text', list: true },
    { key: 'das', label: '수집', type: 'text' },
    { key: 'basis', label: '근거', type: 'text' },
    { key: 'tbd', label: '미정 사항', type: 'textarea' },
  ],
}

export function fieldsOf(sheet) {
  return FIELDS[sheet] ?? []
}

export function keyOf(sheet) {
  return EDITABLE_SHEETS[sheet]?.key ?? null
}

const str = (v) => (v == null ? '' : String(v).trim())

/**
 * 선택 목록. sheets = fetchMasterSheets() 결과, row = 지금 폼 값(종류에 따라 스테이션을 거른다)
 * @returns {{value:string, label:string}[]}
 */
export function optionsFor(field, sheets, row = {}) {
  const rows = (k) => sheets?.[k]?.rows ?? []
  const src = field.options ?? field.suggest
  if (Array.isArray(src)) return src.map((v) => ({ value: v, label: v }))
  if (src === 'zones')
    return rows('zones').map((z) => ({
      value: z.zone_id,
      label: `${z.zone_id} ${z.zone_name ?? ''}`.trim(),
    }))
  if (src === 'chargeZones')
    return rows('zones')
      .filter((z) => str(z.zone_type) === '충전')
      .map((z) => ({ value: z.zone_id, label: `${z.zone_id} ${z.zone_name ?? ''}`.trim() }))
  if (src === 'stationsOfKind') {
    const kind = str(row.agv_kind)
    return rows('stations')
      .filter((s) => !kind || str(s.agv_kind) === kind)
      .map((s) => ({
        value: s.station_id,
        label: `${s.station_id} ${s.station_name ?? ''}`.trim(),
      }))
  }
  if (src === 'equipTypes') {
    const seen = [
      ...new Set(
        rows('equipment')
          .map((e) => str(e.equip_type))
          .filter(Boolean),
      ),
    ]
    return seen.sort().map((v) => ({ value: v, label: v }))
  }
  return []
}

// 폼 입력값 → 시트 행 값 (빈 칸은 null, 숫자 칸은 숫자)
export function normalizeRow(sheet, input) {
  const out = {}
  for (const f of fieldsOf(sheet)) {
    if (!(f.key in input)) continue
    const v = input[f.key]
    if (v === '' || v === undefined || v === null) out[f.key] = null
    else if (f.type === 'number') out[f.key] = typeof v === 'number' ? v : Number(String(v).trim())
    else out[f.key] = typeof v === 'string' ? v.trim() : v
    if (f.type !== 'number' && out[f.key] === '') out[f.key] = null
  }
  return out
}

/**
 * 폼에서 바로 알 수 있는 오류 (필수, 숫자, 범위, 충전 진입 < 완료)
 * @param {string} sheet
 * @param {object} row normalizeRow 결과
 * @param {{partial?: boolean}} [opts] partial = 수정(보낸 필드만 검사)
 * @returns {{field:string, reason:string}[]}
 */
export function checkRow(sheet, row, { partial = false } = {}) {
  const errors = []
  const add = (field, reason) => errors.push({ field, reason })
  for (const f of fieldsOf(sheet)) {
    const present = f.key in row
    if (partial && !present) continue
    const v = row[f.key]
    if (v === null || v === undefined || v === '') {
      if (f.required) add(f.key, '값을 넣어야 합니다')
      continue
    }
    if (f.type === 'number') {
      if (typeof v !== 'number' || !Number.isFinite(v)) {
        add(f.key, '숫자여야 합니다')
        continue
      }
      if (f.int && !Number.isInteger(v)) add(f.key, '정수여야 합니다')
      if (f.min !== undefined && f.max !== undefined && (v < f.min || v > f.max))
        add(f.key, `${f.min}~${f.max} 사이여야 합니다`)
      else if (f.min !== undefined && v < f.min) add(f.key, `${f.min} 이상이어야 합니다`)
      if (f.positive && !(v > 0)) add(f.key, '0보다 커야 합니다')
    } else if (Array.isArray(f.options) && !f.options.includes(v)) {
      add(f.key, `${f.options.join(' / ')} 중 하나여야 합니다`)
    }
  }
  const key = keyOf(sheet)
  if (key && typeof row[key] === 'string' && /\s/.test(row[key]))
    add(key, 'ID에 빈칸을 넣을 수 없습니다')
  if (sheet === 'agvs') {
    const lo = row.battery_low_pct
    const hi = row.battery_full_pct
    if (typeof lo === 'number' && typeof hi === 'number' && !(lo < hi))
      add('battery_low_pct', '충전 진입은 충전 완료보다 작아야 합니다')
  }
  return errors
}
