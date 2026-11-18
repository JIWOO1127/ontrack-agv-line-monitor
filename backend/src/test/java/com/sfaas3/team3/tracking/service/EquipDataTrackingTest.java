package com.sfaas3.team3.tracking.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.tracking.domain.EquipValues;
import com.sfaas3.team3.tracking.dto.RejectReason;
import com.sfaas3.team3.tracking.repository.TrackingRepository;
import com.sfaas3.team3.tracking.service.HandleResult.Status;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.Messages.Msg;
import com.sfaas3.team3.tracking.support.MutableClock;
import com.sfaas3.team3.tracking.support.TestMasterData;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 설비 값 `equip/{id}/data` (계약 3.2, T3-47). DB에 저장하지 않고 설비별 마지막 values만 둔다. */
class EquipDataTrackingTest {

    private static final String INVERTER = "Q-CV1";
    private static final String PLC = "S1-PLC1";
    private static final Instant T0 = Instant.parse("2026-11-16T01:00:00Z");

    private final MutableClock clock = new MutableClock(T0);
    private final Messages msg = new Messages(clock);
    private final List<TrackingChange> changes = new ArrayList<>();
    private final TrackingService service = new TrackingService(TestMasterData.basic(), clock,
            TrackingRepository.NONE, List.of(changes::add));

    // ---- 정상 ----

    @Test
    void data를_받으면_values를_키_검사_없이_그대로_두고_알림은_보내지_않는다() {
        accept(msg.equipData(INVERTER));

        EquipValues values = service.equipValues(INVERTER).orElseThrow();
        assertThat(values.values()).containsExactly( // 보낸 순서 그대로
                Map.entry("set_hz", 40.0), Map.entry("output_hz", 40.0), Map.entry("output_a", 1.8),
                Map.entry("run_cmd", 5057), Map.entry("run", true));
        assertThat(values.ts()).isEqualTo(T0);
        assertThat(changes).isEmpty(); // 1초마다 오는 status가 나갈 때 같이 실린다
    }

    @Test
    void 설비마다_키가_달라도_받는다() {
        accept(msg.equipData(PLC).withJson("values", "{\"d200\":12345,\"count\":0}"));

        assertThat(service.equipValues(PLC).orElseThrow().values())
                .containsExactly(Map.entry("d200", 12345), Map.entry("count", 0));
    }

    @Test
    void 글자_값도_받는다() {
        accept(msg.equipData(PLC).withJson("values", "{\"mode\":\"AUTO\"}"));

        assertThat(service.equipValues(PLC).orElseThrow().values()).containsExactly(Map.entry("mode", "AUTO"));
    }

    @Test
    void 다음_data가_오면_통째로_바꾼다() {
        accept(msg.equipData(PLC).withJson("values", "{\"d200\":1,\"count\":0}"));
        clock.advance(Duration.ofSeconds(1));
        accept(msg.equipData(PLC).withJson("values", "{\"d200\":2}"));

        EquipValues values = service.equipValues(PLC).orElseThrow();
        assertThat(values.values()).containsExactly(Map.entry("d200", 2)); // 이전 키는 남기지 않는다
        assertThat(values.ts()).isEqualTo(T0.plusSeconds(1));
    }

    @Test
    void data는_설비_상태를_만들지_않는다() {
        accept(msg.equipData(INVERTER));

        assertThat(service.equipment(INVERTER)).isEmpty();
    }

    @Test
    void 받은_적_없는_설비는_값이_없다() {
        assertThat(service.equipValues("CHA-EQ1")).isEmpty();
    }

    // ---- 같은 메시지 두 번 ----

    @Test
    void 같은_msg_id가_두_번_오면_두_번째는_DUPLICATE() {
        Msg data = msg.equipData(INVERTER);

        assertThat(send(data)).isEqualTo(Status.ACCEPTED);
        assertThat(send(data)).isEqualTo(Status.DUPLICATE);
    }

    // ---- 거부 ----

    @Test
    void 기준정보에_없는_설비는_UNKNOWN_ID() {
        assertRejected(msg.equipData("S9-EQ9"), RejectReason.UNKNOWN_ID);
    }

    @Test
    void values가_없거나_null이면_MISSING_FIELD() {
        assertRejected(msg.equipData(INVERTER).without("values"), RejectReason.MISSING_FIELD);
        assertRejected(msg.equipData(INVERTER).withJson("values", "null"), RejectReason.MISSING_FIELD);
    }

    @Test
    void values가_빈_객체면_INVALID_VALUE이고_마지막_값을_지우지_않는다() {
        accept(msg.equipData(INVERTER));

        assertRejected(msg.equipData(INVERTER).withJson("values", "{}"), RejectReason.INVALID_VALUE);

        assertThat(service.equipValues(INVERTER).orElseThrow().values()).hasSize(5);
    }

    @Test
    void 값이_객체_배열이면_INVALID_VALUE() {
        assertRejected(msg.equipData(PLC).withJson("values", "{\"d200\":{\"v\":1}}"), RejectReason.INVALID_VALUE);
        assertRejected(msg.equipData(PLC).withJson("values", "{\"d200\":[1,2]}"), RejectReason.INVALID_VALUE);
    }

    @Test
    void 값이_null이면_값_모름으로_받는다() { // 태그 하나를 못 읽어도 나머지 값을 잃지 않게 (11/17 서지우)
        accept(msg.equipData(PLC).withJson("values", "{\"d200\":null,\"count\":3}"));

        assertThat(service.equipValues(PLC).orElseThrow().values())
                .containsEntry("d200", null).containsEntry("count", 3).hasSize(2);
    }

    @Test
    void values가_객체가_아니면_MALFORMED() {
        assertRejected(msg.equipData(PLC).withJson("values", "[1,2]"), RejectReason.MALFORMED);
    }

    @Test
    void 공통_필수_필드가_없거나_ts가_미래면_거부() {
        assertRejected(msg.equipData(INVERTER).without("msg_id"), RejectReason.MISSING_FIELD);
        assertRejected(msg.equipData(INVERTER).without("ts"), RejectReason.MISSING_FIELD);
        assertRejected(msg.equipData(INVERTER).without("equip_id"), RejectReason.MISSING_FIELD);
        assertRejected(msg.equipData(INVERTER).with("ts", Messages.kst(T0, Duration.ofSeconds(6))),
                RejectReason.FUTURE_TS);
    }

    // ---- 도움 ----

    private Status send(Msg m) {
        return service.handle(m.topic(), m.json()).status();
    }

    private void accept(Msg m) {
        assertThat(send(m)).as(m.json()).isEqualTo(Status.ACCEPTED);
    }

    private void assertRejected(Msg m, RejectReason reason) {
        HandleResult result = service.handle(m.topic(), m.json());
        assertThat(result.status()).as(m.json()).isEqualTo(Status.REJECTED);
        assertThat(result.reason()).as(m.json()).isEqualTo(reason);
    }
}
