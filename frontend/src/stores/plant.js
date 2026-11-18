// 관제 스토어: 기준정보로 만든 배치(layout) + 실시간 값(AGV·설비·구역·차량·task·경보) + 선택.
// - API는 src/api/의 함수만 부른다 (AGENTS.md §8).
// - 실시간 메시지는 바로 화면에 넣지 않고 버퍼에 모았다가 200ms마다 한 번 반영한다 (화면 갱신 제한, AGENTS.md §8).
//   같은 대상(kind + id)의 값이 여러 번 오면 마지막 값만 남는다.
// - 배치(layout)는 바뀌지 않는 값이라 markRaw로 둔다 (깊은 반응형을 만들지 않음).

import { defineStore } from 'pinia'
import { computed, markRaw, ref, shallowRef } from 'vue'
import { fetchMasterSheets, OPTIONAL_SHEETS } from '@/api/masterData'
import {
  fetchAgvs,
  fetchEquipments,
  fetchZones,
  fetchVehicles,
  fetchTasks,
  fetchRecommendations,
  fetchKitStocks,
  ackRecommendation,
} from '@/api/plant'
import { connectRealtime } from '@/api/realtime'
import { buildLayout } from '@/domain/master/adapter'
import { validateMaster } from '@/domain/master/validate'
import { withAgvPosition, withEquipmentZone, withRouteSteps } from '@/domain/plantItems'

// 화면 갱신 주기 (ms)
export const FLUSH_MS = 200

// kind → 상태 이름, 객체에서 id를 꺼내는 함수
export const KINDS = {
  agv: { key: 'agvs', id: (o) => o.agvId },
  equipment: { key: 'equipments', id: (o) => o.equipId },
  zone: { key: 'zones', id: (o) => o.zoneId },
  vehicle: { key: 'vehicles', id: (o) => o.bodyNo },
  task: { key: 'tasks', id: (o) => o.taskId },
  alert: { key: 'alerts', id: (o) => o.id },
  kitStock: { key: 'kitStocks', id: (o) => `${o.zoneId}|${o.kitCode ?? ''}` }, // 셀·키트마다 하나
}

export const RECOMMENDATION_KINDS = ['LINE_STOP_RISK', 'INSPECTION_IDLE']
const SELECT_KINDS = ['agv', 'equipment', 'zone', 'vehicle', 'charger']
const LEVEL_RANK = { CRITICAL: 0, WARNING: 1, INFO: 2 }
const STATE_RANK = { OPEN: 0, ACKED: 1, CLEARED: 2 }

// 경보 정렬: 미확인(OPEN) 위 → 단계(CRITICAL 위) → 최근 바뀐 것 위
export function compareAlerts(a, b) {
  return (
    (STATE_RANK[a.state] ?? 3) - (STATE_RANK[b.state] ?? 3) ||
    (LEVEL_RANK[a.level] ?? 3) - (LEVEL_RANK[b.level] ?? 3) ||
    (b.updatedAt ?? b.openedAt ?? 0) - (a.updatedAt ?? a.openedAt ?? 0)
  )
}

const idOf = (kind, item) => {
  const k = KINDS[kind]
  if (!k || !item || typeof item !== 'object') return null
  const id = k.id(item)
  return id == null || id === '' ? null : String(id)
}

