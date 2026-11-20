package com.sfaas3.team3.alert.service;

import static com.sfaas3.team3.alert.support.AlertFixtures.T0;
import static com.sfaas3.team3.alert.support.AlertFixtures.agv;
import static com.sfaas3.team3.alert.support.AlertFixtures.busyAgv;
import static com.sfaas3.team3.alert.support.AlertFixtures.idleAgv;
import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.alert.domain.Alert;
import com.sfaas3.team3.alert.domain.AlertLevel;
import com.sfaas3.team3.alert.domain.AlertNote;
import com.sfaas3.team3.alert.support.AlertFixtures;
import com.sfaas3.team3.tracking.domain.FmsTask;
import com.sfaas3.team3.tracking.repository.InMemoryCurrentStateStore;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * BF 픽업 담당 AGV의 슬롯 해제 ETA(fms/task pickup_eta_s)를 ETA_agv→BF로 쓴다 (T3-87, 11/20 예림님 합의).
 * 담당 AGV는 작업 중이라 쉬는 AGV 계산(AgvPositionEtaSource)에서 빠진다. 그래도 오고 있으면 ∞가 아니다.
 * 무효(값 없음·30초 넘음·통신 끊김·진행 없음)면 쉬는 AGV 계산으로 대체하고 "확인 필요"를 적는다(결정 (b)).
 */
class BfPickupEtaSourceTest {

    private static final Duration STALE = Duration.ofSeconds(30);

    private final InMemoryCurrentStateStore store = new InMemoryCurrentStateStore();
    private final AlertBook book = new AlertBook();
    private final BfPickupEtaSource source = new BfPickupEtaSource(store, AlertFixtures.master(), book,
            new AgvPositionEtaSource(store, AlertFixtures.master(), AlertFixtures.settings(), book), STALE);

    private void task(String taskId, String status, String from, String agvId, Integer pickupEtaS, Instant ts) {
        store.putTask(new FmsTask(taskId, "BODY_TRANSFER", status, "PV5-261116-0003", "PLAN-261116-01", 3, "CARGO",
                1, from, "ST-S2-N", null, null, agvId, 90, null, 2, ts, ts, pickupEtaS));
    }

    private void bfPickup(String agvId, String status, Integer pickupEtaS, Instant ts) {
        task("T-" + agvId, status, "ST-BF-OUT", agvId, pickupEtaS, ts);
    }

    // ---- 유효한 담당 AGV ----

    @Test
    void 담당_AGV가_BF로_오고_있으면_쉬는_AGV가_없어도_그_값을_쓴다() {
        busyAgv(store, "AGV-B01", "D_S2");
        bfPickup("AGV-B01", "TO_PICKUP", 40, T0);

        EtaSource.AgvEta eta = source.etaToBf(T0.plusSeconds(10));

        assertThat(eta.seconds()).isEqualTo(40); // 받은 값 그대로 (ts 이후 시간을 빼지 않는다)
        assertThat(eta.agvId()).isEqualTo("AGV-B01");
        assertThat(eta.summary()).startsWith("BF 픽업 담당 AGV-B01 40초");
    }

    @Test
    void ASSIGNED와_LOADING도_픽업_전이다() {
        busyAgv(store, "AGV-B01", "D_S2");
        bfPickup("AGV-B01", "ASSIGNED", 60, T0);
        assertThat(source.etaToBf(T0).seconds()).isEqualTo(60);

        bfPickup("AGV-B01", "LOADING", 5, T0);
        assertThat(source.etaToBf(T0).seconds()).isEqualTo(5);
    }

    @Test
    void 남은_시간_0이어도_픽업_완료로_보지_않고_0을_쓴다() {
        busyAgv(store, "AGV-B01", "D_BF");
        bfPickup("AGV-B01", "LOADING", 0, T0);

        EtaSource.AgvEta eta = source.etaToBf(T0);

        assertThat(eta.seconds()).isZero();
        assertThat(eta.agvId()).isEqualTo("AGV-B01");
    }

    @Test
    void 정확히_30초_된_값은_쓰고_넘으면_쓰지_않는다() {
        busyAgv(store, "AGV-B01", "D_S2");
        bfPickup("AGV-B01", "TO_PICKUP", 40, T0);

        assertThat(source.etaToBf(T0.plus(STALE)).seconds()).isEqualTo(40);
        assertThat(source.etaToBf(T0.plus(STALE).plusSeconds(1)).seconds()).isInfinite();
    }

