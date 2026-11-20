package com.sfaas3.team3.alert.service;

import com.sfaas3.team3.alert.domain.AlertNote;
import java.time.Instant;
import java.util.List;

/**
 * ETA_agv→BF: 차체 AGV가 BF 출구에 와서 맨 앞 차를 실을 수 있게 되는 시간 (계약 §4 T_clear의 한쪽).
 * 지금 구현은 "쉬는 차체 AGV 위치 + 구간 거리표"(AgvPositionEtaSource). FMS의 fms/task가 들어오면
 * task의 eta_s를 쓰는 구현으로 바꾼다 (decision D-056).
 */
public interface EtaSource {

    AgvEta etaToBf(Instant now);

    /**
     * @param seconds 남은 시간(초). 올 수 있는 AGV가 없으면 Double.POSITIVE_INFINITY
     * @param agvId   가장 빨리 오는 AGV. 없으면 null
     * @param summary 화면에 보일 설명 (원인 메시지에 넣는다)
     * @param stalledActions 진행 없음 AGV(열린 AGV_STALLED)의 조치. 있으면 "AGV 우선 배정" 대신 이것을 권한다 (T3-75)
     */
    record AgvEta(double seconds, String agvId, String summary, List<AlertNote> stalledActions) {

        public AgvEta {
            stalledActions = List.copyOf(stalledActions);
        }

        public AgvEta(double seconds, String agvId, String summary) {
            this(seconds, agvId, summary, List.of());
        }
    }
}
