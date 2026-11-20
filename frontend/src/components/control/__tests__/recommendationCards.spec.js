import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import LineStopRiskCard from '../LineStopRiskCard.vue'
import InspectionIdleCard from '../InspectionIdleCard.vue'
import AlertPanel from '../AlertPanel.vue'
import AlertBanner from '../AlertBanner.vue'

const risk = (o = {}) => ({
  id: 'R1',
  kind: 'LINE_STOP_RISK',
  level: 'WARNING',
  state: 'OPEN',
  title: 'BF 비움 지연',
  target: 'BF',
  openedAt: 1,
  updatedAt: 2,
  marginSec: 95,
  causes: ['차체 AGV 부족', 'S2 셀 고장'],
  suggestions: ['S4 대체 투입', '현장 확인'],
  advice: null,
  ackedBy: null,
  ackedAt: null,
  ...o,
})
const idle = (o = {}) => ({
  id: 'I1',
  kind: 'INSPECTION_IDLE',
  level: 'WARNING',
  state: 'OPEN',
  title: '검사 라인 대기',
  target: 'Q-CV1',
  openedAt: 1,
  updatedAt: 2,
  causes: [],
  suggestions: [],
  advice: 'STOP',
  nextArrivalSec: 410,
  nextBodyNo: 'PV5-261116-0007',
  fromCell: 'S2',
  qcvState: 'RUN',
  ackedBy: null,
  ackedAt: null,
  ...o,
})

