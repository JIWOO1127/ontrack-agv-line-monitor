package com.sfaas3.team3.tracking.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.dto.AgvStateMessage;
import com.sfaas3.team3.tracking.dto.RejectReason;
import com.sfaas3.team3.tracking.service.HandleResult.Status;
import com.sfaas3.team3.tracking.support.Messages.Msg;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.MutableClock;
import com.sfaas3.team3.tracking.support.TestMasterData;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** AGV 상태 (VDA 5050 state). */
class AgvTrackingTest {

    private static final String AGV = "AGV-B01";

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-16T01:00:00Z"));
    private final TrackingService service = new TrackingService(TestMasterData.basic(), clock);
    private final Messages msg = new Messages(clock);

    @Test
    void U12_AGV_state를_받으면_위치_배터리_짐을_갱신한다() {
        assertThat(send(msg.agvState(AGV, 1))).isEqualTo(Status.ACCEPTED);

        AgvStatus agv = service.agv(AGV).orElseThrow();
        assertThat(agv.x()).isEqualTo(30.0);
        assertThat(agv.y()).isEqualTo(38.8);
        assertThat(agv.theta()).isEqualTo(1.5708);
        assertThat(agv.lastNodeId()).isEqualTo("D_S2");
        assertThat(agv.driving()).isFalse();
        assertThat(agv.batteryCharge()).isEqualTo(64.5);
        assertThat(agv.orderId()).isEqualTo("T-000123");
        assertThat(agv.loads()).extracting(AgvStateMessage.Load::loadId).containsExactly("PV5-261116-0003");
        assertThat(agv.errors()).isEmpty();
        assertThat(agv.commLost()).isFalse();
        assertThat(service.clockSkew(AGV)).hasValue(Duration.ZERO);
    }

    @Test
    void A1_AGV를_다시_켜서_headerId가_겹쳐도_timestamp가_다르면_받는다() {
        assertThat(send(msg.agvState(AGV, 0))).isEqualTo(Status.ACCEPTED);
        clock.advance(Duration.ofMinutes(3)); // AGV 시뮬레이터 재시작 → headerId가 0부터 다시
        assertThat(send(msg.agvState(AGV, 0).withNested("batteryState", "batteryCharge", 50.0)))
                .isEqualTo(Status.ACCEPTED);
        assertThat(service.agv(AGV).orElseThrow().batteryCharge()).isEqualTo(50.0);
    }

    @Test
    void A1_serialNumber_headerId_timestamp가_모두_같으면_중복이다() {
        Messages.Msg first = msg.agvState(AGV, 5);
        assertThat(send(first)).isEqualTo(Status.ACCEPTED);
        assertThat(send(first)).isEqualTo(Status.DUPLICATE); // QoS 1 재전송
    }

    @Test
    void U12_같은_AGV의_같은_headerId와_timestamp는_중복이다() {
        assertThat(send(msg.agvState(AGV, 7))).isEqualTo(Status.ACCEPTED);
        assertThat(send(msg.agvState(AGV, 7).withNested("batteryState", "batteryCharge", 10.0)))
                .isEqualTo(Status.DUPLICATE);
        assertThat(service.agv(AGV).orElseThrow().batteryCharge()).isEqualTo(64.5); // 중복은 반영 안 함

        assertThat(send(msg.agvState("AGV-B02", 7))).isEqualTo(Status.ACCEPTED); // 다른 AGV면 같은 번호도 새 메시지
        assertThat(send(msg.agvState(AGV, 8).withNested("batteryState", "batteryCharge", 63.0)))
                .isEqualTo(Status.ACCEPTED);
        assertThat(service.agv(AGV).orElseThrow().batteryCharge()).isEqualTo(63.0);
    }

    @Test
    void U12_AGV_신호가_5초_없으면_통신_끊김이고_다시_오면_복구된다() {
        send(msg.agvState(AGV, 1));

        clock.advance(Duration.ofSeconds(4));
        service.checkCommLost();
        assertThat(service.agv(AGV).orElseThrow().commLost()).isFalse();

        clock.advance(Duration.ofSeconds(1));
        service.checkCommLost();
        assertThat(service.agv(AGV).orElseThrow().commLost()).isTrue();

        send(msg.agvState(AGV, 2));
        assertThat(service.agv(AGV).orElseThrow().commLost()).isFalse();
    }

    @Test
    void U12_없는_AGV와_범위_밖_배터리는_거부한다() {
        assertThat(service.handle(msg.agvState("AGV-X99", 1).topic(), msg.agvState("AGV-X99", 1).json()).reason())
                .isEqualTo(RejectReason.UNKNOWN_ID);
        Msg overCharged = msg.agvState(AGV, 2).withNested("batteryState", "batteryCharge", 101.0);
        assertThat(service.handle(overCharged.topic(), overCharged.json()).reason())
                .isEqualTo(RejectReason.INVALID_VALUE);
        assertThat(send(msg.agvState(AGV, 3).without("headerId"))).isEqualTo(Status.REJECTED);

        assertThat(service.agv(AGV)).isEmpty();
        assertThat(service.rejectedCount()).isEqualTo(3);
    }

    private Status send(Msg m) {
        return service.handle(m.topic(), m.json()).status();
    }
}
