package com.sfaas3.team3.tracking.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.tracking.domain.EquipState;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 현재 상태 저장소 메모리 구현 (decision D-049). Redis 구현도 같은 동작이어야 한다. */
class InMemoryCurrentStateStoreTest {

    private static final Instant T = Instant.parse("2026-11-16T01:00:00Z");

    private final InMemoryCurrentStateStore store = new InMemoryCurrentStateStore();

    @Test
    void 넣은_값을_단건과_전체_목록으로_읽는다() {
        EquipmentState run = EquipmentState.first("S1-PLC1", EquipState.RUN, null, null, T, T);

        store.putEquipment(run);

        assertThat(store.getEquipment("S1-PLC1")).contains(run);
        assertThat(store.allEquipments()).containsExactly(run);
        assertThat(store.getEquipment("S9-EQ9")).isEmpty();
    }

    @Test
    void 같은_ID로_다시_넣으면_덮어쓴다_마지막_수신_시각도_함께() {
        store.putEquipment(EquipmentState.first("S1-PLC1", EquipState.RUN, null, null, T, T));
        EquipmentState later = EquipmentState.first("S1-PLC1", EquipState.FAULT, null, "E01", T, T.plusSeconds(3));

        store.putEquipment(later);

        assertThat(store.allEquipments()).containsExactly(later);
        assertThat(store.getEquipment("S1-PLC1").orElseThrow().lastReceivedAt()).isEqualTo(T.plusSeconds(3));
    }

    @Test
    void 이력은_넣은_뒤에_원본_리스트를_바꿔도_그대로() {
        List<EquipmentEvent> events = new ArrayList<>();
        events.add(new EquipmentEvent("S1-PLC1", null, EquipState.RUN, T, null));

        store.putEquipmentHistory("S1-PLC1", events);
        events.clear();

        assertThat(store.getEquipmentHistory("S1-PLC1")).hasSize(1);
        assertThat(store.getEquipmentHistory("S2-EQ1")).isEmpty();
    }
}
