package com.sfaas3.team3.fms.charge.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.TestWorld.MutableClock;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry.AgvReport;
import com.sfaas3.team3.fms.masterdata.adapter.MasterDataLoader;
import com.sfaas3.team3.fms.masterdata.domain.MasterData;
import com.sfaas3.team3.fms.route.domain.RouteFinder;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** T3-44: 팀 기준정보(`docs/design/master-data`)에서 충전 설정을 읽고, 충전소까지 길이 있는지 본다. */
class ChargeMasterDataTest {
    static final Path DIR = Path.of("..", "docs", "design", "master-data");

    final MasterData md = MasterDataLoader.load(DIR);

    @Test
    void readsLevelsChargersAndAgvZonesFromTheSheet() {
        ChargeSettings s = md.chargeSettings();
        assertEquals(20, s.entryPct());
        assertEquals(80, s.releasePct());
        assertEquals(Set.of("ST-CHA-1", "ST-CHA-2", "ST-CHB-1", "ST-CHB-2"),
                s.chargers().stream().map(ChargeSettings.Charger::stationId).collect(Collectors.toSet()));
        assertEquals("CH-B", md.chargeZoneOfAgv().get("AGV-B01"));
        assertEquals("CH-A", md.chargeZoneOfAgv().get("AGV-P01"));
        assertEquals(6, md.chargeZoneOfAgv().size());
    }

    @Test
    void masterDataBuiltWithoutChargeRowsHasNoChargeSettings() {
        MasterData none = new MasterData(null, java.util.Map.of(), java.util.Map.of(), java.util.Map.of(),
                MasterData.Settings.defaults());
        assertNull(none.chargeSettings());
        assertTrue(none.chargeZoneOfAgv().isEmpty());
    }

    @Test
    void everyChargerIsReachableFromTheAgvWaitingPositionAndFromEachOther() {
        MutableClock clock = new MutableClock(Instant.parse("2026-11-16T01:00:00Z"));
        FleetRegistry fleet = new FleetRegistry(clock, Duration.ofSeconds(5), md.agvs().keySet());
        ChargeRouting routing = new ChargeRouting(md, new RouteFinder(md.graph()), fleet, md.chargeSettings());
        fleet.onReport(new AgvReport("AGV-B01", null, md.nodeOfStation("ST-WAIT-B1").orElseThrow(), false, 50.0, 0, false));
        fleet.onReport(new AgvReport("AGV-P01", null, md.nodeOfStation("ST-WAIT-P1").orElseThrow(), false, 50.0, 0, false));
        for (ChargeSettings.Charger c : md.chargeSettings().chargers()) {
            String agv = c.zoneId().equals("CH-B") ? "AGV-B01" : "AGV-P01";
            OptionalDouble m = routing.meters(agv, c);
            assertTrue(m.isPresent(), agv + " → " + c.stationId() + " 길이 없다");
            List<String> path = routing.path(agv, c.stationId()).orElseThrow();
            assertEquals(md.nodeOfStation(c.stationId()).orElseThrow(), path.get(path.size() - 1));
        }
    }

    @Test
    void bodyAgvCannotReachThePartsChargers() {
        MutableClock clock = new MutableClock(Instant.parse("2026-11-16T01:00:00Z"));
        FleetRegistry fleet = new FleetRegistry(clock, Duration.ofSeconds(5), md.agvs().keySet());
        ChargeRouting routing = new ChargeRouting(md, new RouteFinder(md.graph()), fleet, md.chargeSettings());
        fleet.onReport(new AgvReport("AGV-B01", null, md.nodeOfStation("ST-WAIT-B1").orElseThrow(), false, 50.0, 0, false));
        assertTrue(routing.path("AGV-B01", "ST-CHA-1").isEmpty(), "차체 AGV 통로망으로는 부품 충전소에 못 간다");
    }

    @Test
    void findsTheChargerStationByNode() {
        MutableClock clock = new MutableClock(Instant.parse("2026-11-16T01:00:00Z"));
        FleetRegistry fleet = new FleetRegistry(clock, Duration.ofSeconds(5), md.agvs().keySet());
        ChargeRouting routing = new ChargeRouting(md, new RouteFinder(md.graph()), fleet, md.chargeSettings());
        assertEquals("ST-CHB-1", routing.chargerStationAt("D_CHB1").orElseThrow());
        assertTrue(routing.chargerStationAt("D_KT").isEmpty());
        assertTrue(routing.chargerStationAt(null).isEmpty());
    }
}