describe('LineStopRiskCard', () => {
  it('주의(WARNING): 남은 초·원인·조치, 정지 안내는 없음', () => {
    const w = mount(LineStopRiskCard, { props: { alert: risk(), canAck: true } })
    expect(w.attributes('data-stage')).toBe('warning')
    expect(w.text()).toContain('주의')
    expect(w.get('[data-test="margin"]').text()).toBe('1:35')
    expect(w.get('[data-test="margin"]').classes()).toContain('is-warning')
    expect(w.text()).toContain('차체 AGV 부족')
    expect(w.text()).toContain('S4 대체 투입')
    expect(w.get('[data-test="guide"]').text()).not.toContain('작업자 HMI')
    // 11/19: '원인 후보'·'조치 제안' 대신 '원인'·'할 일'
    expect(w.findAll('dt').map((d) => d.text())).toEqual(expect.arrayContaining(['원인', '할 일']))
    expect(w.text()).not.toContain('원인 후보')
    expect(w.text()).not.toContain('조치 제안')
  })

  // 11/19: 메인 라인은 정지를 권하지 않는다. T3-81: '정지 위험 · 대응 필요' 단계 + 대응 안내,
  // 정지 여부는 작업자 HMI에서 판단(안전 비상정지 절차는 그대로)
  it('위험(CRITICAL): 음수 여유는 빨강, 정지 위험·대응 안내(정지하라는 말 없음)와 확인 필요', () => {
    const w = mount(LineStopRiskCard, {
      props: { alert: risk({ level: 'CRITICAL', marginSec: -12 }), canAck: true },
    })
    expect(w.attributes('data-stage')).toBe('critical')
    expect(w.get('.stage').text()).toBe('정지 위험 · 대응 필요')
    expect(w.attributes('aria-label')).toBe('메인 라인 정지 위험')
    expect(w.text()).not.toContain('권고')
    expect(w.get('[data-test="margin"]').text()).toBe('−0:12')
    expect(w.get('[data-test="margin"]').classes()).toContain('is-critical')
    const guide = w.get('[data-test="guide"]').text()
    // 대응 안내가 먼저, 실제 안전 이상은 별개 문장 (승재님 11/20): 기본 행동이 '정지'로 읽히지 않게
    expect(guide).toContain('원인을 확인하고 지금 할 수 있는 대응을 먼저 하세요')
    expect(guide).not.toContain('작업자 HMI')
    expect(guide).not.toContain('정지하세요')
    const safety = w.get('[data-test="guide-safety"]').text()
    expect(safety).toContain('실제 안전 이상이면 현장 절차를 따르세요')
    expect(safety).toContain('설비 정지 여부는 작업자 HMI에서 판단하며')
    expect(safety).toContain('OnTrack은 설비를 직접 멈추지 않습니다')
    expect(safety).not.toContain('정지하세요')
    expect(w.text()).toContain('확인 필요')
  })

  it('계산 근거(calc): BF 점유·택트·만차/비움 예상, 무한대는 ∞', () => {
    const calc = {
      bfOccupied: 2,
      bfCapacity: 2,
      taktS: 124,
      tNextS: 52,
      tFullS: 52,
      tClearS: null,
      etaAgvS: null,
      etaCellS: 0,
    }
    const w = mount(LineStopRiskCard, { props: { alert: risk({ calc }) } })
    const t = w.get('[data-test="calc"]').text()
    expect(t).toContain('2/2칸')
    expect(t).toContain('2:04')
    expect(t).toContain('0:52')
    expect(t).toContain('∞')
    expect(
      mount(LineStopRiskCard, { props: { alert: risk({ calc: null }) } })
        .find('[data-test="calc"]')
        .exists(),
    ).toBe(false)
  })

  // T3-87: t_full_s 는 BF 가 차는 시점이 아니라 다음 차체를 못 받는 '입고 차단' 시점이다 (BF 1/2, 다음 52초, 택트 124초 → 꽉 참 52초, 입고 차단 176초)
  it('계산 근거: t_full_s 는 입고 차단 예상, t_bf_full_s 가 있으면 BF 꽉 참 예상을 따로 보인다', () => {
    const calc = {
      bfOccupied: 1,
      bfCapacity: 2,
      taktS: 124,
      tNextS: 52,
      tFullS: 176,
      tBfFullS: 52,
      tClearS: 88,
      etaAgvS: 88,
      etaCellS: 0,
    }
    const w = mount(LineStopRiskCard, { props: { alert: risk({ marginSec: 88, calc }) } })
    const rows = Object.fromEntries(
      w
        .get('[data-test="calc"]')
        .findAll('dt')
        .map((dt) => [dt.text(), dt.element.nextElementSibling.textContent]),
    )
    expect(rows['입고 차단 예상']).toBe('2:56')
    expect(rows['BF 꽉 참 예상']).toBe('0:52')
    expect(w.text()).not.toContain('만차')
    expect(w.text()).toContain('입고 차단 예상 − BF 비움 예상')
    // 값이 없는 예전 서버: 꽉 참 줄은 만들지 않고 입고 차단 줄만 보인다
    const old = mount(LineStopRiskCard, {
      props: { alert: risk({ marginSec: 88, calc: { ...calc, tBfFullS: undefined } }) },
    })
    expect(old.text()).toContain('입고 차단 예상')
    expect(old.text()).not.toContain('BF 꽉 참 예상')
    // 차가 더 안 오면 서버가 null(∞)을 보낸다
    const never = mount(LineStopRiskCard, {
      props: { alert: risk({ marginSec: 88, calc: { ...calc, tBfFullS: null } }) },
    })
    expect(never.get('[data-test="calc"]').text()).toContain('BF 꽉 참 예상∞')
  })

  it('여유 null(무한대로 계산됨): 비움 불가, 단계 색', () => {
    const w = mount(LineStopRiskCard, {
      props: { alert: risk({ level: 'CRITICAL', marginSec: null }), canAck: true },
    })
    expect(w.get('[data-test="margin"]').text()).toBe('비움 불가')
    expect(w.get('[data-test="margin"]').classes()).toContain('is-critical')
  })

  it('여유 null인데 calc.t_full_s도 null: 만차가 안 됨(∞), 위험 색 없음', () => {
    const calc = {
      bfOccupied: 0,
      bfCapacity: 2,
      taktS: 124,
      tNextS: null,
      tFullS: null,
      tClearS: 30,
      etaAgvS: 30,
      etaCellS: 0,
    }
    const w = mount(LineStopRiskCard, {
      props: { alert: risk({ level: 'WARNING', marginSec: null, calc }) },
    })
    expect(w.get('[data-test="margin"]').text()).toBe('∞')
    expect(w.get('[data-test="margin"]').classes()).not.toContain('is-critical')
    expect(w.get('[data-test="margin"]').classes()).not.toContain('is-warning')
    expect(w.text()).toContain('BF가 차지 않음')
  })

  it('margin_state: CANNOT_CLEAR는 비움 불가, NO_RISK는 위험 없음(calc보다 우선)', () => {
    const calc = {
      bfOccupied: 2,
      bfCapacity: 2,
      taktS: 124,
      tNextS: 52,
      tFullS: 52,
      tClearS: null,
      etaAgvS: null,
      etaCellS: 0,
    }
    const cc = mount(LineStopRiskCard, {
      props: {
        alert: risk({ level: 'CRITICAL', marginSec: null, marginState: 'CANNOT_CLEAR', calc }),
      },
    })
    expect(cc.get('[data-test="margin"]').text()).toBe('비움 불가')
    expect(cc.get('[data-test="margin"]').classes()).toContain('is-critical')
    const nr = mount(LineStopRiskCard, {
      props: { alert: risk({ level: 'WARNING', marginSec: null, marginState: 'NO_RISK', calc }) },
    })
    expect(nr.get('[data-test="margin"]').text()).toBe('∞')
    expect(nr.get('[data-test="margin"]').classes()).not.toContain('is-warning')
    expect(nr.text()).toContain('위험 없음')
  })

  it('해제(CLEARED): 해제 표시, 여유 색 없음', () => {
    const w = mount(LineStopRiskCard, {
      props: {
        alert: risk({
          level: 'CRITICAL',
          state: 'CLEARED',
          marginSec: 170,
          ackedAt: 5,
          ackedBy: '20261116',
        }),
        canAck: true,
      },
    })
    expect(w.attributes('data-stage')).toBe('cleared')
    expect(w.text()).toContain('해제')
    expect(w.get('[data-test="margin"]').classes()).not.toContain('is-warning')
    expect(w.find('[data-test="ack"]').exists()).toBe(false)
    expect(w.get('[data-test="acked"]').text()).toContain('20261116')
  })

  it('[확인]은 can(ack)일 때만, 누르면 id를 올린다', async () => {
    const no = mount(LineStopRiskCard, { props: { alert: risk(), canAck: false } })
    expect(no.find('[data-test="ack"]').exists()).toBe(false)
    const yes = mount(LineStopRiskCard, { props: { alert: risk(), canAck: true } })
    await yes.get('[data-test="ack"]').trigger('click')
    expect(yes.emitted('ack')).toEqual([['R1']])
  })

  it('보내는 중이면 버튼이 꺼져 두 번 못 누른다', () => {
    const w = mount(LineStopRiskCard, { props: { alert: risk(), canAck: true, busy: true } })
    expect(w.get('[data-test="ack"]').attributes('disabled')).toBeDefined()
  })

  it('값이 비어도 깨지지 않는다', () => {
    const w = mount(LineStopRiskCard, {
      props: { alert: risk({ marginSec: null, causes: null, suggestions: undefined }) },
    })
    // 열린 권고의 여유 null = 서버가 무한대로 계산함(alerts.md) → 비움 불가
    expect(w.get('[data-test="margin"]').text()).toBe('비움 불가')
  })
})

