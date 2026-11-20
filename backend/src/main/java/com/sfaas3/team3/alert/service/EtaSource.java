package com.sfaas3.team3.alert.service;

import com.sfaas3.team3.alert.domain.AlertNote;
import java.time.Instant;
import java.util.List;

/**
 * ETA_agv→BF: 차체 AGV가 BF 출구에 와서 맨 앞 차를 실을 수 있게 되는 시간 (계약 §4 T_clear의 한쪽).
 * BF 픽업 담당 AGV의 fms/task pickup_eta_s(BfPickupEtaSource, T3-87)가 먼저, 없거나 무효면
 * "쉬는 차체 AGV 위치 + 구간 거리표"(AgvPositionEtaSource, decision D-056). eta_s(최종 배송 완료)는 쓰지 않는다.
 */
public interface EtaSource {

    AgvEta etaToBf(Instant now);

    /**
     * @param seconds 남은 시간(초). 올 수 있는 AGV가 없으면 Double.POSITIVE_INFINITY
     * @param agvId   가장 빨리 오는 AGV. 없으면 null
     * @param summary 화면에 보일 설명 (원인 메시지에 넣는다)
     * @param stalledActions 진행 없음 AGV(열린 AGV_STALLED)의 조치. 정지 권고의 AGV 쪽 조치는 이것뿐이다 (T3-75, T3-88)
     * @param kind    이 시간이 어디서 왔나 (T3-87). AGV 배정 조치를 없앤 뒤(T3-88) 조치에는 쓰지 않는다
     * @param unknown 모르는 AGV(통신 끊김·받은 적 없음·작업 여부 모름·위치 모름·담당 ETA 무효)가 있는지.
     *                seconds가 무한대인데 이것이 true면 "올 AGV가 없다"를 확정할 수 없다 (T3-87 4번 UNKNOWN).
     *                통신 끊김 AGV는 후보로 쓰지 않지만 확정 불가 근거도 아니다(승재 11/20)
     */
    record AgvEta(double seconds, String agvId, String summary, List<AlertNote> stalledActions, Kind kind,
                  boolean unknown) {

        public AgvEta {
            stalledActions = List.copyOf(stalledActions);
        }

        public AgvEta(double seconds, String agvId, String summary, List<AlertNote> stalledActions, Kind kind) {
            this(seconds, agvId, summary, stalledActions, kind, false);
        }

        /** 쉬는 AGV 계산의 모양: AGV가 있으면 IDLE, 없으면 NONE */
        public AgvEta(double seconds, String agvId, String summary, List<AlertNote> stalledActions) {
            this(seconds, agvId, summary, stalledActions, agvId == null ? Kind.NONE : Kind.IDLE);
        }

        public AgvEta(double seconds, String agvId, String summary) {
            this(seconds, agvId, summary, List.of());
        }
    }

    /**
     * PICKUP: BF 픽업 담당 AGV가 오고 있다. IDLE: 쉬는 차체 AGV가 있다(배정은 FMS가 정한다).
     * NONE: 올 수 있는 AGV가 없다.
     */
    enum Kind { PICKUP, IDLE, NONE }
}
