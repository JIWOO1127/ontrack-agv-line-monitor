package com.sfaas3.team3.tracking.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.tracking.dto.KitStockResponse;
import com.sfaas3.team3.tracking.repository.TrackingRepository;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.Messages.Msg;
import com.sfaas3.team3.tracking.support.TestMasterData;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class KitSupplyTrackingTest {
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-18T01:00:00Z"), ZoneOffset.UTC);
    private final Messages messages = new Messages(clock);
    private final List<TrackingChange> changes = new ArrayList<>();
    private final TrackingService service = new TrackingService(TestMasterData.basic(), clock,
            TrackingRepository.NONE, List.of(changes::add));

    @Test
    void assignedSupplyAddsInboundAndCompletionClearsItWithoutChangingStock() {
        accept(supply("supply-1", "ASSIGNED", 1, "ST-S2-S", "KIT-S2", 3));
        assertThat(inbound("S2", "KIT-S2")).isEqualTo(3);
        assertThat(service.kitStock("S2", "KIT-S2").orElseThrow().qty()).isEqualTo(6);
        assertThat(kitChanges()).containsExactly(TrackingChange.kitStock("S2", "KIT-S2"));
        accept(supply("supply-1", "COMPLETED", 2, "ST-S2-S", "KIT-S2", 3));
        assertThat(inbound("S2", "KIT-S2")).isZero();
        assertThat(service.kitStock("S2", "KIT-S2").orElseThrow().qty()).isEqualTo(6);
        accept(messages.equipEvent("S2-EQ1", "kit-supplied").with("kit_code", "KIT-S2")
                .with("qty", 3).with("stock", 9));
        assertThat(service.kitStock("S2", "KIT-S2").orElseThrow().qty()).isEqualTo(9);
    }

    @Test
    void sumsOnlyUnfinishedSuppliesForMatchingCellAndKit() {
        accept(supply("one", "ASSIGNED", 1, "ST-S4-S", "KIT-S2", 2));
        accept(supply("two", "BLOCKED", 1, "ST-S4-S", "KIT-S2", 4));
        accept(supply("other-kit", "ASSIGNED", 1, "ST-S4-S", "KIT-S1", 1));
        accept(supply("other-cell", "ASSIGNED", 1, "ST-S2-S", "KIT-S2", 3));
        accept(supply("body", "ASSIGNED", 1, "ST-S4-S", "KIT-S2", 9).with("type", "BODY_TRANSFER"));
        for (String status : List.of("COMPLETED", "FAILED", "CANCELLED")) {
            accept(supply(status, status, 1, "ST-S4-S", "KIT-S2", 9));
        }
        assertThat(inbound("S4", "KIT-S2")).isEqualTo(6);
        assertThat(inbound("S4", "KIT-S1")).isEqualTo(1);
        assertThat(inbound("S2", "KIT-S2")).isEqualTo(3);
        assertThat(service.kitStocks().stream().filter(s -> s.zoneId().equals("S4") && s.kitCode().equals("KIT-S2"))
                .map(KitStockResponse::from).findFirst().orElseThrow().inboundQty()).isEqualTo(6);
    }

    @Test
    void duplicatesAndLowerRevisionsDoNotChangeInboundOrNotify() {
        Msg first = supply("one", "ASSIGNED", 5, "ST-S2-S", "KIT-S2", 3);
        accept(first);
        changes.clear();
        assertThat(service.handle(first.topic(), first.json()).status()).isEqualTo(HandleResult.Status.DUPLICATE);
        Msg older = supply("one", "COMPLETED", 4, "ST-S2-S", "KIT-S2", 3);
        assertThat(service.handle(older.topic(), older.json()).status()).isEqualTo(HandleResult.Status.STALE);
        Msg equalRevision = supply("one", "COMPLETED", 5, "ST-S2-S", "KIT-S2", 9);
        assertThat(service.handle(equalRevision.topic(), equalRevision.json()).status())
                .isEqualTo(HandleResult.Status.STALE);
        assertThat(inbound("S2", "KIT-S2")).isEqualTo(3);
        assertThat(changes).isEmpty();
    }

    @Test
    void destinationOrKitChangeNotifiesBothOldAndNewStock() {
        accept(supply("one", "ASSIGNED", 1, "ST-S2-S", "KIT-S2", 3));
        changes.clear();
        accept(supply("one", "ASSIGNED", 2, "ST-S4-S", "KIT-S1", 2));
        assertThat(inbound("S2", "KIT-S2")).isZero();
        assertThat(inbound("S4", "KIT-S1")).isEqualTo(2);
        assertThat(kitChanges()).containsExactlyInAnyOrder(TrackingChange.kitStock("S2", "KIT-S2"),
                TrackingChange.kitStock("S4", "KIT-S1"));
    }

    @Test
    void unmappedOrAbsentDestinationDoesNotCountOrPreventReceivingTask() {
        accept(supply("unknown", "ASSIGNED", 1, "ST-UNKNOWN", "KIT-S2", 3));
        accept(supply("absent", "ASSIGNED", 1, "ST-S2-S", "KIT-S2", 4).without("to_station"));
        assertThat(inbound("S2", "KIT-S2")).isZero();
        assertThat(kitChanges()).isEmpty();
    }

    private Msg supply(String id, String status, int revision, String station, String kit, int qty) {
        return messages.fmsTask(id, status, revision).with("type", "KIT_SUPPLY")
                .with("to_station", station).with("kit_code", kit).with("qty", qty);
    }

    private void accept(Msg message) {
        assertThat(service.handle(message.topic(), message.json()).status()).isEqualTo(HandleResult.Status.ACCEPTED);
    }

    private int inbound(String zone, String kit) {
        return KitStockResponse.from(service.kitStock(zone, kit).orElseThrow()).inboundQty();
    }

    private List<TrackingChange> kitChanges() {
        return changes.stream().filter(c -> c.kind() == TrackingChange.Kind.KIT_STOCK).toList();
    }
}