describe('LineStopRiskCard 판단 불가(UNKNOWN, #128)', () => {
  const calc = { bfOccupied: 1, bfCapacity: 2, taktS: 124, tNextS: 52, tFullS: 176, tClearS: null }
  const unk = (level, o = {}) =>
    mount(LineStopRiskCard, {
      props: { alert: risk({ level, marginSec: null, marginState: 'UNKNOWN', calc, ...o }) },
    })
  it('"비움 불가"가 아니라 "관리자 확인 필요"(처음부터 UNKNOWN = 주의)', () => {
    const w = unk('WARNING')
    const m = w.get('[data-test="margin"]')
    expect(m.text()).toBe('관리자 확인 필요')
    expect(m.text()).not.toContain('비움 불가')
    expect(m.classes()).not.toContain('is-critical')
    expect(w.text()).not.toContain('BF를 비울 AGV·셀이 없음')
  })
  it('위험이던 경보는 위험 색을 유지하고 "확인 필요 · 직전 판정 유지"', () => {
    const m = unk('CRITICAL').get('[data-test="margin"]')
    expect(m.text()).toBe('확인 필요 · 직전 판정 유지')
    expect(m.classes()).toContain('is-critical')
  })
  it('UNKNOWN 중 확인(ACK)을 눌러도 상태는 그대로 보인다', () => {
    const m = unk('CRITICAL', { state: 'ACKED', ackedBy: '관제 요원', ackedAt: 3 }).get(
      '[data-test="margin"]',
    )
    expect(m.text()).toBe('확인 필요 · 직전 판정 유지')
  })
})

