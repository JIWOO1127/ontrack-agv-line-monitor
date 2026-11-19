package com.sfaas3.team3.tracking.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.common.realtime.RealtimeChannels;
import com.sfaas3.team3.common.realtime.RealtimePublisher;
import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipState;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.LineState;
import com.sfaas3.team3.tracking.domain.Vehicle;
import com.sfaas3.team3.tracking.domain.WorkOrderEvent;
import com.sfaas3.team3.tracking.dto.AgvResponse;
import com.sfaas3.team3.tracking.dto.EquipmentResponse;
import com.sfaas3.team3.tracking.dto.KitStockResponse;
import com.sfaas3.team3.tracking.dto.TaskResponse;
import com.sfaas3.team3.tracking.dto.VehicleResponse;
import com.sfaas3.team3.tracking.dto.ZoneResponse;
import com.sfaas3.team3.tracking.repository.TrackingRepository;
import com.sfaas3.team3.tracking.repository.TrackingSnapshot;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.Messages.Msg;
import com.sfaas3.team3.tracking.support.MutableClock;
import com.sfaas3.team3.tracking.support.TestMasterData;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * M8 변경 알림(TrackingListener) → 채널별 실시간 전송 (decision D-050, D-051).
 * 전송은 가짜 RealtimePublisher가 받아 적는다. 시간은 MutableClock.
 */
class RealtimeTrackingListenerTest {

    private static final Instant T0 = Instant.parse("2026-11-16T01:00:00Z");

    private final MutableClock clock = new MutableClock(T0);
    private final Messages msg = new Messages(clock);
    private final List<Sent> sent = new ArrayList<>();
    private final RealtimePublisher publisher = (channel, message) -> sent.add(new Sent(channel, message));

    private TrackingService tracking;
    private TrackingQueryService query;
    private RealtimeTrackingListener listener;

    record Sent(String channel, Object message) {
    }

    private void start(TrackingRepository repository) {
        // 리스너는 조회 서비스를 알림이 올 때 꺼낸다(Spring에서는 순환 참조를 피하려고). 여기서는 필드로 넘긴다
        listener = new RealtimeTrackingListener(() -> query, publisher, clock);
        tracking = new TrackingService(TestMasterData.basic(), clock, repository, List.of(listener));
        query = new TrackingQueryService(tracking);
    }

    @Test
    void 설비_상태가_바뀌면_topic_equipments로_상세와_같은_모양이_나간다() {
        start(TrackingRepository.NONE);

        send(msg.equipStatus("S1-PLC1", "RUN"));

        assertThat(sent).hasSize(1);
        assertThat(sent.getFirst().channel()).isEqualTo(RealtimeChannels.EQUIPMENTS);
        assertThat(sent.getFirst().message()).isEqualTo(query.equipment("S1-PLC1"));
        assertThat(((EquipmentResponse) sent.getFirst().message()).state()).isEqualTo("RUN");
    }

    @Test
    void FMS_task가_바뀌면_topic_tasks로_상세와_같은_모양이_나가고_옛_revision은_안_나간다() {
        start(TrackingRepository.NONE);

        send(msg.fmsTask("PLAN-261116-01-1-1-L1", "TO_PICKUP", 3));
        send(msg.fmsTask("PLAN-261116-01-1-1-L1", "ASSIGNED", 2)); // 늦게 온 옛 상태

        assertThat(sent).hasSize(1);
        assertThat(sent.getFirst().channel()).isEqualTo(RealtimeChannels.TASKS);
        assertThat(sent.getFirst().message()).isEqualTo(query.task("PLAN-261116-01-1-1-L1"));
        assertThat(((TaskResponse) sent.getFirst().message()).status()).isEqualTo("TO_PICKUP");
    }

    @Test
    void 라인_차량_AGV는_각자의_채널로_나간다() {
        start(TrackingRepository.NONE);

        send(msg.lineStatus("BF", "RUN", 1, 2));
        send(msg.register("PV5-261116-0001", "CARGO"));
        send(msg.agvState("AGV-B01", 1));

        assertThat(sent).extracting(Sent::channel)
                .containsExactly(RealtimeChannels.ZONES, RealtimeChannels.VEHICLES, RealtimeChannels.AGVS);
        assertThat(sent.get(0).message()).isInstanceOf(ZoneResponse.class);
        assertThat(sent.get(1).message()).isInstanceOf(VehicleResponse.class);
        assertThat(sent.get(2).message()).isInstanceOf(AgvResponse.class);
    }

    @Test
    void 통신_끊김_판정도_나간다() {
        start(TrackingRepository.NONE);
        send(msg.equipStatus("S1-PLC1", "RUN"));
        sent.clear();

        clock.advance(Duration.ofSeconds(5));
        tracking.checkCommLost();

        assertThat(sent).hasSize(1);
        assertThat(((EquipmentResponse) sent.getFirst().message()).state()).isEqualTo("COMM_LOST");
    }

