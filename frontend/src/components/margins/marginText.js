// 여유시간 분석 페이지(T3-107) 공용 글자: 초·길이·횟수·원인 이름·구간 번호. 화면 언어 5개(useControlLocale)
import { useControlLocale } from '@/domain/controlLocale'
import { PRIMARY_CAUSE_LABEL } from '@/components/control/marginTrend'
import { uiText } from '@/components/control/displayText'
import { hms } from '@/components/control/format'

const { t } = useControlLocale()
const pad = (n) => String(n).padStart(2, '0')

// 결정 원인 7종 순서(기준정보 문구 순서 그대로)와 색(tokens.css 식별색·경보색에서 고름)
export const CAUSE_ORDER = Object.keys(PRIMARY_CAUSE_LABEL)
export const CAUSE_COLOR = {
  CELL_FULL: 'var(--agv-part)',
  CELL_FAULT: 'var(--agv-body)',
  KIT_SHORTAGE: 'var(--part-seat)',
  AGV_SHORTAGE: 'var(--part-cargo)',
  AGV_STALLED: 'var(--warning)',
  AGV_COMM_LOST: 'var(--part-wav)',
  UNKNOWN: 'var(--unknown)',
}

export const causeText = (code) => uiText(PRIMARY_CAUSE_LABEL[code] ?? PRIMARY_CAUSE_LABEL.UNKNOWN)

/** 초 → '−30초' (음수는 긴 빼기표) */
export function secText(v) {
  const n = `${v < 0 ? '−' : ''}${Math.abs(Math.round(v))}`
  return t(`${n}초`, `${n} s`, `${n}秒`, `${n}秒`, `${n} giây`)
}

/** 구간 최저 여유: 비움 불가면 '비움 불가' */
export const minMarginText = (iv) => (iv.cannotClear ? uiText('비움 불가') : secText(iv.minMarginS))

/** 길이(초) → '15초' · '6분 40초' · '1시간 05분' */
export function durText(sec) {
  const s = Math.max(0, Math.round(sec))
  const h = Math.floor(s / 3600)
  const m = Math.floor((s % 3600) / 60)
  const r = s % 60
  if (h)
    return t(
      `${h}시간 ${pad(m)}분`,
      `${h} h ${pad(m)} min`,
      `${h}時間${pad(m)}分`,
      `${h}小时${pad(m)}分`,
      `${h} giờ ${pad(m)} phút`,
    )
  if (m)
    return t(
      `${m}분 ${pad(r)}초`,
      `${m} min ${pad(r)} s`,
      `${m}分${pad(r)}秒`,
      `${m}分${pad(r)}秒`,
      `${m} phút ${pad(r)} giây`,
    )
  return t(`${r}초`, `${r} s`, `${r}秒`, `${r}秒`, `${r} giây`)
}

export const countText = (n) => t(`${n}회`, `${n}×`, `${n}回`, `${n}次`, `${n} lần`)

/** 구간 번호 → ①~⑳, 그 뒤는 (21) */
export const circled = (no) => (no >= 1 && no <= 20 ? String.fromCodePoint(0x245f + no) : `(${no})`)

export const stopRiskName = (no) =>
  `${t('정지 위험', 'Stop risk', '停止リスク', '停线风险', 'Nguy cơ dừng')} ${circled(no)}`

export { hms }
