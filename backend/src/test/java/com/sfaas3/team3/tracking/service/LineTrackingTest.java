package com.sfaas3.team3.tracking.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.tracking.domain.EquipState;
import com.sfaas3.team3.tracking.domain.LineCondition;
import com.sfaas3.team3.tracking.domain.LineState;
import com.sfaas3.team3.tracking.domain.MasterData;
import com.sfaas3.team3.tracking.service.HandleResult.Status;
import com.sfaas3.team3.tracking.support.Messages.Msg;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.MutableClock;
import com.sfaas3.team3.tracking.support.TestMasterData;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** 라인·BF 구역 상태. */
class LineTrackingTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-16T01:00:00Z"));
    private final TrackingService service = new TrackingService(TestMasterData.basic(), clock);
    private final Messages msg = new Messages(clock);

    @Test
    void U11_BF_점유가_바뀌면_라인_상태를_갱신한다() {
        accept(msg.lineStatus("BF", "RUN", 1, 2));
        assertThat(service.line("BF").orElseThrow().occupied()).isEqualTo(1);

        clock.advance(Duration.ofSeconds(1));
        Instant second = clock.instant();
        accept(msg.lineStatus("BF", "RUN", 2, 2));

        LineState bf = service.line("BF").orElseThrow();
        assertThat(bf.occupied()).isEqualTo(2);
        assertThat(bf.capacity()).isEqualTo(2);
        assertThat(bf.lastTs()).isEqualTo(second);
    }

    @Test
    void U11_라인이_막히면_BLOCKED와_멈춘_이유를_기록한다() {
        accept(msg.lineStatus("M5", "RUN", 0, 0).with("occupied", null).with("capacity", null));
        accept(msg.lineStatus("M5", "BLOCKED", 0, 0).with("occupied", null).with("capacity", null)
                .with("stop_reason", "BF_FULL"));

        LineState m5 = service.line("M5").orElseThrow();
        assertThat(m5.state()).isEqualTo(LineCondition.BLOCKED);
        assertThat(m5.stopReason()).isEqualTo("BF_FULL");
        assertThat(m5.occupied()).isNull(); // 메인 라인은 점유 칸 수를 보내지 않는다
    }

    @Test
    void A4_라인_신호가_5초_없으면_통신_끊김이고_다시_오면_복귀한다() {
        accept(msg.lineStatus("BF", "RUN", 1, 2));

        clock.advance(Duration.ofMillis(4900));
        service.checkCommLost();
        assertThat(service.line("BF").orElseThrow().state()).isEqualTo(LineCondition.RUN); // 4.9초: 정상

        clock.advance(Duration.ofMillis(100));
        service.checkCommLost();
        assertThat(service.line("BF").orElseThrow().state()).isEqualTo(LineCondition.COMM_LOST); // 5초

        accept(msg.lineStatus("BF", "RUN", 1, 2));
        assertThat(service.line("BF").orElseThrow().state()).isEqualTo(LineCondition.RUN); // 복귀
    }

    @Test
    void A4_통신_끊김_판정_시간은_기준정보_값을_쓴다() {
        MasterData basic = TestMasterData.basic();
        MasterData tenSeconds = new MasterData(basic.equipIds(), basic.zoneIds(), basic.agvIds(), basic.specCodes(),
                basic.kitCodes(), basic.steps(), Duration.ofSeconds(10));
        TrackingService slow = new TrackingService(tenSeconds, clock);
        Msg line = msg.lineStatus("M3", "RUN", 0, 0);
        Msg equip = msg.equipStatus("S2-EQ1", "RUN");
        slow.handle(line.topic(), line.json());
        slow.handle(equip.topic(), equip.json());

        clock.advance(Duration.ofSeconds(5));
        slow.checkCommLost();
        assertThat(slow.line("M3").orElseThrow().state()).isEqualTo(LineCondition.RUN);
        assertThat(slow.equipment("S2-EQ1").orElseThrow().state()).isEqualTo(EquipState.RUN);

        clock.advance(Duration.ofSeconds(5));
        slow.checkCommLost();
        assertThat(slow.line("M3").orElseThrow().state()).isEqualTo(LineCondition.COMM_LOST);
        assertThat(slow.equipment("S2-EQ1").orElseThrow().state()).isEqualTo(EquipState.COMM_LOST);
    }

    private void accept(Msg m) {
        assertThat(service.handle(m.topic(), m.json()).status()).isEqualTo(Status.ACCEPTED);
    }
}
