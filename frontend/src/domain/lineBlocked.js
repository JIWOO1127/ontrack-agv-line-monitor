// 메인 라인 막힘 경보 묶기. 서버(BasicAlertRules.onLine)는 막힌 구역마다 LINE_BLOCKED를 하나씩 만든다.
// 메인 라인(IN·M1~M5)은 컨베이어 하나로 보므로, 화면에는 이 구역들의 막힘을 경보 하나로 합쳐 보여준다.
// 분기 버퍼(BF)의 막힘은 물류 원인이 달라서 따로 둔다. 순수 함수: 같은 입력이면 같은 결과.

export const MAIN_LINE_ZONES = ['IN', 'M1', 'M2', 'M3', 'M4', 'M5']
export const MAIN_BLOCKED_ID = 'LINE_BLOCKED:MAIN'

export const isMainLineBlocked = (a) =>
  !!a && a.kind === 'LINE_BLOCKED' && MAIN_LINE_ZONES.includes(a.target)

export const MAIN_BLOCKED_TEXT = '메인 라인 막힘'

const SUGGESTIONS = [
  '막힌 구간의 설비·작업자 상태 확인',
  '다음 구역과 BF 점유 확인',
  '필요하면 작업자 HMI에서 라인 정지',
]

const zoneOrder = (a) => MAIN_LINE_ZONES.indexOf(a.target)
const isAcked = (a) => a.state === 'ACKED' || !!a.ackedBy || a.ackedAt != null

/**
 * 3D 구역 태그의 상태 글자. 메인 라인은 컨베이어 하나로 보므로, 막힌 메인 라인 구역(IN·M1~M5)의 태그에는
 * 구역마다 "막힘"을 찍지 않고 비운다. "메인 라인 막힘" 표시는 라인 가운데의 경보 표시 하나가 맡는다.
 * 메인 라인 구역이 아니거나 막히지 않았으면 null (= 평소 상태 글자를 쓴다).
 * stateOf(zoneId) → 구역 상태 문자열
 */
export function mainBlockedTagText(zoneId, stateOf) {
  return MAIN_LINE_ZONES.includes(zoneId) && stateOf(zoneId) === 'BLOCKED' ? '' : null
}

/**
 * 구역별 막힘 경보(parts)를 경보 하나로 합친다.
 * - 열린(해제되지 않은) 구역이 있으면: CRITICAL 하나. 대상은 라인 순서상 첫 구역, 원인은 막힌 구역 전부.
 *   열린 구역을 모두 확인했으면 확인함(ACKED), 하나라도 안 했으면 열림(OPEN).
 * - 열린 구역이 없으면: 이전(prev) 경보를 해제로 바꾼다. 이전 것이 없으면 null.
 */
export function mergeMainLineBlocked(parts, prev) {
  const list = (parts || []).filter(isMainLineBlocked)
  const open = list.filter((a) => a.state !== 'CLEARED').sort((a, b) => zoneOrder(a) - zoneOrder(b))

  if (!open.length) {
    if (!prev || prev.state === 'CLEARED') return prev || null
    const clearedAt = Math.max(0, ...list.map((a) => a.clearedAt ?? 0)) || prev.updatedAt
    return { ...prev, state: 'CLEARED', clearedAt, updatedAt: clearedAt }
  }

  // 막힌 구간 한 줄 + 서버가 붙여 보낸 사유("M5 막힘 (BF 만차)" 등). 서버의 기본 문구("M5 막힘")는 앞 줄이 대신한다
  const span = open.map((a) => a.target).join('·')
  const causes = [`${span} 구간에서 차체가 다음 구역으로 넘어가지 못함`]
  for (const a of open)
    for (const c of a.causes || [])
      if (c !== `${a.target} 막힘` && !causes.includes(c)) causes.push(c)
  const acked = open.every(isAcked)
  const ackedParts = open.filter(isAcked)
  return {
    id: MAIN_BLOCKED_ID,
    kind: 'LINE_BLOCKED',
    level: 'CRITICAL',
    state: acked ? 'ACKED' : 'OPEN',
    title: MAIN_BLOCKED_TEXT,
    target: open[0].target, // 3D 마커를 붙일 구역 (구역 id여야 한다)
    targetLabel: `${span} 구간`, // 화면에 보일 대상
    targetKind: 'ZONE',
    openedAt: Math.min(...open.map((a) => a.openedAt ?? Infinity)),
    updatedAt: Math.max(...open.map((a) => a.updatedAt ?? a.openedAt ?? 0)),
    clearedAt: null,
    marginSec: null,
    marginState: null,
    calc: null,
    causes,
    causeCodes: [],
    suggestions: [...SUGGESTIONS],
    actionCodes: [],
    advice: null,
    nextArrivalSec: null,
    nextBodyNo: null,
    fromCell: null,
    qcvState: null,
    ackedBy: acked ? (ackedParts.find((a) => a.ackedBy)?.ackedBy ?? null) : null,
    ackedAt: acked ? Math.max(0, ...ackedParts.map((a) => a.ackedAt ?? 0)) || null : null,
  }
}
