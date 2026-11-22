package com.sfaas3.team3.fms.park.domain;

import com.sfaas3.team3.fms.route.domain.Route;
import java.util.Optional;

/**
 * T3-ZZZ: 선행 대기에 필요한 길 찾기. 런타임은 기준정보 그래프(RouteFinder)로, 시험은 작은 지도로 만든다(AGENTS.md §5 외부 연결은
 * 인터페이스 뒤에).
 */
public interface PreStageRoutes {
    /** 이 AGV 의 통로망 안에서 from → to 최단 경로. 길이 없거나 노드를 모르면 비어 있다. */
    Optional<Route> find(String agvId, String from, String to);

    /** 셀(구역 ID, 예: S2) → 차체 도킹 노드(예: D_S2). 모르면 비어 있다. */
    Optional<String> dockOf(String cellId);
}
