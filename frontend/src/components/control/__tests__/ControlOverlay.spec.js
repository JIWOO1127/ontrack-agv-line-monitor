import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { computed, reactive } from 'vue'

// 스토어·API는 가짜 (계약 이름 그대로)
const h = vi.hoisted(() => ({
  plant: null,
  perms: new Set(['ack']),
  fetchPlans: vi.fn(),
  fetchVehicle: vi.fn(),
}))
vi.mock('@/stores/plant', () => ({ usePlantStore: () => h.plant }))
vi.mock('@/stores/session', () => ({ useSessionStore: () => ({ can: (a) => h.perms.has(a) }) }))
vi.mock('@/api/plans', () => ({ fetchPlans: (...a) => h.fetchPlans(...a) }))
vi.mock('@/api/plant', () => ({ fetchVehicle: (...a) => h.fetchVehicle(...a) }))

import ControlOverlay from '../ControlOverlay.vue'
import AlertBanner from '../AlertBanner.vue'
import AlertPanel from '../AlertPanel.vue'
import VehicleCard from '../../cards/VehicleCard.vue'

const REC = ['LINE_STOP_RISK', 'INSPECTION_IDLE']
function makePlant(alerts = {}) {
  const s = reactive({
    agvs: {
      'AGV-B01': {
        agvId: 'AGV-B01',
        kind: 'BODY',
        loads: [],
        errors: [],
        taskId: 'T1',
        comm: 'OK',
      },
    },
    equipments: { 'S2-EQ1': { equipId: 'S2-EQ1', zoneId: 'S2', state: 'RUN', recentEvents: [] } },
    zones: {},
    vehicles: {
      V1: { bodyNo: 'V1', spec: 'CARGO', status: 'IN_PROGRESS', createdAt: 1, steps: [] },
    },
    tasks: {
      T1: { taskId: 'T1', type: 'BODY_TRANSFER', status: 'ASSIGNED', agvId: 'AGV-B01' },
      T2: { taskId: 'T2', status: 'PLANNED', agvId: null },
    },
    alerts,
    alertFocus: { seq: 0, id: null },
    selected: null,
    select: vi.fn((kind, id) => {
      s.selected = { kind, id: String(id) }
    }),
    clearSelection: vi.fn(() => {
      s.selected = null
    }),
    ackAlert: vi.fn(),
  })
  s.openAlerts = computed(() => Object.values(s.alerts).filter((a) => a.state !== 'CLEARED'))
  s.recommendations = computed(() => Object.values(s.alerts).filter((a) => REC.includes(a.kind)))
  return s
}
const crit = {
  id: 'R1',
  kind: 'LINE_STOP_RISK',
  level: 'CRITICAL',
  state: 'OPEN',
  title: 'BF 비움 지연',
  marginSec: -5,
  causes: [],
  suggestions: [],
}

beforeEach(() => {
  h.perms = new Set(['ack'])
  h.fetchPlans
    .mockReset()
    .mockResolvedValue([{ planId: 'P1', status: 'RELEASED', total: 10, released: 4, done: 3 }])
  h.fetchVehicle.mockReset().mockResolvedValue(null)
  try {
    window.localStorage.clear()
  } catch {
    /* 무시 */
  }
})

