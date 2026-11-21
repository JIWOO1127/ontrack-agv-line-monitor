package com.sfaas3.team3.alert.service;

import com.sfaas3.team3.alert.domain.Alert;
import com.sfaas3.team3.alert.domain.AlertLevel;
import com.sfaas3.team3.alert.domain.AlertSettings;
import com.sfaas3.team3.alert.domain.AlertType;
import com.sfaas3.team3.alert.domain.MarginState;
import com.sfaas3.team3.alert.domain.TargetKind;
import com.sfaas3.team3.alert.domain.WorstMoment;
import java.time.Instant;
import java.util.Optional;

/**
 * 메인 라인 정지 권고(LINE_STOP_RISK)의 열기·단계·해제 (계약 §4, decision D-057).
 *
 * - 열기: 여유 < 주의 기준 → WARNING, 여유 < 정지 권고 기준 → CRITICAL
 * - 열린 동안: 여유가 주의 기준보다 작으면 단계를 여유에 맞춘다. 주의 기준 이상이면 단계를 그대로 둔다(깜빡임 방지)
 * - 해제: 여유 ≥ 해제 기준인 상태가 clearHold 동안 이어지면 해제. 중간에 떨어지면 다시 센다
 * - M5·BF가 실제로 막히면 권고를 해제한다(LINE_BLOCKED 경보가 대신한다)
 * - 계산할 수 없으면(BF 상태 모름) 아무것도 바꾸지 않고 해제 시간도 다시 센다
 * - 판단 불가(UNKNOWN, AGV 쪽 모름): 새로 열면 WARNING, 열려 있으면 단계 유지(CRITICAL을 낮추지 않음), 해제하지 않고
 *   해제 시간도 다시 센다 (T3-87 4번). 경보 확인(ACK)은 이 규칙을 바꾸지 않는다
 * 판정 스레드 하나에서만 부른다(해제 대기 시각을 필드로 들고 있다).
 */
public class LineStopRiskJudge {

    private final AlertSettings settings;
    private final Alert.Key key;
    private Instant clearCandidateSince;

    public LineStopRiskJudge(AlertSettings settings, String bfZone) {
        this.settings = settings;
        this.key = new Alert.Key(AlertType.LINE_STOP_RISK, TargetKind.ZONE, bfZone);
    }

    public Alert.Key key() {
        return key;
    }

    /**
     * @param current 지금 열려 있는 권고(없으면 null)
     * @param result  이번 계산 결과(계산할 수 없으면 null)
     * @return 바뀐 권고(열림·갱신·해제). 바뀐 것이 없으면 empty
     */
    public Optional<Alert> judge(Alert current, MarginResult result, boolean lineBlocked, Instant now) {
        if (lineBlocked) {
            clearCandidateSince = null;
            return current == null ? Optional.empty() : Optional.of(current.clear(now));
        }
        if (result == null) {
            clearCandidateSince = null;
            return Optional.empty();
        }
        result = withWorst(current, result, now); // 경보마다 가장 위험했던 순간을 이어서 들고 간다 (T3-100)
        if (result.calc().state() == MarginState.UNKNOWN) {
            return unknown(current, result, now);
        }
        double margin = result.calc().margin();
        Integer marginS = Double.isInfinite(margin) ? null : (int) Math.floor(margin);

        if (current == null) {
            clearCandidateSince = null;
            if (margin < settings.warnBelow()) {
                return Optional.of(Alert.open(key, levelOf(margin), marginS, result.calc(), result.causes(),
                        result.actions(), now));
            }
            return Optional.empty();
        }

        if (margin >= settings.clearAtOrAbove()) {
            if (clearCandidateSince == null) {
                clearCandidateSince = now;
            }
            if (!now.isBefore(clearCandidateSince.plus(settings.clearHold()))) {
                clearCandidateSince = null;
                return Optional.of(current.clear(now));
            }
        } else {
            clearCandidateSince = null; // 해제 기준 밑으로 떨어지면 다시 센다
        }
        AlertLevel level = margin < settings.warnBelow() ? levelOf(margin) : current.level();
        Alert next = current.update(level, marginS, result.calc(), result.causes(), result.actions(), now);
        return next == current ? Optional.empty() : Optional.of(next);
    }

    /**
     * 판단 불가(UNKNOWN, T3-87 4번). 자료가 빠졌다는 이유만으로 단계를 낮추거나 해제하지 않는다.
     * 새로 열면 WARNING(근거 없이 정지를 권하지 않음), 열려 있으면 단계를 그대로 둔다(CRITICAL 유지).
     * 모르는 상태는 안전 근거가 아니므로 해제 대기를 끊는다. 해제는 유효 데이터로 기존 조건을 다시 채워야 한다.
     */
    private Optional<Alert> unknown(Alert current, MarginResult result, Instant now) {
        clearCandidateSince = null;
        if (current == null) {
            return Optional.of(Alert.open(key, AlertLevel.WARNING, null, result.calc(), result.causes(),
                    result.actions(), now));
        }
        Alert next = current.update(current.level(), null, result.calc(), result.causes(), result.actions(), now);
        return next == current ? Optional.empty() : Optional.of(next);
    }

    /**
     * 이번 계산 값에 가장 위험했던 순간을 붙인다. 열린 경보가 있으면 그 경보의 worst에서 이어 가고, 없으면 새로 시작한다.
     * 경보를 열지 않는 계산이면 붙인 값은 버려진다. 해제(clear)는 마지막 calc를 그대로 두므로 worst가 남는다.
     */
    private static MarginResult withWorst(Alert current, MarginResult result, Instant now) {
        WorstMoment before = current == null || current.calc() == null ? null : current.calc().worst();
        WorstMoment after = WorstMoment.next(before, result.calc(), result.causes(), now);
        return new MarginResult(result.calc().withWorst(after), result.causes(), result.actions());
    }

    private AlertLevel levelOf(double margin) {
        return margin < settings.criticalBelow() ? AlertLevel.CRITICAL : AlertLevel.WARNING;
    }
}
