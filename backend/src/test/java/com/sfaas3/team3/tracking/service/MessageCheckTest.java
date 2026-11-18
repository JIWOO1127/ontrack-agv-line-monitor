package com.sfaas3.team3.tracking.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.tracking.dto.RejectReason;
import com.sfaas3.team3.tracking.service.HandleResult.Status;
import com.sfaas3.team3.tracking.support.Messages.Msg;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.MutableClock;
import com.sfaas3.team3.tracking.support.TestMasterData;
import java.time.Duration;
import java.time.Instant;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** 메시지 검사: 중복, 필수 필드, 기준정보, 미래 시각, 시계 차이. */
class MessageCheckTest {

    private static final String BODY = "PV5-261116-0001";

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-16T01:00:00Z"));
    private final TrackingService service = new TrackingService(TestMasterData.basic(), clock);
    private final Messages msg = new Messages(clock);

    @Test
    void U2_같은_msg_id가_두_번_오면_한_번만_반영한다() {
        Msg register = msg.register(BODY, "CARGO");
        Msg arrive = msg.step(BODY, "M1", "ARRIVE");

        assertThat(send(register)).isEqualTo(Status.ACCEPTED);
        assertThat(send(register)).isEqualTo(Status.DUPLICATE);
        assertThat(send(arrive)).isEqualTo(Status.ACCEPTED);
        assertThat(send(arrive)).isEqualTo(Status.DUPLICATE);

        assertThat(service.production().wip()).isEqualTo(1);
        assertThat(service.vehicle(BODY).orElseThrow().steps()).hasSize(1);
    }

    static Stream<Arguments> 거부할_메시지() {
        Messages m = new Messages(new MutableClock(Instant.parse("2026-11-16T01:00:00Z")));
        return Stream.of(
                // 기준정보에 없는 ID
                Arguments.of("없는 설비", m.equipStatus("S9-EQ9", "RUN"), RejectReason.UNKNOWN_ID),
                Arguments.of("없는 구역", m.lineStatus("Z9", "RUN", 0, 2), RejectReason.UNKNOWN_ID),
                Arguments.of("없는 공정", m.step(BODY, "S9", "ARRIVE"), RejectReason.UNKNOWN_ID),
                Arguments.of("없는 사양", m.register(BODY, "TRUCK"), RejectReason.UNKNOWN_ID),
                // 필수 필드 없음
                Arguments.of("state 없음", m.equipStatus("S2-EQ1", "RUN").without("state"), RejectReason.MISSING_FIELD),
                Arguments.of("msg_id null", m.equipStatus("S2-EQ1", "RUN").with("msg_id", null), RejectReason.MISSING_FIELD),
                Arguments.of("body_no 없음", m.step(BODY, "M1", "ARRIVE").without("body_no"), RejectReason.MISSING_FIELD),
                Arguments.of("BF인데 occupied 없음", m.lineStatus("BF", "RUN", 1, 2).without("occupied"), RejectReason.MISSING_FIELD),
                // 범위 밖, 없는 코드 값, 형식 오류
                Arguments.of("BF 점유 > 칸 수", m.lineStatus("BF", "RUN", 3, 2), RejectReason.INVALID_VALUE),
                Arguments.of("BF 점유 음수", m.lineStatus("BF", "RUN", -1, 2), RejectReason.INVALID_VALUE),
                Arguments.of("없는 설비 상태", m.equipStatus("S2-EQ1", "RUNNING"), RejectReason.INVALID_VALUE),
                Arguments.of("없는 phase", m.step(BODY, "M1", "FINISH"), RejectReason.INVALID_VALUE),
                Arguments.of("ts 형식 오류", m.equipStatus("S2-EQ1", "RUN").with("ts", "어제"), RejectReason.INVALID_VALUE),
                // equip/{id}/data는 T3-47부터 받는다. 계약에 없는 토픽으로 바꿨다
                Arguments.of("모르는 토픽", m.equipStatus("S2-EQ1", "RUN").onTopic("ontrack/v1/equip/S2-EQ1/config"),
                        RejectReason.UNKNOWN_TOPIC));
    }

