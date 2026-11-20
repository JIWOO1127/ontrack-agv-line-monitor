package com.sfaas3.team3.tracking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.sfaas3.team3.tracking.domain.EquipState;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.MasterData;
import com.sfaas3.team3.tracking.repository.JsonMasterDataProvider;
import com.sfaas3.team3.tracking.repository.TrackingRepository;
import com.sfaas3.team3.tracking.repository.TrackingSnapshot;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.MutableClock;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;

class ChargerCommunicationTest {
    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-20T01:00:00Z"));
    private final MasterData master = new JsonMasterDataProvider(Path.of("..", "docs", "design", "master-data")).load();

    @Test
    void charger_does_not_become_lost_but_regular_equipment_does() {
        TrackingService service = new TrackingService(master, clock);
        Messages messages = new Messages(clock);
        for (String id : List.of("CHA-EQ1", "CHB-EQ1", "S1-EQ1")) {
            var message = messages.equipStatus(id, "IDLE");
            assertThat(service.handle(message.topic(), message.json()).status()).isEqualTo(HandleResult.Status.ACCEPTED);
        }
        clock.advance(Duration.ofSeconds(10));
        service.checkCommLost();
        service.checkCommLost();
        assertThat(service.equipmentHistory("CHA-EQ1")).noneMatch(e -> e.to() == EquipState.COMM_LOST);
        assertThat(service.equipmentHistory("CHB-EQ1")).noneMatch(e -> e.to() == EquipState.COMM_LOST);
        assertThat(service.equipment("S1-EQ1").orElseThrow().state()).isEqualTo(EquipState.COMM_LOST);
        assertThat(new TrackingQueryService(service).equipment("CHA-EQ1").state()).isNull();
        assertThat(new TrackingQueryService(service).equipment("CHA-EQ1").commMonitored()).isFalse();
        assertThat(new TrackingQueryService(service).equipment("S1-EQ1").commMonitored()).isTrue();
    }

    @Test
    void restored_charger_lost_state_is_not_exposed_as_current_status_and_history_is_preserved() {
        var lost = EquipmentState.first("CHA-EQ1", EquipState.IDLE, null, null, clock.instant(), clock.instant())
                .commLost(clock.instant());
        var event = new EquipmentEvent("CHA-EQ1", EquipState.IDLE, EquipState.COMM_LOST, clock.instant(), null);
        TrackingRepository repository = mock(TrackingRepository.class, CALLS_REAL_METHODS);
        when(repository.loadAll()).thenReturn(new TrackingSnapshot(List.of(lost), List.of(event), List.of(), List.of(), List.of()));
        TrackingService service = new TrackingService(master, clock, repository, List.of());
        service.restore();
        service.checkCommLost();
        // 재시작은 새 메모리 상태 저장소를 사용한다. 기존 DB 이력은 다시 써서 늘리지 않는다.
        service = new TrackingService(master, clock, repository, List.of());
        service.restore();
        var response = new TrackingQueryService(service).equipment("CHA-EQ1");
        assertThat(response.state()).isNull();
        assertThat(response.lastReceivedAt()).isNull();
        assertThat(response.commMonitored()).isFalse();
        assertThat(tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(response))
                .contains("\"comm_monitored\":false");
        assertThat(response.recentEvents()).hasSize(1);
        assertThat(service.equipmentHistory("CHA-EQ1")).containsExactly(event);
        verify(repository, never()).saveEquipment(any(), any());
    }

    @Test
    void master_reload_excludes_existing_lost_charger_without_changing_normal_equipment() {
        MasterData legacy = new MasterData(master.equipIds(), master.zoneIds(), master.agvIds(), master.specCodes(),
                master.kitCodes(), master.steps(), master.commLostAfter(), master.equipZones(),
                master.kitPolicies(), master.stationZones());
        List<TrackingChange> changes = new ArrayList<>();
        TrackingService service = new TrackingService(legacy, clock, TrackingRepository.NONE, List.of(changes::add));
        Messages messages = new Messages(clock);
        for (String id : List.of("CHA-EQ1", "S1-EQ1")) {
            var message = messages.equipStatus(id, "IDLE");
            service.handle(message.topic(), message.json());
        }
        clock.advance(Duration.ofSeconds(10));
        service.checkCommLost();
        assertThat(service.equipment("CHA-EQ1").orElseThrow().state()).isEqualTo(EquipState.COMM_LOST);
        changes.clear();
        service.reloadMasterData(master);
        service.reloadMasterData(master);
        service.checkCommLost();
        var query = new TrackingQueryService(service);
        assertThat(query.equipment("CHA-EQ1").commMonitored()).isFalse();
        assertThat(query.equipment("CHA-EQ1").state()).isNull();
        assertThat(query.equipment("S1-EQ1").state()).isEqualTo("COMM_LOST");
        assertThat(service.equipmentHistory("CHA-EQ1")).hasSize(2);
        assertThat(changes).extracting(TrackingChange::id).containsExactlyInAnyOrder("CHA-EQ1", "CHB-EQ1");
    }
}
