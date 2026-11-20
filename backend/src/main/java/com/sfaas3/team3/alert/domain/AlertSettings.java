package com.sfaas3.team3.alert.domain;

import java.time.Duration;

/**
 * M9 기준값. 기준정보 운영 기준 시트(settings)에서 읽는다. 코드에 숫자를 두지 않는다.
 * clearHold만 시트에 행이 없어 설정(application.yml)에서 받는다 (decision D-057).
 *
 * @param takt                    정격 택트(초)
 * @param bfCapacity              BF 버퍼 칸 수. 라인 상태에 capacity가 없을 때 쓴다
 * @param warnBelow               정지 권고 주의 기준: 여유가 이보다 작으면 WARNING
 * @param criticalBelow           정지 권고 기준: 여유가 이보다 작으면 CRITICAL
 * @param clearAtOrAbove          정지 권고 해제 기준: 여유가 이 이상인 상태가 clearHold 동안 이어지면 해제
 * @param judgePeriod             정지 권고 판정 주기
 * @param chargeEntryPct          충전 진입 기준(%). 이보다 낮은 AGV는 쉬고 있어도 배정할 수 없다고 본다
 * @param inspectionIdleStop      검사 라인 대기 정지 기준(초). "결정 필요"면 null
 * @param inspectionRestartMargin 검사 라인 재가동 여유(초). "결정 필요"면 null
 * @param commLostAfter           통신 끊김 판정 시간. 재시작 뒤 차체 AGV state를 이만큼까지 기다린다 (decision D-065)
 * @param agvStallAfter           AGV 진행 없음 판정 시간. 작업 중 AGV가 이만큼 서 있으면 AGV_STALLED (T3-75)
 */
public record AlertSettings(
        double takt,
        int bfCapacity,
        double warnBelow,
        double criticalBelow,
        double clearAtOrAbove,
        Duration judgePeriod,
        Duration clearHold,
        double chargeEntryPct,
        Double inspectionIdleStop,
        Double inspectionRestartMargin,
        Duration commLostAfter, // 운영 기준 "통신 끊김 판정 시간". 재시작 뒤 AGV state를 기다리는 최대 시간 (D-065)
        Duration agvStallAfter) { // 운영 기준 "AGV 진행 없음 판정 시간". 행이 없으면 기본 20초 (T3-75)
}
