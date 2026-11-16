package com.sfaas3.team3.alert.service;

import com.sfaas3.team3.alert.domain.Alert;
import com.sfaas3.team3.alert.domain.AlertLevel;
import com.sfaas3.team3.alert.domain.AlertNote;
import com.sfaas3.team3.alert.domain.AlertSettings;
import com.sfaas3.team3.alert.domain.AlertType;
import com.sfaas3.team3.alert.domain.TargetKind;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 검사 라인 대기 정지 권고 (S17, 계약 §4 "검사 라인 대기 정지 권고"). **1차는 자리만 둔다** (decision D-060).
 * 기준값(운영 기준 "검사 라인 대기 정지 기준", "검사 라인 재가동 여유")이 "결정 필요"면 계산하지 않고 로그를 한 번 남긴다.
 * 다음 차 도착 예상은 NextArrivalEstimator가 맡는다. 지금 구현은 "아직 모름"뿐이다.
 */
public class InspectionIdleJudge {

    private static final Logger log = LoggerFactory.getLogger(InspectionIdleJudge.class);

    /** 검사 라인에 다음 차가 도착할 때까지의 예상 시간(초). 모르면 empty */
    @FunctionalInterface
    public interface NextArrivalEstimator {
        OptionalDouble nextArrivalSeconds(Instant now);

        NextArrivalEstimator NOT_YET = now -> OptionalDouble.empty();
    }

    private final AlertSettings settings;
    private final NextArrivalEstimator estimator;
    private final Alert.Key key;
    private boolean loggedMissing;

    /** @param inverterEquipId 권고 대상 = 검사 라인 인버터(Q-CV1). 권고를 본 사람이 이 설비를 멈춘다 */
    public InspectionIdleJudge(AlertSettings settings, NextArrivalEstimator estimator, String inverterEquipId) {
        this.settings = settings;
        this.estimator = estimator;
        this.key = new Alert.Key(AlertType.INSPECTION_IDLE, TargetKind.EQUIPMENT, inverterEquipId);
    }

    public Alert.Key key() {
        return key;
    }

    public Optional<Alert> judge(Alert current, Instant now) {
        if (settings.inspectionIdleStop() == null || settings.inspectionRestartMargin() == null) {
            if (!loggedMissing) {
                log.info("검사 라인 대기 권고: 기준값이 '결정 필요'라 계산하지 않음 (운영 기준 시트, 11/17 확인)");
                loggedMissing = true;
            }
            return Optional.empty();
        }
        OptionalDouble arrival = estimator.nextArrivalSeconds(now);
        if (arrival.isEmpty()) {
            return Optional.empty();
        }
        double seconds = arrival.getAsDouble();
        if (current == null && seconds > settings.inspectionIdleStop()) {
            return Optional.of(Alert.open(key, AlertLevel.WARNING, null, null,
                    List.of(new AlertNote(AlertType.INSPECTION_IDLE.name(),
                            "다음 차 도착까지 약 " + Math.round(seconds) + "초")), List.of(), now));
        }
        if (current != null && seconds <= settings.inspectionRestartMargin()) {
            return Optional.of(current.clear(now)); // 재가동 권고 = 정지 권고 해제
        }
        return Optional.empty();
    }
}