    @Test
    void AGV는_일초에_다섯_번_바뀌어도_두_번만_나가고_마지막_값이_나간다() {
        start(TrackingRepository.NONE);

        for (int i = 1; i <= 5; i++) { // 0.0, 0.2, 0.4, 0.6, 0.8초
            send(msg.agvState("AGV-B01", i).withNested("batteryState", "batteryCharge", 90 - i));
            listener.flushAgvs();
            clock.advance(Duration.ofMillis(100));
            listener.flushAgvs();
            clock.advance(Duration.ofMillis(100));
        }
        assertThat(sent).hasSize(2); // 1초 안에 2번

        listener.flushAgvs(); // 1.0초
        assertThat(sent).hasSize(3);
        assertThat(((AgvResponse) sent.getLast().message()).batteryCharge()).isEqualTo(85.0); // 마지막 값(5번째)
    }

    @Test
    void 복구할_때는_아무것도_나가지_않는다() {
        EquipmentState saved = EquipmentState.first("S1-PLC1", EquipState.RUN, null, null, T0, T0);
        TrackingRepository withSnapshot = new TrackingRepository() {
            @Override
            public void saveVehicle(Vehicle v, WorkOrderEvent e) {
            }

            @Override
            public void saveEquipment(EquipmentState s, EquipmentEvent e) {
            }

            @Override
            public void saveLine(LineState s) {
            }

            @Override
            public void saveAgv(AgvStatus s) {
            }

            @Override
            public TrackingSnapshot loadAll() {
                return new TrackingSnapshot(List.of(saved), List.of(), List.of(), List.of(), List.of());
            }
        };
        start(withSnapshot);

        tracking.restore();
        listener.flushAgvs();

        assertThat(tracking.equipment("S1-PLC1")).isPresent(); // 복구는 됐다
        assertThat(sent).isEmpty();
    }

    @Test
    void 키트_재고가_바뀌면_topic_kit_stocks로_REST_항목과_같은_한_건이_나간다() {
        start(TrackingRepository.NONE);

        send(msg.equipEvent("S2-EQ1", "kit-consumed").with("stock", -1));

        List<Sent> kits = sent.stream().filter(s -> s.channel().equals(RealtimeChannels.KIT_STOCKS)).toList();
        assertThat(kits).hasSize(1);
        assertThat(kits.getFirst().message()).isEqualTo(query.kitStock("S2", "KIT-S2"));
        KitStockResponse body = (KitStockResponse) kits.getFirst().message();
        assertThat(body.zoneId()).isEqualTo("S2");
        assertThat(body.kitCode()).isEqualTo("KIT-S2");
        assertThat(body.qty()).isEqualTo(-1);
        assertThat(body.maxQty()).isEqualTo(8);
        assertThat(body.reorderPoint()).isEqualTo(3);
        assertThat(body.inboundQty()).isZero();
        assertThat(body.updatedAt().toInstant()).isEqualTo(T0);
        assertThat(body.updatedAt().getOffset().getTotalSeconds()).isEqualTo(9 * 3600); // +09:00
    }

    @Test
    void 현재값을_바꾸지_않은_키트_이벤트는_topic_kit_stocks로_나가지_않는다() {
        start(TrackingRepository.NONE);
        Msg older = msg.equipEvent("S2-EQ1", "kit-consumed").with("stock", 7);
        clock.advance(Duration.ofSeconds(1));
        Msg newer = msg.equipEvent("S2-EQ1", "kit-consumed").with("stock", 4);

        send(newer);
        send(newer); // 같은 msg_id
        send(older); // 옛 ts

        assertThat(sent).filteredOn(s -> s.channel().equals(RealtimeChannels.KIT_STOCKS)).hasSize(1);
    }

    @Test
    void supplyTaskPublishesInboundAndCompletionPublishesZero() {
        start(TrackingRepository.NONE);
        Msg assigned = msg.fmsTask("supply-1", "ASSIGNED", 1).with("type", "KIT_SUPPLY")
                .with("kit_code", "KIT-S2").with("qty", 4).with("to_station", "ST-S2-S");
        send(assigned);
        List<Sent> kits = sent.stream().filter(s -> s.channel().equals(RealtimeChannels.KIT_STOCKS)).toList();
        assertThat(kits).hasSize(1);
        assertThat(((KitStockResponse) kits.getFirst().message()).inboundQty()).isEqualTo(4);
        assertThat(kits.getFirst().message()).isEqualTo(query.kitStock("S2", "KIT-S2"));
        sent.clear();
        send(assigned.with("msg_id", "supply-completed").with("status", "COMPLETED").with("revision", 2));
        kits = sent.stream().filter(s -> s.channel().equals(RealtimeChannels.KIT_STOCKS)).toList();
        assertThat(kits).hasSize(1);
        assertThat(((KitStockResponse) kits.getFirst().message()).inboundQty()).isZero();
    }

    private void send(Msg m) {
        tracking.handle(m.topic(), m.json());
    }
}
