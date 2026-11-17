package com.sfaas3.team3.fms.route.domain;

import java.util.List;

/**
 * 지나갈 노드 목록과 총 길이(m).
 *
 * @param offsetsM 각 노드까지 출발지에서 잰 누적 거리(m). {@code nodePath} 와 같은 길이. 모르면 빈 목록
 */
public record Route(List<String> nodePath, double lengthM, List<Double> offsetsM) {
    public Route {
        nodePath = List.copyOf(nodePath);
        offsetsM = List.copyOf(offsetsM);
    }

    public Route(List<String> nodePath, double lengthM) {
        this(nodePath, lengthM, List.of());
    }
}