describe('ControlOverlay', () => {
  // 11/20: 메인 라인 정지 위험은 3D 지도의 BF 카드(BfRiskSummary)가 보인다. 배너와 겹쳐 쌓이지 않게 배너에서는 뺀다
  it('메인 라인 정지 위험(CRITICAL)은 배너에 올리지 않고, 위쪽 BF 띠도 만들지 않는다', async () => {
    h.plant = makePlant({ R1: crit })
    h.plant.layout = {}
    const w = mount(ControlOverlay)
    await flushPromises()
    expect(w.findComponent(AlertBanner).exists()).toBe(false)
    expect(w.find('[data-test="bf-risk"]').exists()).toBe(false)
    w.unmount()
  })

  // 3D BF 카드를 누르면 스토어 신호(alertFocus)가 오고, 오른쪽 경보 서랍이 열려 그 경보를 보여 준다
  it('경보 보기 신호(alertFocus)가 오면 오른쪽 서랍이 열리고 경보 패널이 그 경보를 받는다', async () => {
    h.plant = makePlant({ R1: crit })
    const w = mount(ControlOverlay)
    await flushPromises()
    expect(w.get('.drawer--right').classes()).not.toContain('is-open')
    h.plant.alertFocus = { seq: 1, id: 'R1' }
    await flushPromises()
    expect(w.get('.drawer--right').classes()).toContain('is-open')
    expect(w.findComponent(AlertPanel).props('focus')).toEqual({ seq: 1, id: 'R1' })
    // 서랍을 닫았다가 같은 경보를 다시 누르면 또 열린다(번호가 올라간다)
    await w.get('.drawer--right .ov-handle, .drawer--right button[aria-expanded]').trigger('click')
    h.plant.alertFocus = { seq: 2, id: 'R1' }
    await flushPromises()
    expect(w.get('.drawer--right').classes()).toContain('is-open')
    w.unmount()
  })

  // 심각도 → 색 기준(위험 빨강·주의 주황·알림 무채색)을 손잡이 숫자에도 같게 쓴다
  describe('서랍 손잡이 숫자 색', () => {
    const tone = (w, id) => w.get(`[data-test="${id}"]`).classes()
    const warn = { ...crit, id: 'R2', level: 'WARNING' }

    it('권고 N: 위험 권고가 있으면 빨강, 주의만 있으면 주황, 없으면 색 없음', async () => {
      for (const [alerts, want] of [
        [{ R1: crit }, 'is-critical'],
        [{ R2: warn }, 'is-warning'],
        [{ R1: crit, R2: warn }, 'is-critical'],
      ]) {
        h.plant = makePlant(alerts)
        const w = mount(ControlOverlay)
        await flushPromises()
        expect(tone(w, 'handle-recs')).toContain(want)
        w.unmount()
      }
      h.plant = makePlant({})
      const w = mount(ControlOverlay)
      await flushPromises()
      expect(tone(w, 'handle-recs')).not.toContain('is-warning')
      expect(tone(w, 'handle-recs')).not.toContain('is-critical')
      w.unmount()
    })

    it('미확인 N: 위험이 하나라도 있으면 빨강, 주의뿐이면 주황', async () => {
      for (const [alerts, want] of [
        [{ R1: crit }, 'is-critical'],
        [{ R2: warn }, 'is-warning'],
        [{ R1: crit, R2: warn }, 'is-critical'],
      ]) {
        h.plant = makePlant(alerts)
        const w = mount(ControlOverlay)
        await flushPromises()
        expect(tone(w, 'handle-unack')).toContain(want)
        w.unmount()
      }
    })

    it('서버 단계는 주의여도 화면이 위험으로 보이는 AGV 진행 없음이면 빨강', async () => {
      const stall = {
        id: 'S1',
        kind: 'AGV_STALLED',
        level: 'WARNING',
        state: 'OPEN',
        target: 'AGV-B01',
        targetKind: 'AGV',
        title: '진행 없음',
        causes: [],
        suggestions: [],
      }
      h.plant = makePlant({ S1: stall })
      const w = mount(ControlOverlay)
      await flushPromises()
      expect(tone(w, 'handle-unack')).toContain('is-critical')
      w.unmount()
    })

    it('확인한 위험은 미확인에서 빠지고, 남은 주의 색을 따른다', async () => {
      h.plant = makePlant({ R1: { ...crit, state: 'ACKED' }, R2: warn })
      const w = mount(ControlOverlay)
      await flushPromises()
      expect(tone(w, 'handle-unack')).toContain('is-warning')
      w.unmount()
    })
  })

  it('라인 막힘(LINE_BLOCKED) 미확인은 배너로 뜬다, [자세히]는 오른쪽 서랍을 연다', async () => {
    h.plant = makePlant({
      B1: { id: 'B1', kind: 'LINE_BLOCKED', level: 'CRITICAL', state: 'OPEN', title: 'M5 막힘' },
    })
    const w = mount(ControlOverlay)
    await flushPromises()
    expect(w.findComponent(AlertBanner).exists()).toBe(true)
    await w.get('.banner button').trigger('click')
    expect(w.get('.drawer--right').classes()).toContain('is-open')
    w.unmount()
  })

  it('AGV 위험도 배너에, [자세히]는 서랍을 열고 그 AGV를 고른다 (T3-76)', async () => {
    h.plant = makePlant({})
    h.plant.agvs['AGV-B01'].errors = [{ code: 'actionError', text: '하역 대상이 다름' }]
    const w = mount(ControlOverlay)
    await flushPromises()
    const banner = w.findComponent(AlertBanner)
    expect(banner.exists()).toBe(true)
    expect(banner.props('items')[0]).toMatchObject({
      kindLabel: 'AGV 위험',
      title: 'AGV-B01 · 적재·하역 실패',
    })
    await w.get('.banner button').trigger('click')
    expect(w.get('.drawer--right').classes()).toContain('is-open')
    expect(h.plant.select).toHaveBeenCalledWith('agv', 'AGV-B01')
    w.unmount()
  })

  it('AGV 위험이 라인 막힘보다 항상 앞, [자세히]도 AGV 기준 (메인 라인 정지 위험은 배너에 없다)', async () => {
    h.plant = makePlant({
      R1: crit,
      B1: { id: 'B1', kind: 'LINE_BLOCKED', level: 'CRITICAL', state: 'OPEN', title: 'M5 막힘' },
    })
    h.plant.agvs['AGV-B01'].errors = [{ code: 'actionError', text: '' }]
    const w = mount(ControlOverlay)
    await flushPromises()
    expect(
      w
        .findComponent(AlertBanner)
        .props('items')
        .map((i) => i.kindLabel),
    ).toEqual(['AGV 위험', '라인 막힘'])
    await w.get('.banner button').trigger('click')
    expect(h.plant.select).toHaveBeenCalledWith('agv', 'AGV-B01')
    w.unmount()
  })

  it('확인했거나 주의(WARNING)뿐이면 배너 없음', async () => {
    h.plant = makePlant({
      R1: { ...crit, state: 'ACKED' },
      R2: { ...crit, id: 'R2', level: 'WARNING' },
    })
    const w = mount(ControlOverlay)
    expect(w.findComponent(AlertBanner).exists()).toBe(false)
    w.unmount()
  })

  it('손잡이에 숫자: 재공·대기·권고·미확인·완료/계획', async () => {
    h.plant = makePlant({ R1: crit })
    const w = mount(ControlOverlay)
    await flushPromises()
    expect(h.fetchPlans).toHaveBeenCalled()
    const t = w.text()
    expect(t).toMatch(/재공\s*1/)
    expect(t).toMatch(/대기\s*1/)
    expect(t).toMatch(/권고\s*1/)
    expect(t).toMatch(/미확인\s*1/)
    expect(t).toMatch(/완료\s*3\/10/)
    w.unmount()
  })

  it('[확인]을 두 번 눌러도 ackAlert는 한 번', async () => {
    h.plant = makePlant({ R1: crit })
    let release
    h.plant.ackAlert.mockImplementation(() => new Promise((r) => (release = r)))
    const w = mount(ControlOverlay)
    const btn = w.get('.drawer--right [data-test="ack"]')
    await btn.trigger('click')
    await btn.trigger('click')
    expect(h.plant.ackAlert).toHaveBeenCalledExactlyOnceWith('R1')
    release()
    await flushPromises()
    w.unmount()
  })

  it('확인 권한이 없으면 버튼이 없다', () => {
    h.perms = new Set()
    h.plant = makePlant({ R1: crit })
    const w = mount(ControlOverlay)
    expect(w.find('[data-test="ack"]').exists()).toBe(false)
    w.unmount()
  })

  it('확인 실패는 서랍에 알린다', async () => {
    h.plant = makePlant({ R1: crit })
    h.plant.ackAlert.mockRejectedValue(new Error('403'))
    const w = mount(ControlOverlay)
    await w.get('[data-test="ack"]').trigger('click')
    await flushPromises()
    expect(w.text()).toContain('확인을 보내지 못했습니다')
    // T3-81: 서랍 맨 위가 아니라 누른 카드에, 다시 누르면 지운다
    expect(w.get('.drawer--right [data-test="ack-error"]').text()).toContain('403')
    h.plant.ackAlert.mockResolvedValue(null)
    await w.get('[data-test="ack"]').trigger('click')
    await flushPromises()
    expect(w.find('[data-test="ack-error"]').exists()).toBe(false)
    w.unmount()
  })

  it('선택하면 카드 하나, Esc로 해제', async () => {
    h.plant = makePlant()
    h.plant.selected = { kind: 'vehicle', id: 'V1' }
    const w = mount(ControlOverlay)
    expect(w.findComponent(VehicleCard).exists()).toBe(true)
    window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))
    await flushPromises()
    expect(h.plant.clearSelection).toHaveBeenCalled()
    expect(w.findComponent(VehicleCard).exists()).toBe(false)
    w.unmount()
  })

  it('목록에 없는 차량을 고르면 fetchVehicle로 한 번 받아 온다', async () => {
    h.plant = makePlant()
    h.fetchVehicle.mockResolvedValue({ bodyNo: 'OLD-1', spec: 'WAV', status: 'DONE', steps: [] })
    const w = mount(ControlOverlay)
    h.plant.select('vehicle', 'OLD-1')
    await flushPromises()
    expect(h.fetchVehicle).toHaveBeenCalledExactlyOnceWith('OLD-1')
    expect(w.findComponent(VehicleCard).props('vehicle').bodyNo).toBe('OLD-1')
    w.unmount()
  })

  it('계획을 못 읽어도 화면은 뜬다', async () => {
    h.plant = makePlant()
    h.fetchPlans.mockRejectedValue(new Error('down'))
    const w = mount(ControlOverlay)
    await flushPromises()
    expect(w.text()).toContain('계획 진행률을 불러오지 못함')
    w.unmount()
  })
})
