package com.sfaas3.team3.tracking.service;

import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.LineState;
import java.time.Instant;
import java.util.List;

/**
 * 바뀜 표시에서 한 번 꺼낸 묶음 (#1 계획 PR2, D31). 저장 스레드(2-c)가 한 트랜잭션으로 쓴다.
 * 바뀌지 않는 값이다: 목록은 복사해 두고, 안의 상태도 바뀌지 않는 record 다.
 *
 * @param equipments 설비 현재 상태. 키(설비)마다 1행, 꺼낸 순간의 메모리 값
 * @param lines      라인·BF 현재 상태
 * @param agvs       AGV 현재 상태
 * @param events     설비 상태 변화 이력. 합치지 않고 생긴 순서대로(D30)
 */
public record StateBatch(
        List<Marked<EquipmentState>> equipments,
        List<Marked<LineState>> lines,
        List<Marked<AgvStatus>> agvs,
        List<EquipmentEvent> events) {

    public static final StateBatch EMPTY = new StateBatch(List.of(), List.of(), List.of(), List.of());

    public StateBatch {
        equipments = List.copyOf(equipments);
        lines = List.copyOf(lines);
        agvs = List.copyOf(agvs);
        events = List.copyOf(events);
    }

    /** 쓸 것이 하나도 없으면 true. 저장 스레드는 이때 DB를 부르지 않는다(2-c) */
    public boolean isEmpty() {
        return equipments.isEmpty() && lines.isEmpty() && agvs.isEmpty() && events.isEmpty();
    }

    /**
     * 상태 한 행과 그 키가 처음 바뀜으로 표시된 시각.
     * 표시 시각은 저장까지의 지연(save_lat = 커밋 시각 − 처음 표시 시각, D37)과 다시 넣기에 쓴다.
     */
    public record Marked<T>(T value, Instant markedAt) {
    }
}
