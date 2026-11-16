package com.sfaas3.team3.alert.service;

import com.sfaas3.team3.alert.domain.Alert;
import com.sfaas3.team3.alert.domain.AlertLevel;
import com.sfaas3.team3.alert.domain.AlertSettings;
import com.sfaas3.team3.alert.domain.AlertType;
import com.sfaas3.team3.alert.domain.TargetKind;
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

    private AlertLevel levelOf(double margin) {
        return margin < settings.criticalBelow() ? AlertLevel.CRITICAL : AlertLevel.WARNING;
    }
}
