import { afterEach, describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import { useControlLocale } from '@/domain/controlLocale'
import { ALERT_KIND_LABEL } from '../format'
import { recommendationStage } from '../summary'
import LineStopRiskCard from '../LineStopRiskCard.vue'
import { CATALOGS } from '@/i18n'

// T3-81: 메인 라인 LINE_STOP_RISK는 '정지 권고' 대신 '정지 위험 · 대응 필요'.
// 모든 지원 언어에서 같은 뜻을 유지하고, 옛 "정지하세요" 문구가 남지 않는다.
const { setLanguage } = useControlLocale()
afterEach(() => setLanguage('ko'))

const risk = (o = {}) => ({
  id: 'R1',
  kind: 'LINE_STOP_RISK',
  level: 'CRITICAL',
  state: 'OPEN',
  title: '',
  target: 'BF',
  openedAt: 1,
  updatedAt: 2,
  marginSec: -12,
  causes: [],
  suggestions: [],
  ackedBy: null,
  ackedAt: null,
  ...o,
})

// 언어별로 화면에 나와야 하는 말 (단계 · 안내문 일부 · HMI 판단 안내)
const EXPECT = {
  ko: ['정지 위험 · 대응 필요', '지금 할 수 있는 대응', '현장 절차', '작업자 HMI에서 판단하며'],
  en: [
    'Stop risk · action required',
    'response you can carry out now',
    'on-site procedure',
    'operator HMI decides',
  ],
  ja: ['停止リスク・要対応', '今できる対応', '現場の手順', '作業者用HMIで判断し'],
  'zh-CN': ['停线风险 · 需处置', '当前可执行的应对措施', '现场流程', '操作员HMI判断'],
  vi: [
    'Nguy cơ dừng · cần xử lý',
    'biện pháp có thể làm ngay',
    'quy trình tại hiện trường',
    'HMI vận hành quyết định',
  ],
}
// 옛 안내가 남았는지 보는 말 (언어별 "메인 라인을 정지하세요"·"정지 권고")
const OLD = {
  ko: ['정지하세요', '정지 권고'],
  en: ['stop the main line', 'stop recommendation'],
  ja: ['メインラインを停止してください', '停止推奨'],
  'zh-CN': ['请通过操作员HMI停止主线', '停线建议'],
  vi: ['dừng dây chuyền chính trên HMI', 'Khuyến nghị dừng'],
}

describe('메인 라인 정지 위험 · 대응 필요 문구', () => {
  it('단계 글자와 종류 이름이 새 문구다 (INSPECTION_IDLE의 정지 권고는 그대로)', () => {
    expect(recommendationStage(risk()).text).toBe('정지 위험 · 대응 필요')
    expect(ALERT_KIND_LABEL.LINE_STOP_RISK).toBe('메인 라인 정지 위험')
    expect(
      recommendationStage({ kind: 'INSPECTION_IDLE', advice: 'STOP', state: 'OPEN' }).text,
    ).toBe('정지 권고')
  })

  for (const lang of Object.keys(EXPECT)) {
    it(`${lang}: 정지 위험 단계·대응 안내·HMI 판단 안내가 나오고 옛 문구는 없다`, async () => {
      await setLanguage(lang)
      const w = mount(LineStopRiskCard, { props: { alert: risk() } })
      try {
        const text = w.text()
        for (const phrase of EXPECT[lang]) expect(text).toContain(phrase)
        for (const phrase of OLD[lang]) expect(text).not.toContain(phrase)
        // 한국어가 아닌 언어에서 한글이 새어 나오지 않는다
        const koreanLeaked = lang !== 'ko' && /[가-힣]/.test(text)
        expect(koreanLeaked).toBe(false)
      } finally {
        w.unmount()
      }
    })
  }

  it('ACK(확인함)와 CLEARED(해소)는 문구에서 섞이지 않는다', async () => {
    for (const lang of ['ko', 'en', 'ja', 'zh-CN', 'vi']) {
      await setLanguage(lang)
      const acked = mount(LineStopRiskCard, {
        props: { alert: risk({ state: 'ACKED', ackedBy: '관리자', ackedAt: 3 }) },
      })
      const cleared = mount(LineStopRiskCard, { props: { alert: risk({ state: 'CLEARED' }) } })
      try {
        // 확인함은 위험이 이어지는 중이므로 '정지 위험' 단계 글자를 그대로 보인다
        expect(acked.get('.stage').text()).toBe(EXPECT[lang][0])
        // 해소는 정지 위험 단계 글자가 아니다
        expect(cleared.get('.stage').text()).not.toBe(EXPECT[lang][0])
      } finally {
        acked.unmount()
        cleared.unmount()
      }
    }
  })

  it('경보 종류 이름(status.alert.kind.LINE_STOP_RISK)도 5개 언어에서 정지 위험으로 바뀌었다', () => {
    const names = Object.fromEntries(
      Object.entries(CATALOGS).map(([lang, c]) => [lang, c['status.alert.kind.LINE_STOP_RISK']]),
    )
    expect(names.ko).toBe('메인 라인 정지 위험')
    expect(names.en).toBe('Main line stop risk')
    expect(names.ja).toBe('メインライン停止リスク')
    expect(names['zh-CN']).toBe('主线停线风险')
    expect(names.vi).toBe('Nguy cơ dừng dây chuyền chính')
    for (const name of Object.values(names))
      expect(name).not.toMatch(/권고|recommendation|推奨|建议|Khuyến nghị/)
  })
})
