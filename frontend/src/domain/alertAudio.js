const LEVEL_RANK = { WARNING: 1, CRITICAL: 2 }

export function audibleAlert(alert, previous, highestById) {
  const rank = LEVEL_RANK[alert.level] ?? 0
  const previousRank = Math.max(highestById.get(alert.id) ?? 0, LEVEL_RANK[previous?.level] ?? 0)
  highestById.set(alert.id, Math.max(rank, previousRank))
  return alert.state === 'OPEN' && rank > previousRank
}

// 자동 낭독 대상 경보 (서버 AlertBriefingService가 문구를 만드는 종류와 같다)
const NARRATED_KINDS = [
  'LINE_STOP_RISK',
  'INSPECTION_IDLE',
  'LINE_BLOCKED',
  'EQUIP_FAULT',
  'INV_TRIP',
]
const COMM_LOST_TARGETS = ['AGV', 'EQUIPMENT', 'ZONE']

export function isNarratedAlert(alert) {
  if (alert.kind === 'COMM_LOST') return COMM_LOST_TARGETS.includes(alert.targetKind)
  return NARRATED_KINDS.includes(alert.kind)
}

export function playAlertTone(context, level) {
  const critical = level === 'CRITICAL'
  const frequencies = critical ? [880, 660] : [440]
  frequencies.forEach((frequency, index) => {
    const start = context.currentTime + index * 0.19
    const oscillator = context.createOscillator()
    const gain = context.createGain()
    oscillator.frequency.value = frequency
    gain.gain.setValueAtTime(0.12, start)
    gain.gain.exponentialRampToValueAtTime(0.001, start + 0.16)
    oscillator.connect(gain)
    gain.connect(context.destination)
    oscillator.onended = () => {
      oscillator.disconnect()
      gain.disconnect()
    }
    oscillator.start(start)
    oscillator.stop(start + 0.16)
  })
}