    @ParameterizedTest(name = "U5 {0}")
    @MethodSource("거부할_메시지")
    void U5_검사에_걸린_메시지는_거부하고_이유별로_센다(String 설명, Msg bad, RejectReason reason) {
        HandleResult result = service.handle(bad.topic(), bad.json());

        assertThat(result.status()).isEqualTo(Status.REJECTED);
        assertThat(result.reason()).isEqualTo(reason);
        assertThat(service.rejectedCount(reason)).isEqualTo(1);
        assertThat(service.rejectedCount()).isEqualTo(1);
    }

    @Test
    void U5_깨진_JSON은_거부한다() {
        HandleResult result = service.handle(Messages.VEHICLE_TOPIC, "{\"msg_id\": ");

        assertThat(result.reason()).isEqualTo(RejectReason.MALFORMED);
    }

    @Test
    void U5_거부된_메시지는_상태를_바꾸지_않는다() {
        assertThat(send(msg.register(BODY, "TRUCK"))).isEqualTo(Status.REJECTED);

        assertThat(service.vehicle(BODY)).isEmpty();
        assertThat(service.production().wip()).isZero();
    }

    @Test
    void U6_ts가_수신_시각보다_5초_넘게_미래면_거부하고_5초까지는_받는다() {
        Instant now = clock.instant();

        assertThat(send(equipAt(now, 4))).isEqualTo(Status.ACCEPTED);
        assertThat(send(equipAt(now, 5))).isEqualTo(Status.ACCEPTED);  // 경계: 5.0초는 받는다
        assertThat(send(equipAt(now, -10))).isEqualTo(Status.ACCEPTED); // 과거 시각은 받는다

        HandleResult future = service.handle(equipAt(now, 6).topic(), equipAt(now, 6).json());
        assertThat(future.status()).isEqualTo(Status.REJECTED);
        assertThat(future.reason()).isEqualTo(RejectReason.FUTURE_TS);
        assertThat(service.rejectedCount(RejectReason.FUTURE_TS)).isEqualTo(1);
    }

    @Test
    void U10_보낸_곳별로_수신_시각_빼기_ts를_기록한다() {
        Instant now = clock.instant();
        send(equipAt(now, -2));                                                        // 2초 늦게 도착
        send(msg.lineStatus("BF", "RUN", 1, 2).with("ts", Messages.kst(now, Duration.ofSeconds(3)))); // 보낸 PC가 3초 빠름
        send(msg.step(BODY, "M1", "ARRIVE").with("ts", Messages.kst(now, Duration.ofSeconds(-1))));

        assertThat(service.clockSkew("S2-EQ1")).hasValue(Duration.ofSeconds(2));
        assertThat(service.clockSkew("BF")).hasValue(Duration.ofSeconds(-3));
        assertThat(service.clockSkew(TrackingService.VEHICLE_EVENT_SOURCE)).hasValue(Duration.ofSeconds(1));
        assertThat(service.clockSkew("S4-EQ1")).isEmpty(); // 아직 안 보낸 곳
    }

    @Test
    void U10_시계_차이는_최근_값으로_바뀌고_미래_시각으로_거부돼도_기록한다() {
        Instant now = clock.instant();
        send(equipAt(now, -2));
        send(equipAt(now, -1));
        assertThat(service.clockSkew("S2-EQ1")).hasValue(Duration.ofSeconds(1)); // 최근 값

        assertThat(send(equipAt(now, 6))).isEqualTo(Status.REJECTED);
        assertThat(service.clockSkew("S2-EQ1")).hasValue(Duration.ofSeconds(-6)); // 시계가 틀린 PC를 찾는 단서
    }

    /** 수신 시각(now)보다 seconds초 뒤의 ts를 가진 설비 상태. 음수면 과거. */
    private Msg equipAt(Instant now, int seconds) {
        return msg.equipStatus("S2-EQ1", "RUN").with("ts", Messages.kst(now, Duration.ofSeconds(seconds)));
    }

    private Status send(Msg m) {
        return service.handle(m.topic(), m.json()).status();
    }
}
