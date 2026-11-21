import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { createPinia, setActivePinia } from 'pinia'

// API·권한은 가짜로 바꾼다 (화면 흐름만 본다)
const hist = vi.hoisted(() => ({ fetchAlertHistory: vi.fn() }))
vi.mock('@/api/history', () => hist)
const plantApi = vi.hoisted(() => ({
  fetchVehicles: vi.fn(),
  fetchVehicle: vi.fn(),
  fetchEquipments: vi.fn(),
  fetchTasks: vi.fn(async () => [
    {
      taskId: 'T-9',
      type: 'BODY_TRANSFER',
      status: 'BLOCKED',
      blockCause: '목적 셀 고장',
      bodyNo: 'PV5-261116-0001',
      fromStation: 'ST-BF-OUT',
      toStation: 'ST-S2-N',
      agvId: 'AGV-B01',
      leg: 1,
      updatedAt: 1,
      assignment: { agvId: 'AGV-B01', prevAgvId: 'AGV-B03', reason: 'REASSIGN_AGV_LOST' },
    },
  ]),
}))
vi.mock('@/api/plant', () => plantApi)
const master = vi.hoisted(() => ({ fetchMasterSheets: vi.fn() }))
vi.mock('@/api/masterData', () => master)
const perms = vi.hoisted(() => ({ set: new Set() }))
vi.mock('@/stores/session', () => ({ useSessionStore: () => ({ can: (a) => perms.set.has(a) }) }))
// 내려받기는 파일 대신 이름·내용만 본다
const dl = vi.hoisted(() => ({ downloadText: vi.fn() }))
vi.mock('@/components/plans/planTemplate', async (orig) => ({
  ...(await orig()),
  downloadText: dl.downloadText,
}))

import HistoryView from '../HistoryView.vue'
import { useControlLocale } from '@/domain/controlLocale'

const T = Date.parse('2026-11-16T10:00:00+09:00')
const alert = (o) => ({
  id: '1',
  kind: 'EQUIP_FAULT',
  level: 'CRITICAL',
  state: 'CLEARED',
  target: 'M1-EQ1',
  openedAt: T,
  updatedAt: T,
  clearedAt: null,
  ackedBy: null,
  ackedAt: null,
  marginSec: null,
  marginState: null,
  causes: [],
  suggestions: [],
  ...o,
})
const vehicle = (o) => ({
  bodyNo: 'PV5-261116-0001',
  spec: 'CARGO',
  planId: 'PLAN-261116-01',
  planSeq: 1,
  status: 'IN_PROGRESS',
  currentZone: 'M1',
  currentPhase: 'END',
  outOfOrder: false,
  reworkCount: null,
  createdAt: T,
  finishedAt: null,
  steps: [],
  ...o,
})

async function mountAt(path = '/history') {
  setActivePinia(createPinia())
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/history', name: 'history', component: HistoryView }],
  })
  await router.push(path)
  const w = mount(HistoryView, { global: { plugins: [router] }, attachTo: document.body })
  await flushPromises()
  return { w, router }
}

beforeEach(() => {
  vi.clearAllMocks()
  perms.set = new Set()
  document.body.innerHTML = ''
  master.fetchMasterSheets.mockRejectedValue(new Error('없음'))
  hist.fetchAlertHistory.mockResolvedValue([
    alert({ id: 'a', state: 'OPEN', openedAt: T + 10_000, target: 'BF', kind: 'LINE_STOP_RISK' }),
    alert({
      id: 'b',
      clearedAt: T + 125_000,
      ackedBy: '20261116',
      ackedAt: T + 30_000,
      causes: ['M1-EQ1 고장'],
    }),
  ])
  plantApi.fetchVehicles.mockResolvedValue([
    vehicle(),
    vehicle({ bodyNo: 'PV5-261116-0002', planId: null, reworkCount: 1, createdAt: T + 1 }),
  ])
  plantApi.fetchEquipments.mockResolvedValue([
    {
      equipId: 'M1-EQ1',
      zoneId: 'M1',
      state: 'DOWN',
      recentEvents: [{ ts: T, type: 'FAULT', detail: 'RUN → FAULT · E-102' }],
    },
  ])
})