    @Test
    void 담당_AGV가_둘이면_더_빨리_비우는_쪽을_쓴다() {
        busyAgv(store, "AGV-B01", "D_S2");
        busyAgv(store, "AGV-B02", "D_S1");
        bfPickup("AGV-B01", "TO_PICKUP", 40, T0);
        bfPickup("AGV-B02", "TO_PICKUP", 25, T0);

        EtaSource.AgvEta eta = source.etaToBf(T0);

        assertThat(eta.seconds()).isEqualTo(25);
        assertThat(eta.agvId()).isEqualTo("AGV-B02");
    }

    @Test
    void 재배정되면_새_담당_AGV의_값을_쓴다() {
        busyAgv(store, "AGV-B01", "D_S2");
        busyAgv(store, "AGV-B02", "D_S1");
        task("T-1", "TO_PICKUP", "ST-BF-OUT", "AGV-B01", 40, T0);
        task("T-1", "ASSIGNED", "ST-BF-OUT", "AGV-B02", 70, T0.plusSeconds(5)); // 같은 task, 새 revision

        EtaSource.AgvEta eta = source.etaToBf(T0.plusSeconds(5));

        assertThat(eta.seconds()).isEqualTo(70);
        assertThat(eta.agvId()).isEqualTo("AGV-B02");
    }

    // ---- 무효: 쉬는 AGV 계산으로 대체 + 확인 필요 ----

    @Test
    void 값이_null이면_쉬는_AGV로_계산하고_확인_필요를_적는다() {
        busyAgv(store, "AGV-B01", "D_S2");
        idleAgv(store, "AGV-B02", "D_WB");
        bfPickup("AGV-B01", "TO_PICKUP", null, T0);

        EtaSource.AgvEta eta = source.etaToBf(T0);

        assertThat(eta.seconds()).isEqualTo(18); // 쉬는 AGV-B02, D_WB → BF 18초
        assertThat(eta.agvId()).isEqualTo("AGV-B02");
        assertThat(eta.summary()).startsWith("BF 픽업 담당 AGV-B01 ETA 확인 필요(값 없음)")
                .contains("가장 가까운 쉬는 차체 AGV: AGV-B02 18초");
    }

    @Test
    void 값이_30초를_넘으면_오래된_값으로_보고_쓰지_않는다() {
        busyAgv(store, "AGV-B01", "D_S2");
        bfPickup("AGV-B01", "TO_PICKUP", 40, T0);

        EtaSource.AgvEta eta = source.etaToBf(T0.plusSeconds(45));

        assertThat(eta.seconds()).isInfinite(); // 쉬는 AGV도 없으면 비울 수 없음 쪽 (결정 (b))
        assertThat(eta.summary()).startsWith("BF 픽업 담당 AGV-B01 ETA 확인 필요(45초 전 값)")
                .contains("쉬는 차체 AGV 없음");
    }

    @Test
    void 담당_AGV가_통신_끊김이면_쓰지_않는다() {
        agv(store, "AGV-B01", "D_S2", "T-AGV-B01", List.of(), 80, true);
        bfPickup("AGV-B01", "TO_PICKUP", 40, T0);

        EtaSource.AgvEta eta = source.etaToBf(T0);

        assertThat(eta.seconds()).isInfinite();
        assertThat(eta.summary()).startsWith("BF 픽업 담당 AGV-B01 ETA 확인 필요(통신 끊김)");
    }

    @Test
    void 담당_AGV_상태를_받은_적_없으면_쓰지_않는다() {
        bfPickup("AGV-B01", "TO_PICKUP", 40, T0);

        assertThat(source.etaToBf(T0).summary()).startsWith("BF 픽업 담당 AGV-B01 ETA 확인 필요(AGV 상태 모름)");
    }

