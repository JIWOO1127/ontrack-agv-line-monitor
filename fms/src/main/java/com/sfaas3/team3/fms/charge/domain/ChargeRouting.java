package com.sfaas3.team3.fms.charge.domain;

import com.sfaas3.team3.fms.charge.domain.ChargeSettings.Charger;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry;
import com.sfaas3.team3.fms.masterdata.domain.MasterData;
import com.sfaas3.team3.fms.route.domain.Route;
import com.sfaas3.team3.fms.route.domain.RouteException;
import com.sfaas3.team3.fms.route.domain.RouteFinder;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;

/**
 * AGV 의 현재 노드에서 충전소까지 길(그 AGV 의 통로망 안에서)과 거리를 준다. 충전 관리에 거리 함수로 주입한다.
 * 순수 Java. 갈 수 없거나 위치를 모르면 empty.
 */
public final class ChargeRouting implements ChargerPool.Distance {
    private final MasterData md;
    private final RouteFinder routes;
    private final FleetRegistry fleet;
    private final ChargeSettings settings;

    public ChargeRouting(MasterData md, RouteFinder routes, FleetRegistry fleet, ChargeSettings settings) {
        this.md = md;
        this.routes = routes;
        this.fleet = fleet;
        this.settings = settings;
    }

    private Optional<Route> route(String agvId, String stationId) {
        var profile = md.agvs().get(agvId);
        var snap = fleet.snapshot(agvId);
        Optional<String> to = md.nodeOfStation(stationId);
        if (profile == null || snap.isEmpty() || snap.get().lastNodeId() == null || to.isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.of(routes.find(snap.get().lastNodeId(), to.get(), profile.network()));
        } catch (RouteException e) {
            return Optional.empty();
        }
    }

    @Override
    public OptionalDouble meters(String agvId, Charger charger) {
        return route(agvId, charger.stationId()).map(r -> OptionalDouble.of(r.lengthM())).orElse(OptionalDouble.empty());
    }

    /** 현재 노드에서 그 충전소 노드까지 노드 목록(현재 노드 포함). */
    public Optional<List<String>> path(String agvId, String stationId) {
        return route(agvId, stationId).map(Route::nodePath);
    }

    /** 그 노드가 충전기 자리의 노드이면 그 스테이션 ID. */
    public Optional<String> chargerStationAt(String nodeId) {
        if (nodeId == null) {
            return Optional.empty();
        }
        return settings.chargers().stream().map(Charger::stationId)
                .filter(id -> md.nodeOfStation(id).filter(nodeId::equals).isPresent()).findFirst();
    }
}
