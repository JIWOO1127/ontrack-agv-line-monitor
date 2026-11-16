package com.sfaas3.team3.tracking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.sfaas3.team3.tracking.domain.EquipState;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.StateDurations;
import com.sfaas3.team3.tracking.service.HandleResult.Status;
import com.sfaas3.team3.tracking.support.Messages.Msg;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.MutableClock;
import com.sfaas3.team3.tracking.support.TestMasterData;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** 설비 상태: 통신 끊김, 상태 이력, 가동률. */
class EquipmentTrackingTest {

    private static final String EQUIP = "S2-EQ1";

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-16T01:00:00Z"));
    private final TrackingService service = new TrackingService(TestMasterData.basic(), clock);
    private final Messages msg = new Messages(clock);

    @Test
    void U7_설비_신호가_5초_없으면_통신_끊김이고_다시_오면_복구된다() {
        accept(msg.equipStatus(EQUIP, "RUN"));

        clock.advance(Duration.ofSeconds(4));
        service.checkCommLost();
        assertThat(stateOf(EQUIP)).isEqualTo(EquipState.RUN); // 4초: 아직 정상

        clock.advance(Duration.ofSeconds(1));
        service.checkCommLost();
        assertThat(stateOf(EQUIP)).isEqualTo(EquipState.COMM_LOST); // 5초: 끊김 (D-025)

        accept(msg.equipStatus(EQUIP, "RUN"));
        assertThat(stateOf(EQUIP)).isEqualTo(EquipState.RUN); // 다시 오면 복구

        clock.advance(Duration.ofSeconds(4));
        service.checkCommLost();
        assertThat(stateOf(EQUIP)).isEqualTo(EquipState.RUN); // 기준은 마지막으로 받은 시각
    }

    @Test
    void U8_같은_상태가_계속_오면_이력은_상태가_바뀔_때만_생긴다() {
        Instant firstRun = clock.instant();
        accept(msg.equipStatus(EQUIP, "RUN"));
        clock.advance(Duration.ofSeconds(1));
        accept(msg.equipStatus(EQUIP, "RUN"));
        clock.advance(Duration.ofSeconds(1));
        accept(msg.equipStatus(EQUIP, "RUN"));
        clock.advance(Duration.ofSeconds(1));
        Instant fault = clock.instant();
        accept(msg.equipStatus(EQUIP, "FAULT").with("alarm_code", "E-101"));

        assertThat(service.equipmentHistory(EQUIP))
                .extracting(EquipmentEvent::from, EquipmentEvent::to, EquipmentEvent::at, EquipmentEvent::alarmCode)
                .containsExactly(
                        tuple(null, EquipState.RUN, firstRun, null), // 처음 받은 상태도 이력 1건
                        tuple(EquipState.RUN, EquipState.FAULT, fault, "E-101"));
    }

    @Test
    void U8_통신_끊김과_복구도_상태_변화로_이력에_남는다() {
        accept(msg.equipStatus(EQUIP, "RUN"));
        clock.advance(Duration.ofSeconds(5));
        service.checkCommLost();
        Instant lost = clock.instant();
        service.checkCommLost(); // 이미 끊김이면 또 남기지 않는다
        accept(msg.equipStatus(EQUIP, "RUN"));

        assertThat(service.equipmentHistory(EQUIP))
                .extracting(EquipmentEvent::from, EquipmentEvent::to)
                .containsExactly(
                        tuple(null, EquipState.RUN),
                        tuple(EquipState.RUN, EquipState.COMM_LOST),
                        tuple(EquipState.COMM_LOST, EquipState.RUN));
        assertThat(service.equipmentHistory(EQUIP).get(1).at()).isEqualTo(lost); // 판정한 시각
    }

    @Test
    void U9_가동_30분_고장_10분이면_가동률_75퍼센트() {
        accept(msg.equipStatus(EQUIP, "RUN"));
        clock.advance(Duration.ofMinutes(30));
        accept(msg.equipStatus(EQUIP, "FAULT"));
        clock.advance(Duration.ofMinutes(10)); // 지금도 고장 중: 진행 중인 시간도 센다

        StateDurations durations = service.equipmentDurations(EQUIP).orElseThrow();
        assertThat(durations.of(EquipState.RUN)).isEqualTo(Duration.ofMinutes(30));
        assertThat(durations.of(EquipState.FAULT)).isEqualTo(Duration.ofMinutes(10));
        assertThat(durations.utilization()).hasValue(0.75);
    }

    @Test
    void U9_대기와_정지는_분모에_넣고_통신_끊김은_분모에서_뺀다() {
        accept(msg.equipStatus(EQUIP, "RUN"));       // 0분
        clock.advance(Duration.ofMinutes(30));
        accept(msg.equipStatus(EQUIP, "IDLE"));      // 30분
        clock.advance(Duration.ofMinutes(5));
        accept(msg.equipStatus(EQUIP, "STOP"));      // 35분
        clock.advance(Duration.ofMinutes(5));
        service.checkCommLost();                     // 40분: 끊김 판정
        clock.advance(Duration.ofMinutes(20));
        accept(msg.equipStatus(EQUIP, "RUN"));       // 60분: 복구
        clock.advance(Duration.ofMinutes(10));       // 70분: 조회

        StateDurations durations = service.equipmentDurations(EQUIP).orElseThrow();
        assertThat(durations.of(EquipState.RUN)).isEqualTo(Duration.ofMinutes(40));
        assertThat(durations.of(EquipState.IDLE)).isEqualTo(Duration.ofMinutes(5));
        assertThat(durations.of(EquipState.STOP)).isEqualTo(Duration.ofMinutes(5));
        assertThat(durations.of(EquipState.FAULT)).isEqualTo(Duration.ZERO);
        assertThat(durations.of(EquipState.COMM_LOST)).isEqualTo(Duration.ofMinutes(20));
        assertThat(durations.utilization()).hasValue(0.8); // 40 / (40+5+5+0), COMM_LOST 20분 제외
    }

    @Test
    void U9_상태를_아는_시간이_없으면_가동률은_비어_있다() {
        accept(msg.equipStatus(EQUIP, "RUN")); // 받자마자 조회하면 0초

        assertThat(service.equipmentDurations(EQUIP).orElseThrow().utilization()).isEmpty();
        assertThat(service.equipmentDurations("BF-EQ1")).isEmpty(); // 한 번도 안 받은 설비
    }

    @Test
    void A5_검사_라인_인버터_Q_CV1_상태를_받는다() {
        accept(msg.equipStatus("Q-CV1", "RUN"));
        clock.advance(Duration.ofSeconds(1));
        accept(msg.equipStatus("Q-CV1", "STOP")); // 검사 라인 대기 정지 (decision D-034)

        assertThat(stateOf("Q-CV1")).isEqualTo(EquipState.STOP);
        assertThat(service.rejectedCount()).isZero();
    }

    private EquipState stateOf(String equipId) {
        return service.equipment(equipId).orElseThrow().state();
    }

    private void accept(Msg m) {
        assertThat(service.handle(m.topic(), m.json()).status()).isEqualTo(Status.ACCEPTED);
    }
}