    @Test
    void 담당_AGV가_진행_없음이면_쓰지_않고_그_조치를_넘긴다() {
        busyAgv(store, "AGV-B01", "D_S2");
        bfPickup("AGV-B01", "TO_PICKUP", 40, T0);
        AlertNote callFms = new AlertNote(AlertNote.CALL_FMS, "FMS 담당 호출");
        book.put(Alert.open(AgvStallJudge.key("AGV-B01"), AlertLevel.WARNING,
                List.of(new AlertNote("AGV_STALLED", "AGV-B01 진행 없음")), List.of(callFms), T0, T0).withId(1));

        EtaSource.AgvEta eta = source.etaToBf(T0);

        assertThat(eta.seconds()).isInfinite();
        assertThat(eta.summary()).startsWith("BF 픽업 담당 AGV-B01 ETA 확인 필요(진행 없음)");
        assertThat(eta.stalledActions()).containsExactly(callFms);
    }

    @Test
    void 하나는_유효하고_하나는_무효면_유효한_값을_쓰고_무효도_적는다() {
        busyAgv(store, "AGV-B01", "D_S2");
        busyAgv(store, "AGV-B02", "D_S1");
        bfPickup("AGV-B01", "TO_PICKUP", null, T0);
        bfPickup("AGV-B02", "TO_PICKUP", 50, T0);

        EtaSource.AgvEta eta = source.etaToBf(T0);

        assertThat(eta.seconds()).isEqualTo(50);
        assertThat(eta.summary()).isEqualTo("BF 픽업 담당 AGV-B02 50초 · AGV-B01 ETA 확인 필요(값 없음)");
    }

    // ---- 대상이 아닌 task: 지금처럼 쉬는 AGV 계산 ----

    @Test
    void BF_픽업_task가_없으면_쉬는_AGV_계산_결과를_그대로_쓴다() {
        idleAgv(store, "AGV-B02", "D_WB");

        EtaSource.AgvEta eta = source.etaToBf(T0);

        assertThat(eta.seconds()).isEqualTo(18);
        assertThat(eta.summary()).startsWith("가장 가까운 쉬는 차체 AGV: AGV-B02 18초") // 뒤에 다른 AGV 집계
                .doesNotContain("BF 픽업 담당");
    }

    @Test
    void TO_DROPOFF_이후와_끝난_task는_픽업_대상이_아니다() {
        busyAgv(store, "AGV-B01", "D_S2");
        task("T-1", "TO_DROPOFF", "ST-BF-OUT", "AGV-B01", null, T0);
        task("T-2", "COMPLETED", "ST-BF-OUT", "AGV-B01", null, T0);
        task("T-3", "BLOCKED", "ST-BF-OUT", "AGV-B01", null, T0);

        assertThat(source.etaToBf(T0).summary()).startsWith("쉬는 차체 AGV 없음");
    }

    @Test
    void BF에서_출발하지_않는_task와_키트_공급은_보지_않는다() {
        busyAgv(store, "AGV-B01", "D_S2");
        task("T-1", "TO_PICKUP", "ST-S2-N", "AGV-B01", 10, T0);
        store.putTask(new FmsTask("T-2", "KIT_SUPPLY", "TO_PICKUP", null, null, null, null, null, "ST-BF-OUT",
                "ST-S2-N", "KIT-S2", 6, "AGV-B01", 10, null, 2, T0, T0, 10));

        assertThat(source.etaToBf(T0).seconds()).isInfinite();
    }

    // ---- 모름 표시 (T3-87 4번 UNKNOWN) ----

    @Test
    void 담당_AGV의_ETA가_무효이고_쉬는_AGV도_없으면_모름이다() {
        for (String id : java.util.List.of("AGV-B01", "AGV-B02", "AGV-B03", "AGV-B04")) {
            busyAgv(store, id, "D_S2");
        }
        bfPickup("AGV-B01", "TO_PICKUP", 40, T0);

        EtaSource.AgvEta eta = source.etaToBf(T0.plusSeconds(45)); // 30초 넘은 값

        assertThat(eta.seconds()).isInfinite();
        assertThat(eta.unknown()).isTrue(); // 담당 AGV가 오고 있을 수도 있다
    }

    @Test
    void 담당_AGV가_유효하면_모름이_아니다() {
        busyAgv(store, "AGV-B01", "D_S2");
        bfPickup("AGV-B01", "TO_PICKUP", 40, T0);

        assertThat(source.etaToBf(T0).unknown()).isFalse();
    }
}