describe('LineStopRiskCard 빈 조치 안내', () => {
  const NOTICE = '실행 가능한 자동 배정 조치 없음 — 차체 AGV 배차·충전·통신 상태 확인'
  const noAction = (o) =>
    mount(LineStopRiskCard, { props: { alert: risk(o) } }).find('[data-test="no-action"]')
  it('열린 위험·주의인데 조치가 없으면 안내를 보인다 (대응 불필요로 읽히지 않게)', () => {
    for (const level of ['WARNING', 'CRITICAL'])
      expect(noAction({ level, suggestions: [] }).text()).toContain(NOTICE)
  })
  it('조치가 있거나 해소된 권고에는 안내가 없다', () => {
    expect(noAction({}).exists()).toBe(false)
    expect(noAction({ state: 'CLEARED', suggestions: [] }).exists()).toBe(false)
  })
})

describe('InspectionIdleCard', () => {
  it('정지 권고(STOP): 다음 차 도착·셀·차·Q-CV1 상태와 정지 안내', () => {
    const w = mount(InspectionIdleCard, { props: { alert: idle(), canAck: true } })
    expect(w.attributes('data-stage')).toBe('stop')
    expect(w.text()).toContain('정지 권고')
    expect(w.get('[data-test="next-arrival"]').text()).toBe('6:50')
    expect(w.get('[data-test="next-body"]').text()).toContain('S2 셀')
    expect(w.get('[data-test="next-body"]').text()).toContain('PV5-261116-0007')
    expect(w.get('[data-test="qcv"]').text()).toBe('가동')
    expect(w.get('[data-test="guide"]').text()).toContain('Q-CV1(검사 라인)을 정지')
  })

  it('재가동 권고(RESTART): 재가동 안내, Q-CV1 정지는 주황', () => {
    const w = mount(InspectionIdleCard, {
      props: { alert: idle({ advice: 'RESTART', nextArrivalSec: 20, qcvState: 'STOP' }) },
    })
    expect(w.attributes('data-stage')).toBe('restart')
    expect(w.text()).toContain('재가동 권고')
    expect(w.get('[data-test="qcv"]').classes()).toContain('is-warning')
    expect(w.get('[data-test="guide"]').text()).toContain('다시 가동')
  })

  // 색은 서버 경보 단계(level)를 따른다(3D·배너·손잡이와 같은 기준). 정지·재가동·살펴보는 중은 글자로만 구분
  it('색은 advice가 아니라 level: 정지·재가동 권고 모두 주의(주황), 위험이면 빨강', () => {
    for (const advice of ['STOP', 'RESTART']) {
      const warn = mount(InspectionIdleCard, { props: { alert: idle({ advice }) } })
      expect(warn.classes()).toContain('st-warning')
      expect(warn.get('.ov-tag.stage').classes()).toContain('is-warning')
      expect(warn.get('[data-test="guide"]').classes()).toContain('is-warn')
      const crit = mount(InspectionIdleCard, {
        props: { alert: idle({ advice, level: 'CRITICAL' }) },
      })
      expect(crit.classes()).toContain('st-critical')
      expect(crit.get('.ov-tag.stage').classes()).toContain('is-critical')
      expect(crit.get('[data-test="guide"]').classes()).toContain('is-crit')
    }
  })

  it('advice가 없는 서버 응답(살펴보는 중)도 level 색을 받는다', () => {
    const w = mount(InspectionIdleCard, { props: { alert: idle({ advice: null }) } })
    expect(w.text()).toContain('살펴보는 중')
    expect(w.classes()).toContain('st-warning')
    expect(w.get('.ov-tag.stage').classes()).toContain('is-warning')
  })

  it('셀 없는 차(BF에서 옴)와 들어올 차 없음', () => {
    const a = mount(InspectionIdleCard, { props: { alert: idle({ fromCell: null }) } })
    expect(a.get('[data-test="next-body"]').text()).toContain('BF')
    const b = mount(InspectionIdleCard, {
      props: { alert: idle({ nextBodyNo: null, nextArrivalSec: null }) },
    })
    expect(b.get('[data-test="next-body"]').text()).toContain('들어올 차 없음')
    expect(b.get('[data-test="next-arrival"]').text()).toBe('—')
  })

  it('차 번호를 누르면 차량 선택, [확인]은 권한 있을 때만', async () => {
    const w = mount(InspectionIdleCard, { props: { alert: idle(), canAck: true } })
    await w.get('[data-test="next-body"] button').trigger('click')
    expect(w.emitted('select-vehicle')).toEqual([['PV5-261116-0007']])
    await w.get('[data-test="ack"]').trigger('click')
    expect(w.emitted('ack')).toEqual([['I1']])
    const no = mount(InspectionIdleCard, { props: { alert: idle(), canAck: false } })
    expect(no.find('[data-test="ack"]').exists()).toBe(false)
  })
})