export const usePlantStore = defineStore('plant', () => {
  // ---------------- 상태 ----------------
  const layout = shallowRef(null) // buildLayout 결과 (markRaw)
  const masterError = ref(null) // { message, errors: [{sheet,row,field,message}] } | null
  const masterWarnings = ref([])
  const agvs = ref({})
  const equipments = ref({})
  const zones = ref({})
  const vehicles = ref({})
  const tasks = ref({})
  const alerts = ref({})
  const kitStocks = ref({}) // 셀 키트 재고 { 'S4|KIT-S2': KitStock } (서버 미구현이면 비어 있음)
  const realtimeStatus = ref('closed') // 'connecting' | 'open' | 'closed' | 'fake'
  const selected = ref(null) // { kind, id } | null
  const loading = ref(false)
  // 카메라 명령 (계약 밖): 3D 씬이 seq가 바뀌면 실행. name = 'overview' | 'top' | 'follow'
  const cameraCommand = ref({ seq: 0, name: null })

  const maps = { agvs, equipments, zones, vehicles, tasks, alerts, kitStocks }

  // ---------------- 게터 ----------------
  // 해제(CLEARED)되지 않은 경보. 미확인 위
  const openAlerts = computed(() =>
    Object.values(alerts.value)
      .filter((a) => a.state !== 'CLEARED')
      .sort(compareAlerts),
  )
  // 정지 권고 2종 (해제된 것도 포함: 카드에 '해제' 단계를 보여 줌). 미확인 위, 해제는 아래
  const recommendations = computed(() =>
    Object.values(alerts.value)
      .filter((a) => RECOMMENDATION_KINDS.includes(a.kind))
      .sort(compareAlerts),
  )

  // ---------------- 버퍼 (반응형 아님) ----------------
  let pending = new Map() // `${kind}\u0001${id}` → { kind, id, item }
  let timer = null
  let disconnect = null
  let runToken = 0 // start/stop이 겹칠 때 늦게 끝난 start를 버리기 위한 번호

  // 서버 값을 기준정보로 채운다: 차량은 라우팅 12단계 틀, 위치 없는 AGV는 앞의 값·홈 스테이션, 설비 구역
  function complete(kind, item, prev) {
    if (kind === 'vehicle') return withRouteSteps(item, layout.value)
    if (kind === 'agv') return withAgvPosition(item, layout.value, prev)
    if (kind === 'equipment') return withEquipmentZone(item, layout.value)
    // 늦게 온 옛 task(revision이 더 작음)는 새 값을 덮지 않는다 (docs/api/tracking.md revision)
    if (
      kind === 'task' &&
      prev?.revision != null &&
      item?.revision != null &&
      item.revision < prev.revision
    )
      return prev
    return item
  }

  function put(kind, id, item) {
    const m = maps[KINDS[kind].key]
    m.value[id] = complete(kind, item, m.value[id])
  }

  // 받은 실시간 값 하나. 바로 반영하지 않고 버퍼에 넣는다
  function applyMessage(kind, item) {
    const id = idOf(kind, item)
    if (id == null) return false
    pending.set(`${kind}\u0001${id}`, { kind, id, item })
    if (!timer) timer = setTimeout(flush, FLUSH_MS)
    return true
  }

  // 버퍼에 모인 값을 한 번에 반영
  function flush() {
    if (timer) clearTimeout(timer)
    timer = null
    if (!pending.size) return
    const batch = pending
    pending = new Map()
    for (const { kind, id, item } of batch.values()) put(kind, id, item)
  }

  function fillList(kind, list) {
    if (!Array.isArray(list)) return
    const key = KINDS[kind].key
    const next = {}
    for (const item of list) {
      const id = idOf(kind, item)
      if (id != null) next[id] = complete(kind, item, maps[key].value[id])
    }
    maps[key].value = next
  }

  // 기준정보 → 배치. 틀리면 layout = null, masterError에 이유
  async function loadMaster() {
    let sheets
    try {
      sheets = await fetchMasterSheets()
    } catch (e) {
      return {
        layout: null,
        error: { message: `기준정보를 받지 못했습니다: ${e?.message || e}`, errors: [] },
        warnings: [],
      }
    }
    // 화면 표시용: 없어도 되는 시트·열 순서는 경고만 (서버가 올릴 때 이미 검사함)
    const v = validateMaster(sheets, { optional: OPTIONAL_SHEETS, strict: false })
    if (v.errors.length) {
      return {
        layout: null,
        error: { message: `기준정보에 틀린 곳이 ${v.errors.length}개 있습니다`, errors: v.errors },
        warnings: v.warnings,
      }
    }
    try {
      return { layout: markRaw(buildLayout(sheets)), error: null, warnings: v.warnings }
    } catch (e) {
      return {
        layout: null,
        error: { message: `화면 배치를 만들지 못했습니다: ${e?.message || e}`, errors: [] },
        warnings: v.warnings,
      }
    }
  }

  // ---------------- 액션 ----------------
  // REST 목록으로 처음 값(또는 다시 연결 뒤 전체 값)을 채운다. 그사이 stop()되면 false
  async function loadLists(token) {
    const [a, e, z, v, t, r, k] = await Promise.allSettled([
      fetchAgvs(),
      fetchEquipments(),
      fetchZones(),
      fetchVehicles(),
      fetchTasks(),
      fetchRecommendations(),
      fetchKitStocks(),
    ])
    if (token !== runToken) return false
    const val = (s) => (s.status === 'fulfilled' ? s.value : null)
    fillList('agv', val(a))
    fillList('equipment', val(e))
    fillList('zone', val(z))
    fillList('vehicle', val(v))
    fillList('task', val(t))
    fillList('alert', val(r))
    fillList('kitStock', val(k))
    return true
  }

  // 기준정보 → REST 처음 값 → 실시간 연결. 이미 시작했으면 아무것도 하지 않는다
  async function start() {
    if (loading.value || disconnect) return
    const token = ++runToken
    loading.value = true
    try {
      const m = await loadMaster()
      if (token !== runToken) return
      layout.value = m.layout
      masterError.value = m.error
      masterWarnings.value = m.warnings

      if (!(await loadLists(token))) return

      realtimeStatus.value = 'connecting'
      let opened = false
      disconnect = connectRealtime({
        onMessage: (kind, item) => applyMessage(kind, item),
        onStatus: (s) => {
          realtimeStatus.value = s
          // 다시 연결되면 끊긴 동안 놓친 값을 REST로 다시 받는다 (docs/api/tracking.md)
          if (s === 'open') {
            if (opened) loadLists(runToken)
            opened = true
          }
        },
      })
    } finally {
      if (token === runToken) loading.value = false
    }
  }

  // 실시간 연결을 끊고 버퍼를 버린다 (화면을 떠날 때)
  function stop() {
    runToken++
    loading.value = false
    if (disconnect) {
      try {
        disconnect()
      } catch {
        // 이미 끊긴 연결
      }
    }
    disconnect = null
    if (timer) clearTimeout(timer)
    timer = null
    pending = new Map()
    realtimeStatus.value = 'closed'
  }

  function select(kind, id) {
    if (!SELECT_KINDS.includes(kind) || id == null || id === '') {
      selected.value = null
      return
    }
    const s = selected.value
    if (s && s.kind === kind && s.id === String(id)) return
    selected.value = { kind, id: String(id) }
  }

  function clearSelection() {
    selected.value = null
  }

  // 권고·경보 확인. 서버가 바뀐 경보를 돌려주면 그 값, 아니면 ACKED로 표시
  async function ackAlert(id) {
    const key = String(id)
    let res
    try {
      res = await ackRecommendation(key)
    } catch (e) {
      // 409: 다른 사람이 먼저 확인했거나 이미 해제됨(alerts.md) → 목록을 다시 받아 지금 상태를 보인다
      if (e?.status !== 409) throw e
      fillList('alert', await fetchRecommendations().catch(() => null))
      return alerts.value[key] || null
    }
    const cur = alerts.value[key]
    if (res && typeof res === 'object' && idOf('alert', res) === key) {
      alerts.value[key] = res
    } else if (cur) {
      alerts.value[key] = {
        ...cur,
        state: cur.state === 'CLEARED' ? 'CLEARED' : 'ACKED',
        ackedAt: cur.ackedAt ?? Date.now(),
        updatedAt: Date.now(),
      }
    }
    // 버퍼에 남은 예전 값(OPEN)이 확인을 덮지 않게 뺀다
    const p = pending.get(`alert\u0001${key}`)
    if (p && p.item.state === 'OPEN' && alerts.value[key]?.state === 'ACKED')
      pending.delete(`alert\u0001${key}`)
    return alerts.value[key] || null
  }

  // 카메라: 'overview'(전체) | 'top'(위에서) | 'follow'(선택한 AGV 따라가기)
  function camera(name) {
    cameraCommand.value = { seq: cameraCommand.value.seq + 1, name }
  }

  return {
    layout,
    masterError,
    masterWarnings,
    agvs,
    equipments,
    zones,
    vehicles,
    tasks,
    alerts,
    kitStocks,
    realtimeStatus,
    selected,
    loading,
    cameraCommand,
    openAlerts,
    recommendations,
    start,
    stop,
    select,
    clearSelection,
    applyMessage,
    flush,
    ackAlert,
    camera,
  }
})
