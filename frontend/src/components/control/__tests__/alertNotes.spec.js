import { afterEach, describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import { mapAlert } from '@/api/mappers'
import { useControlLocale } from '@/domain/controlLocale'
import { localizeAlertNote, localizeAlertNotes } from '../displayText'
import AlertPanel from '../AlertPanel.vue'
import { NOTES } from './alertNoteSamples'

const { setLanguage } = useControlLocale()
afterEach(() => setLanguage('ko', { translate: false }))

// docs/api/alerts.md의 AGV 통신 끊김 예 (서버 응답 그대로)
const agvLoss = mapAlert({
  id: 31,
  type: 'COMM_LOST',
  level: 'WARNING',
  status: 'OPEN',
  target: 'AGV-B01',
  target_kind: 'AGV',
  causes: [
    { code: 'COMM_LOST', message: 'AGV-B01 신호 없음 · 서버 마지막 수신 18:00:01' },
    { code: 'AGV_LAST_NODE', message: '끊기기 직전 위치: 노드 N-BF-OUT' },
    {
      code: 'AGV_TRANSFER',
      message:
        '끊기기 직전 작업: 운반 중 T-000123 · 단계 TO_DROPOFF · 남은 노드 2 · 작업 차체 PV5-261116-0003',
    },
    { code: 'AGV_LOAD', message: '끊기기 직전 적재(AGV 보고): 차체 PV5-261116-0003' },
  ],
  actions: [
    {
      code: 'FIELD_CHECK',
      message:
        '현장 확인 필요: AGV-B01을(를) 노드 N-BF-OUT 부근에서 확인 · 작업 T-000123 운반 상태와 차체 적재 확인',
    },
  ],
  opened_at: '2026-11-16T18:00:06+09:00',
  updated_at: '2026-11-16T18:00:06+09:00',
})

const HANGUL = /[가-힣]/

describe('alert note localization', () => {
  it.each(['en', 'ja', 'zh-CN', 'vi'])(
    'translates every server cause and action code into %s and keeps identifiers',
    async (locale) => {
      await setLanguage(locale, { translate: false })
      for (const [code, text, kept] of NOTES) {
        const localized = localizeAlertNote(text, code)
        // 운영자·설비가 보낸 정지 사유만 원문으로 남는다
        const translatable = localized.replace('(작업자 정지)', '')
        expect(translatable).not.toMatch(HANGUL)
        for (const value of kept) expect(localized).toContain(value)
      }
    },
  )

  it('keeps the Korean source text in Korean', () => {
    for (const [code, text] of NOTES) expect(localizeAlertNote(text, code)).toBe(text)
  })

  it('shows the original text for messages it cannot recognize', async () => {
    await setLanguage('vi', { translate: false })
    expect(localizeAlertNote('운영자가 적은 메모', 'KIT_SHORTAGE')).toBe('운영자가 적은 메모')
    expect(localizeAlertNote('M1-EQ1 신호 없음; 재시작', 'COMM_LOST')).toBe(
      'M1-EQ1 신호 없음; 재시작',
    )
  })

  it('keeps note params through the mapper and renders them without parsing the message', async () => {
    const alert = mapAlert({
      id: 5,
      type: 'LINE_STOP_RISK',
      causes: [
        {
          code: 'CELL_FULL',
          message: '사람이 쓴 다른 문장',
          params: { body_no: 'PV5-9', cell_id: 'S2', seconds: 12, faults: '' },
        },
      ],
      actions: [
        { code: 'USE_S4', message: 'S4(유연 셀) 대체 투입', params: { cell_id: 'S4' } },
        'plain text',
      ],
    })
    expect(alert.causeNoteParams).toEqual([
      { body_no: 'PV5-9', cell_id: 'S2', seconds: 12, faults: '' },
    ])
    expect(alert.actionNoteParams).toEqual([{ cell_id: 'S4' }, null])
    await setLanguage('ja', { translate: false })
    expect(localizeAlertNotes(alert.causes, alert.causeNoteCodes, alert.causeNoteParams)).toEqual([
      'BF先頭 PV5-9 の目的セル S2 は作業中、残り12秒',
    ])
    expect(
      localizeAlertNotes(alert.suggestions, alert.actionNoteCodes, alert.actionNoteParams),
    ).toEqual(['S4（フレキシブルセル）で代替投入', 'plain text'])
  })

  it('uses note codes kept in order by the mapper', async () => {
    expect(agvLoss.causeNoteCodes).toEqual([
      'COMM_LOST',
      'AGV_LAST_NODE',
      'AGV_TRANSFER',
      'AGV_LOAD',
    ])
    await setLanguage('vi', { translate: false })
    expect(localizeAlertNotes(agvLoss.causes, agvLoss.causeNoteCodes)).toEqual([
      'Không có tín hiệu từ AGV-B01 · Máy chủ nhận lần cuối 18:00:01',
      'Vị trí trước khi mất kết nối: nút N-BF-OUT',
      'Tác vụ trước khi mất kết nối: đang vận chuyển T-000123 · giai đoạn TO_DROPOFF · số nút còn lại 2 · thân xe của tác vụ PV5-261116-0003',
      'Hàng chở trước khi mất kết nối (AGV báo): thân xe PV5-261116-0003',
    ])
    await setLanguage('en', { translate: false })
    expect(localizeAlertNotes(agvLoss.suggestions, agvLoss.actionNoteCodes)).toEqual([
      'On-site check required: check AGV-B01 near node N-BF-OUT · check transport status of task T-000123 and the body load',
    ])
  })

  it('shows the title, causes, and actions of an AGV loss in each language on the control panel', async () => {
    const panel = mount(AlertPanel, { props: { alerts: [agvLoss] } })
    try {
      // T3-76: AGV 통신 끊김은 일반 경보 줄이 아니라 맨 위 AGV 칸 카드(issue-card)에 보인다. 원인 줄 이름은 '이유'
      const expected = {
        en: ['Communication lost', 'Reason', 'Last known position: node N-BF-OUT'],
        ja: ['通信切断', '理由', '切断直前の位置：ノード N-BF-OUT'],
        'zh-CN': ['通信中断', '原因', '断开前位置：节点 N-BF-OUT'],
        vi: ['Mất kết nối', 'Lý do', 'Vị trí trước khi mất kết nối: nút N-BF-OUT'],
      }
      for (const [locale, texts] of Object.entries(expected)) {
        await setLanguage(locale, { translate: false })
        const text = panel.get('[data-test="issue-card"]').text()
        for (const value of texts) expect(text).toContain(value)
        expect(text).toContain('T-000123')
        expect(text).not.toMatch(HANGUL)
      }
    } finally {
      panel.unmount()
    }
  })
})