describe('AlertPanel', () => {
  const alerts = [
    risk({ id: 'R1', level: 'CRITICAL', marginSec: -3 }),
    idle({ id: 'I1', advice: 'RESTART' }),
    {
      id: 'E1',
      kind: 'EQUIP_DOWN',
      level: 'CRITICAL',
      state: 'OPEN',
      title: 'S2-EQ1 고장',
      target: 'S2-EQ1',
      updatedAt: 5,
      causes: [],
      suggestions: [],
    },
  ]
  it('권고 2종은 카드로, 그 밖은 경보 줄로', () => {
    const w = mount(AlertPanel, { props: { alerts, canAck: true } })
    expect(w.findAllComponents(LineStopRiskCard)).toHaveLength(1)
    expect(w.findAllComponents(InspectionIdleCard)).toHaveLength(1)
    expect(w.findAll('[data-test="alert-row"]')).toHaveLength(1)
    expect(w.text()).toContain('미확인 3')
  })
  it('권한 없으면 확인 버튼이 하나도 없다', () => {
    const w = mount(AlertPanel, { props: { alerts, canAck: false } })
    expect(w.findAll('[data-test="ack"]')).toHaveLength(0)
  })
  it('경보 줄의 [확인]도 id를 올린다', async () => {
    const w = mount(AlertPanel, { props: { alerts, canAck: true } })
    await w.get('[data-test="alert-row"] [data-test="ack"]').trigger('click')
    expect(w.emitted('ack')).toEqual([['E1']])
  })
  it('비었으면 안내', () => {
    const w = mount(AlertPanel, { props: { alerts: [] } })
    expect(w.text()).toContain('지금 라인 경보 없음')
    expect(w.text()).toContain('활성 경보 없음')
  })
})

describe('AlertBanner', () => {
  it('첫 항목과 외 N건, [자세히]', async () => {
    const w = mount(AlertBanner, {
      props: {
        items: [
          {
            id: 'a',
            kindLabel: '메인 라인 정지 권고',
            title: 'BF 비움 지연',
            target: 'BF',
            ts: null,
          },
          { id: 'b', kindLabel: '설비 고장', title: 'x' },
        ],
      },
    })
    expect(w.text()).toContain('BF 비움 지연')
    expect(w.text()).toContain('외 1건')
    await w.get('button').trigger('click')
    expect(w.emitted('view')[0][0].id).toBe('a')
  })
  it('항목이 없으면 그리지 않는다', () => {
    const w = mount(AlertBanner, { props: { items: [] } })
    expect(w.find('[role="alert"]').exists()).toBe(false)
  })
})
