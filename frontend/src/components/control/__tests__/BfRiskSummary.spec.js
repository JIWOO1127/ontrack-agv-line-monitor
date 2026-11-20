import { afterEach, describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import BfRiskSummary from '../BfRiskSummary.vue'
import { useControlLocale } from '@/domain/controlLocale'

// bfRiskSummary()(bfRisk.js)가 돌려주는 모양
const summary = (o = {}) => ({
  state: 'warning',
  level: 'WARNING',
  acked: false,
  alertId: 'ALR-0001',
  updatedAt: 1,
  occupied: 1,
  capacity: 2,
  margin: { kind: 'NUMBER', sec: 80 },
  cause: { text: '차체 AGV 부족 (AGV-B02 충전 중)', code: null, params: null },
  action: { text: 'S4 대체 투입', code: null, params: null },
  agvIds: ['AGV-B02'],
  blocked: false,
  ...o,
})
const wrap = (s, props = {}) => mount(BfRiskSummary, { props: { summary: s, ...props } })
const find = (w, t) => w.find(`[data-test="${t}"]`)
const HANGUL = /[가-힣]/

afterEach(async () => {
  await useControlLocale().setLanguage('ko', { translate: false })
})

describe('BfRiskSummary 상태', () => {
  it.each([
    ['normal', 'NONE', '정상', ''],
    ['warning', 'WARNING', '주의', 'is-warning'],
    ['critical', 'CRITICAL', '정지 위험 · 대응 필요', 'is-critical'],
    ['acked', 'CRITICAL', '확인함 · 위험 지속', 'is-critical'],
    ['unknown', 'NONE', '확인 필요', 'is-unknown'],
    ['cleared', 'WARNING', '해소', ''],
  ])('%s: 글자 "%s"와 색 클래스', (state, level, text, cls) => {
    const w = wrap(summary({ state, level }))
    expect(find(w, 'bf-state').text()).toBe(text)
    expect(w.attributes('data-state')).toBe(state)
    // 색 클래스는 기대한 하나만 붙는다 (나머지 둘은 없다)
    const classes = find(w, 'bf-state').classes()
    for (const c of ['is-critical', 'is-warning', 'is-unknown'])
      expect(classes.includes(c)).toBe(c === cls)
  })

  it('확인함(acked)은 주의 단계였으면 주의 색을 유지한다 (위험 지속)', () => {
    const w = wrap(summary({ state: 'acked', level: 'WARNING' }))
    expect(find(w, 'bf-state').text()).toBe('확인함 · 위험 지속')
    expect(find(w, 'bf-state').classes()).toContain('is-warning')
  })

  it('확인함은 ACK가 해소가 아님을 설명한다 (title과 스크린리더용)', () => {
    const w = wrap(summary({ state: 'acked', level: 'CRITICAL' }))
    expect(find(w, 'bf-state').attributes('title')).toContain('해소된 것은 아닙니다')
    expect(find(w, 'bf-ack-note').text()).toContain('해소된 것은 아닙니다')
    // 위험 단계의 원인·대응은 확인 뒤에도 계속 보인다
    expect(find(w, 'bf-cause').exists()).toBe(true)
    expect(find(w, 'bf-action').exists()).toBe(true)
  })

  it('모르는 state는 확인 필요로 본다', () => {
    const w = wrap(summary({ state: '이상한값' }))
    expect(find(w, 'bf-state').text()).toBe('확인 필요')
  })

  it('role=status이고 상태를 색만이 아니라 글자로도 전한다', () => {
    const w = wrap(summary({ state: 'critical', level: 'CRITICAL' }))
    expect(w.attributes('role')).toBe('status')
    expect(w.attributes('aria-label')).toBe('BF 정지 위험 요약')
    expect(w.text()).toContain('정지 위험 · 대응 필요')
  })
})

describe('BfRiskSummary 값', () => {
  it('BF 점유 → 여유시간 → 원인·관련 AGV → 대응 순서로 보인다', () => {
    const w = wrap(summary())
    expect(w.text()).toContain('여유시간')
    expect(w.text()).not.toContain('남은 여유')
    expect(find(w, 'bf-occupancy').text()).toBe('1/2칸')
    expect(find(w, 'bf-margin').text()).toBe('1:20')
    expect(find(w, 'bf-cause').text()).toContain('차체 AGV 부족')
    expect(find(w, 'bf-agv').text()).toBe('AGV-B02')
    expect(find(w, 'bf-action').text()).toContain('S4 대체 투입')
    const html = w.html()
    expect(html.indexOf('bf-occupancy')).toBeLessThan(html.indexOf('bf-margin'))
    expect(html.indexOf('bf-margin')).toBeLessThan(html.indexOf('bf-cause'))
    expect(html.indexOf('bf-cause')).toBeLessThan(html.indexOf('bf-action'))
  })

  it('여유 네 종류: 숫자·음수·비움 불가·위험 없음·계산 불가', () => {
    const m = (margin) => find(wrap(summary({ margin })), 'bf-margin')
    expect(m({ kind: 'NUMBER', sec: 80 }).text()).toBe('1:20')
    const neg = m({ kind: 'NUMBER', sec: -20 })
    expect(neg.text()).toBe('−0:20')
    expect(neg.classes()).toContain('is-critical')
    const cannot = m({ kind: 'CANNOT_CLEAR', sec: null })
    expect(cannot.text()).toBe('비움 불가')
    expect(cannot.attributes('data-kind')).toBe('CANNOT_CLEAR')
    expect(m({ kind: 'NO_RISK', sec: null }).text()).toBe('위험 없음')
    expect(m({ kind: 'UNKNOWN', sec: null }).text()).toBe('계산 불가')
  })

  it('여유 숫자가 없으면(NUMBER인데 sec null) 임의 숫자 대신 —', () => {
    const w = wrap(summary({ margin: { kind: 'NUMBER', sec: null } }))
    expect(find(w, 'bf-margin').text()).toBe('—')
  })

  it('값이 비어도 깨지지 않는다 (null 안전)', () => {
    const w = wrap(
      summary({
        occupied: null,
        capacity: null,
        margin: null,
        cause: null,
        action: null,
        agvIds: [],
      }),
    )
    expect(find(w, 'bf-occupancy').text()).toBe('—')
    expect(find(w, 'bf-margin').text()).toBe('계산 불가')
    expect(find(w, 'bf-cause').exists()).toBe(false)
    // 조치가 비면 줄을 접지 않고 안내를 보인다(#127 이후 AGV 부족만 원인이면 조치가 비는데 '대응 불필요'로 읽히면 안 됨)
    expect(find(w, 'bf-action').attributes('data-empty')).toBe('true')
    expect(w.text()).not.toMatch(/NaN|undefined|null/)
  })

  it('픽업 담당 AGV 가 여럿이면 목록과 대수를 보인다 (원인이 없어도)', () => {
    const w = wrap(summary({ cause: null, agvIds: ['AGV-B01', 'AGV-B02'] }))
    expect(find(w, 'bf-cause').exists()).toBe(false)
    expect(find(w, 'bf-agv-line').text()).toContain('픽업 담당 AGV')
    expect(find(w, 'bf-agv').text()).toBe('AGV-B01, AGV-B02 (2대)')
    expect(find(w, 'bf-agv').attributes('data-known')).toBe('true')
  })

  it('픽업 담당 AGV 근거가 없으면 한 대를 고르지 않고 확인 필요', () => {
    const w = wrap(summary({ agvIds: [] }))
    expect(find(w, 'bf-agv').text()).toBe('근거 없음 · 확인 필요')
    expect(find(w, 'bf-agv').attributes('data-known')).toBe('false')
    expect(w.text()).not.toContain('관련 AGV')
  })

  it("원인이 '가장 가까운 쉬는 AGV'면 후보라고 표시한다 (실제 담당과 다를 수 있음)", () => {
    const near = { text: '가장 가까운 쉬는 차체 AGV: AGV-B03 88초', code: null, params: null }
    expect(find(wrap(summary({ cause: near })), 'bf-candidate').text()).toContain(
      '실제 배정과 다를',
    )
    const other = { text: '차체 AGV 부족 (AGV-B02 충전 중)', code: null, params: null }
    expect(find(wrap(summary({ cause: other })), 'bf-candidate').exists()).toBe(false)
  })

  it('정상·해소는 담당 AGV 줄도 보이지 않는다', () => {
    for (const state of ['normal', 'cleared'])
      expect(find(wrap(summary({ state })), 'bf-agv-line').exists()).toBe(false)
  })

  it('정상·해소는 원인·대응 줄을 보이지 않는다', () => {
    for (const state of ['normal', 'cleared']) {
      const w = wrap(summary({ state }))
      expect(find(w, 'bf-cause').exists()).toBe(false)
      expect(find(w, 'bf-action').exists()).toBe(false)
    }
  })

  it('라인 막힘이면 태그를 더한다', () => {
    expect(find(wrap(summary({ blocked: true })), 'bf-blocked').text()).toBe('라인 막힘')
    expect(find(wrap(summary({ blocked: false })), 'bf-blocked').exists()).toBe(false)
  })

  it('summary가 null이면 아무것도 그리지 않는다', () => {
    const w = wrap(null)
    expect(find(w, 'bf-risk').exists()).toBe(false)
  })
})

describe('BfRiskSummary 판단 불가(UNKNOWN)', () => {
  it('직전 판정 유지(held): 위험 색을 유지하고 "확인 필요 · 직전 판정 유지"', () => {
    const w = wrap(summary({ state: 'unknown', level: 'CRITICAL', held: true }))
    expect(find(w, 'bf-state').text()).toBe('확인 필요 · 직전 판정 유지')
    expect(find(w, 'bf-state').classes()).toContain('is-critical')
    expect(w.classes()).toContain('is-critical')
  })
  it('처음부터 판단 불가(WARNING)는 "확인 필요"에 회색(is-unknown)', () => {
    const w = wrap(summary({ state: 'unknown', level: 'WARNING', held: false }))
    expect(find(w, 'bf-state').text()).toBe('확인 필요')
    expect(find(w, 'bf-state').classes()).toContain('is-unknown')
    expect(w.classes()).not.toContain('is-critical')
  })
})

describe('BfRiskSummary 빈 조치 안내', () => {
  // 승재님·성원님: 조치가 비었을 때 '대응 불필요·정상'으로 읽히면 안 된다. FMS 가 배정 중이라는 뜻으로도 쓰지 않는다
  const NOTICE = '실행 가능한 자동 배정 조치 없음 — 차체 AGV 배차·충전·통신 상태 확인'
  it('위험·주의인데 조치가 없으면 대응 줄에 안내를 보인다', () => {
    for (const state of ['warning', 'critical', 'acked', 'unknown']) {
      const w = wrap(summary({ state, action: null }))
      expect(find(w, 'bf-action').text()).toContain(NOTICE)
      expect(find(w, 'bf-action').attributes('data-empty')).toBe('true')
    }
  })
  it('조치가 있으면 안내가 아니라 그 조치, 정상·해소에서는 대응 줄 자체가 없다', () => {
    const w = wrap(summary({ state: 'warning' }))
    expect(find(w, 'bf-action').text()).toContain('S4 대체 투입')
    expect(find(w, 'bf-action').text()).not.toContain(NOTICE)
    for (const state of ['normal', 'cleared'])
      expect(find(wrap(summary({ state, action: null })), 'bf-action').exists()).toBe(false)
  })
})

describe('BfRiskSummary 3D 카드 (BF 위에 늘 떠 있다)', () => {
  it('제목 BF와 상태 글자가 맨 위에 있고, 서랍 버튼은 없다', () => {
    const w = wrap(summary({ state: 'critical', level: 'CRITICAL' }))
    expect(find(w, 'bf-name').text()).toBe('BF')
    expect(find(w, 'bf-state').text()).toBe('정지 위험 · 대응 필요')
    expect(find(w, 'bf-open').exists()).toBe(false)
  })

  it('점유를 칸 그림으로도 보인다: 전체 칸 수만큼, 찬 칸만 채움', () => {
    const slots = find(wrap(summary({ occupied: 1, capacity: 2 })), 'bf-slots')
    expect(slots.findAll('.bf-slot')).toHaveLength(2)
    expect(slots.findAll('.bf-slot.is-full')).toHaveLength(1)
    const none = find(wrap(summary({ occupied: null, capacity: null })), 'bf-slots')
    expect(none.exists()).toBe(false) // 칸 수를 모르면 그림을 만들지 않는다
  })

  it('점유가 칸 수보다 많아도 칸 그림은 칸 수까지만', () => {
    const slots = find(wrap(summary({ occupied: 5, capacity: 2 })), 'bf-slots')
    expect(slots.findAll('.bf-slot')).toHaveLength(2)
    expect(slots.findAll('.bf-slot.is-full')).toHaveLength(2)
  })

  it('해소 상태의 여유시간은 옛 값이라 흐리게(is-stale), 위험 상태는 그대로', () => {
    const cleared = wrap(
      summary({ state: 'cleared', level: 'NONE', margin: { kind: 'NUMBER', sec: 278 } }),
    )
    expect(find(cleared, 'bf-state').text()).toBe('해소')
    expect(find(cleared, 'bf-margin').text()).toBe('4:38')
    expect(find(cleared, 'bf-margin').classes()).toContain('is-stale')
    const live = wrap(summary({ state: 'critical', level: 'CRITICAL' }))
    expect(find(live, 'bf-margin').classes()).not.toContain('is-stale')
  })

  it('평소(경보 없음)는 여유시간이 값 없음(—)이고 점유만 크게 보인다', () => {
    const w = wrap(
      summary({
        state: 'normal',
        level: 'NONE',
        margin: { kind: 'UNKNOWN', sec: null },
        cause: null,
        action: null,
        agvIds: [],
      }),
    )
    expect(find(w, 'bf-margin').text()).toBe('—')
    expect(find(w, 'bf-occupancy').text()).toBe('1/2칸')
    expect(find(w, 'bf-cause').exists()).toBe(false)
  })
})

describe('BfRiskSummary 번역', () => {
  const STATES = [
    ['normal', 'NONE'],
    ['warning', 'WARNING'],
    ['critical', 'CRITICAL'],
    ['acked', 'CRITICAL'],
    ['unknown', 'NONE'],
    ['cleared', 'WARNING'],
  ]
  const MARGINS = [
    { kind: 'NUMBER', sec: 80 },
    { kind: 'CANNOT_CLEAR', sec: null },
    { kind: 'NO_RISK', sec: null },
    { kind: 'UNKNOWN', sec: null },
  ]

  it.each(['en', 'ja', 'zh-CN', 'vi'])('%s: 화면 문구에 한글이 남지 않는다', async (lang) => {
    await useControlLocale().setLanguage(lang, { translate: false })
    for (const [state, level] of STATES) {
      for (const margin of MARGINS) {
        // 원인·대응·AGV는 서버가 준 글자라 비워 두고, 이 컴포넌트가 직접 쓰는 문구만 본다
        const w = wrap(
          summary({ state, level, margin, blocked: true, cause: null, action: null, agvIds: [] }),
        )
        const texts = [
          w.text(),
          w.attributes('aria-label'),
          find(w, 'bf-state').attributes('title'),
        ]
        for (const t of texts.filter(Boolean)) expect(t).not.toMatch(HANGUL)
      }
    }
  })

  // '확인 필요'는 경보 확인 줄(AckRow)에서 '확인(ACK)이 필요'라는 뜻이라 번역이 'Acknowledgment required'다.
  // BF 띠의 '확인 필요'는 판단할 자료가 모자란다는 뜻이라 같은 번역을 쓰면 뜻이 틀어진다
  it.each([
    ['en', 'Needs check'],
    ['ja', '要確認'],
    ['zh-CN', '需要核实'],
    ['vi', 'Cần kiểm tra'],
  ])('%s: 판단 불가 상태는 ACK 요청이 아니라 "%s"로 보인다', async (lang, expected) => {
    await useControlLocale().setLanguage(lang, { translate: false })
    const w = wrap(summary({ state: 'unknown', level: 'NONE', agvIds: [] }))
    expect(find(w, 'bf-state').text()).toBe(expected)
    expect(w.text()).not.toMatch(/acknowledg|確認が必要|需要确认|xác nhận/i)
  })
})

describe('BfRiskSummary 정상 상태의 여유', () => {
  it('경보가 없는 정상·해소에서는 "계산 불가"가 아니라 값 없음(—)을 보인다', () => {
    for (const state of ['normal', 'cleared']) {
      const w = wrap(summary({ state, level: 'NONE', margin: { kind: 'UNKNOWN', sec: null } }))
      expect(find(w, 'bf-margin').text()).toBe('—')
      expect(w.text()).not.toContain('계산 불가')
    }
  })

  it('열린 경보인데 값이 없을 때만 "계산 불가"를 보인다', () => {
    for (const state of ['warning', 'critical', 'acked', 'unknown']) {
      const w = wrap(summary({ state, margin: { kind: 'UNKNOWN', sec: null } }))
      expect(find(w, 'bf-margin').text()).toBe('계산 불가')
    }
  })
})