describe('HistoryView', () => {
  it('일본어와 중국어 선택은 이력 탭과 화면 문구에 즉시 반영된다', async () => {
    const locale = useControlLocale()
    try {
      locale.language.value = 'ja'
      const japanese = await mountAt('/history?tab=vehicles')
      expect(japanese.w.get('h1').text()).toBe('履歴')
      expect(japanese.w.get('[data-test="tab-vehicles"]').text()).toBe('車両')
      expect(japanese.w.get('section.pv-card').attributes('aria-label')).toBe('車両履歴')
      japanese.w.unmount()

      locale.language.value = 'zh-CN'
      const chinese = await mountAt('/history?tab=tasks')
      expect(chinese.w.get('h1').text()).toBe('历史')
      expect(chinese.w.get('[data-test="tab-tasks"]').text()).toBe('运输任务')
      expect(chinese.w.get('section.pv-card').attributes('aria-label')).toBe('运输任务历史')
      chinese.w.unmount()
    } finally {
      locale.language.value = 'ko'
    }
  })

  it('처음은 경보 탭: 최신순, 해제된 것은 해소 시간, 열린 것은 진행 중', async () => {
    const { w } = await mountAt()
    const rows = w.findAll('[data-test="alert-row"]')
    expect(rows).toHaveLength(2)
    expect(rows[0].text()).toContain('BF')
    expect(rows[0].find('[data-test="resolve"]').text()).toBe('진행 중')
    expect(rows[1].find('[data-test="resolve"]').text()).toBe('2분 05초')
    expect(rows[1].text()).toContain('20261116')
    expect(w.find('[data-test="avg-resolve"]').text()).toBe('2분 05초')
  })

  it('경보 행을 누르면 원인과 함께 상세, 다시 누르면 닫힘', async () => {
    const { w } = await mountAt()
    await w.findAll('[data-test="alert-row"]')[1].trigger('click')
    expect(w.find('[data-test="alert-detail"]').text()).toContain('M1-EQ1 고장')
    await w.findAll('[data-test="alert-row"]')[1].trigger('click')
    expect(w.find('[data-test="alert-detail"]').exists()).toBe(false)
  })

  it('경보 상세의 원인과 조치를 고른 언어로 보이고 식별자는 그대로 둔다', async () => {
    hist.fetchAlertHistory.mockResolvedValue([
      alert({
        id: 'c',
        kind: 'COMM_LOST',
        level: 'WARNING',
        target: 'AGV-B01',
        targetKind: 'AGV',
        causes: [
          'AGV-B01 신호 없음 · 서버 마지막 수신 18:00:01',
          '끊기기 직전 위치: 노드 N-BF-OUT',
        ],
        causeNoteCodes: ['COMM_LOST', 'AGV_LAST_NODE'],
        suggestions: ['현장 확인 필요: AGV-B01을(를) 노드 N-BF-OUT 부근에서 확인'],
        actionNoteCodes: ['FIELD_CHECK'],
      }),
    ])
    const locale = useControlLocale()
    try {
      locale.language.value = 'vi'
      const { w } = await mountAt()
      await w.get('[data-test="alert-row"]').trigger('click')
      const detail = w.get('[data-test="alert-detail"]').text()
      expect(detail).toContain('Không có tín hiệu từ AGV-B01 · Máy chủ nhận lần cuối 18:00:01')
      expect(detail).toContain('Vị trí trước khi mất kết nối: nút N-BF-OUT')
      expect(detail).toContain('Cần kiểm tra tại hiện trường: kiểm tra AGV-B01 gần nút N-BF-OUT')
      expect(detail).not.toMatch(/[가-힣]/)
    } finally {
      locale.language.value = 'ko'
    }
  })

  it('경보 상태 거르기, 조회 실패는 안내', async () => {
    const { w } = await mountAt()
    await w.find('[data-test="f-state"]').setValue('OPEN')
    expect(w.findAll('[data-test="alert-row"]')).toHaveLength(1)

    hist.fetchAlertHistory.mockRejectedValueOnce(new Error('네트워크'))
    await w.find('[data-test="reload"]').trigger('click')
    await flushPromises()
    expect(w.find('[data-test="error"]').text()).toContain('네트워크')
  })

  it('탭을 바꾸면 주소 ?tab= 이 바뀌고, 감사 로그는 권한이 있어야 보인다', async () => {
    const { w, router } = await mountAt()
    expect(w.find('[data-test="tab-audit"]').exists()).toBe(false)
    await w.find('[data-test="tab-equipments"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query.tab).toBe('equipments')
    const row = w.find('[data-test="equip-row"]')
    expect(row.text()).toContain('고장')
    expect(row.text()).toContain('E-102')

    perms.set = new Set(['auditLog'])
    const again = await mountAt('/history?tab=audit')
    expect(again.w.find('[data-test="not-ready"]').exists()).toBe(true)
  })

  it('설비 구역은 기준정보에서 채우고, 구역으로 거른다', async () => {
    master.fetchMasterSheets.mockResolvedValue({
      equipment: { rows: [{ equip_id: 'Q-CV1', zone_id: 'Q1' }] },
    })
    plantApi.fetchEquipments.mockResolvedValue([
      { equipId: 'Q-CV1', recentEvents: [{ ts: T, type: 'STOP', detail: 'RUN → STOP' }] },
      { equipId: 'M9-EQ1', recentEvents: [{ ts: T, type: 'RUN', detail: '처음 RUN' }] },
    ])
    const { w } = await mountAt('/history?tab=equipments')
    expect(w.findAll('[data-test="equip-row"]')).toHaveLength(2)
    await w.find('[data-test="f-zone"]').setValue('Q1')
    const rows = w.findAll('[data-test="equip-row"]')
    expect(rows).toHaveLength(1)
    expect(rows[0].text()).toContain('Q1')
  })

  it('권한 없는 탭을 주소로 열면 경보 탭', async () => {
    const { w } = await mountAt('/history?tab=audit')
    expect(w.find('[data-test="not-ready"]').exists()).toBe(false)
    expect(w.findAll('[data-test="alert-row"]')).toHaveLength(2)
  })

  it('차량 탭: 투입 최신순, 계획 연결 없음·재작업 표시', async () => {
    const { w } = await mountAt('/history?tab=vehicles')
    const rows = w.findAll('[data-test="vehicle-row"]')
    expect(rows[0].text()).toContain('PV5-261116-0002')
    expect(rows[0].text()).toContain('계획 연결 없음')
    expect(rows[0].find('[data-test="rework"]').text()).toBe('1회')
    expect(rows[1].text()).toContain('PLAN-261116-01 #1')
  })

  it('차량을 빠르게 바꿔 눌러도 마지막 차량 상세만 보인다', async () => {
    let resolveFirst
    plantApi.fetchVehicle
      .mockImplementationOnce(() => new Promise((r) => (resolveFirst = r)))
      .mockImplementationOnce(async (no) => vehicle({ bodyNo: no }))
    const { w } = await mountAt('/history?tab=vehicles')
    const rows = w.findAll('[data-test="vehicle-row"]')
    await rows[0].trigger('click')
    await rows[1].trigger('click')
    await flushPromises()
    resolveFirst(vehicle({ bodyNo: 'PV5-261116-0002' }))
    await flushPromises()
    const detail = w.find('[data-test="vehicle-detail"]')
    expect(detail.text()).toContain('PV5-261116-0001')
    expect(detail.text()).not.toContain('PV5-261116-0002')
  })

  it('차량 상세 404는 찾을 수 없다는 안내', async () => {
    plantApi.fetchVehicle.mockRejectedValue({ status: 404, message: 'x' })
    const { w } = await mountAt('/history?tab=vehicles')
    await w.findAll('[data-test="vehicle-row"]')[0].trigger('click')
    await flushPromises()
    expect(w.find('[data-test="detail-error"]').text()).toContain('찾을 수 없습니다')
  })

  it('목록이 비면 빈 안내', async () => {
    plantApi.fetchVehicles.mockResolvedValue([])
    const { w } = await mountAt('/history?tab=vehicles')
    expect(w.text()).toContain('투입된 차량이 없습니다.')
  })
})

describe('HistoryView 후속 (T3-49)', () => {
  it('?body= 로 들어오면 그 차 상세를 바로 열고, 닫으면 주소에서 body를 지운다', async () => {
    plantApi.fetchVehicle.mockImplementation(async (no) => vehicle({ bodyNo: no }))
    const { w, router } = await mountAt('/history?tab=vehicles&body=PV5-261116-0002')
    expect(plantApi.fetchVehicle).toHaveBeenCalledWith('PV5-261116-0002')
    expect(w.get('[data-test="vehicle-detail"]').text()).toContain('PV5-261116-0002')
    await w.get('[data-test="vehicle-detail"] .ov-close').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query.body).toBeUndefined()
    expect(router.currentRoute.value.query.tab).toBe('vehicles')
  })

  it('제목 옆 요약 줄 (경보·미확인·출고·재작업)', async () => {
    const { w } = await mountAt()
    const text = w.get('[data-test="history-summary"]').text()
    expect(text).toContain('오늘 경보')
    expect(text).toContain('미확인')
    expect(text).toContain('재작업')
  })

  it('탭마다 CSV 내보내기 버튼, 행이 없으면 꺼짐', async () => {
    const { w } = await mountAt('/history?tab=equipments')
    expect(w.get('[data-test="csv"]').attributes('disabled')).toBeUndefined()
    plantApi.fetchVehicles.mockResolvedValue([])
    const v = await mountAt('/history?tab=vehicles')
    expect(v.w.get('[data-test="csv"]').attributes('disabled')).toBeDefined()
  })

  it('차량: 공정별 CSV와 상세의 이력카드 내려받기 (T3-68)', async () => {
    dl.downloadText.mockClear()
    const steps = [
      {
        seq: 1,
        stepId: 'IN',
        label: 'IN',
        hasResult: false,
        attempts: [{ round: 1, arrivedAt: T, startedAt: null, endedAt: T + 5000 }],
      },
      {
        seq: 2,
        stepId: 'M1',
        label: 'M1',
        hasResult: false,
        attempts: [{ round: 1, arrivedAt: T + 6000, startedAt: T + 6000, endedAt: T + 130000 }],
      },
    ]
    plantApi.fetchVehicles.mockResolvedValue([vehicle({ steps })])
    plantApi.fetchVehicle.mockImplementation(async (no) => vehicle({ bodyNo: no, steps }))
    const { w } = await mountAt('/history?tab=vehicles')
    expect(w.find('[data-test="card-csv"]').exists()).toBe(false)

    await w.get('[data-test="csv-steps"]').trigger('click')
    const [stepName, stepText] = dl.downloadText.mock.calls[0]
    expect(stepName).toMatch(/^이력_차량공정_/)
    expect(stepText).toContain('PV5-261116-0001,카고,PLAN-261116-01,1,진행 중,2,')

    await w.findAll('[data-test="vehicle-row"]')[0].trigger('click')
    await flushPromises()
    await w.get('[data-test="card-csv"]').trigger('click')
    const [cardName, cardText] = dl.downloadText.mock.calls[1]
    expect(cardName).toMatch(/^차량이력카드_PV5-261116-0001_/)
    expect(cardText).toContain('차량 이력카드')
    expect(cardText).toContain('차체 번호,PV5-261116-0001')
    expect(cardText).toMatch(/M1,.*,124,/)
  })

  it('태그 출력(T3-102): 상세에서 열고 바코드·운반 줄을 보이고, 닫으면 사라진다', async () => {
    const steps = [
      {
        seq: 1,
        stepId: 'IN',
        label: 'IN',
        hasResult: false,
        attempts: [{ round: 1, arrivedAt: T, startedAt: null, endedAt: T + 5000 }],
      },
    ]
    plantApi.fetchVehicles.mockResolvedValue([vehicle({ steps })])
    plantApi.fetchVehicle.mockImplementation(async (no) => vehicle({ bodyNo: no, steps }))
    const { w } = await mountAt('/history?tab=vehicles')
    expect(w.find('[data-test="tag-open"]').exists()).toBe(false) // 차량을 고르기 전

    await w.findAll('[data-test="vehicle-row"]')[0].trigger('click')
    await flushPromises()
    await w.get('[data-test="tag-open"]').trigger('click')
    await flushPromises()
    const sheet = document.querySelector('[data-test="tag-sheet"]')
    expect(sheet).not.toBeNull()
    expect(sheet.querySelector('[data-test="tag-body"]').textContent).toBe('PV5-261116-0001')
    expect(sheet.querySelector('[data-test="tag-barcode"] svg')).not.toBeNull()
    expect(sheet.querySelector('[data-test="tag-verdict"]').textContent.trim()).toBe('진행 중')
    expect(sheet.querySelector('[data-test="tag-finished"]').textContent).toBe('—')

    const print = vi.spyOn(window, 'print').mockImplementation(() => {})
    document.querySelector('[data-test="tag-print"]').click()
    expect(print).toHaveBeenCalledTimes(1)

    document.querySelector('[data-test="tag-close"]').click()
    await flushPromises()
    expect(document.querySelector('[data-test="tag-sheet"]')).toBeNull()
    w.unmount()
  })

  it('태그 출력: 운송 작업을 못 읽어도 공정 이력만으로 열린다', async () => {
    plantApi.fetchVehicles.mockResolvedValue([vehicle({})])
    plantApi.fetchVehicle.mockImplementation(async (no) => vehicle({ bodyNo: no }))
    plantApi.fetchTasks.mockRejectedValueOnce(new Error('서버 오류'))
    const { w } = await mountAt('/history?tab=vehicles&body=PV5-261116-0001')
    await w.get('[data-test="tag-open"]').trigger('click')
    await flushPromises()
    expect(document.querySelector('[data-test="tag-sheet"]')).not.toBeNull()
    w.unmount()
  })
})

describe('HistoryView 운송 작업 탭 (T3-51)', () => {
  it('task 목록: 막힘 이유·재배정·요약', async () => {
    const { w } = await mountAt('/history?tab=tasks')
    expect(w.get('[data-test="tab-tasks"]').classes()).toContain('is-active')
    const row = w.get('[data-test="task-row"]')
    expect(row.text()).toContain('T-9')
    expect(row.get('[data-test="task-block"]').text()).toBe('목적 셀 고장')
    expect(row.get('[data-test="task-assign"]').text()).toContain('AGV-B03 → AGV-B01')
    expect(w.get('[data-test="task-sum"]').text()).toContain('막힘 1')
  })
})
