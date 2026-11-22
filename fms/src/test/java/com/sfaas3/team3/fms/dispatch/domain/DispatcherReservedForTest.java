package com.sfaas3.team3.fms.dispatch.domain;

import static com.sfaas3.team3.fms.TestWorld.item;
import static com.sfaas3.team3.fms.TestWorld.plan;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.TestWorld;
import com.sfaas3.team3.fms.dispatch.domain.Dispatcher.Assignment;
import com.sfaas3.team3.fms.dispatch.domain.Dispatcher.AssignmentReason;
import com.sfaas3.team3.fms.dispatch.domain.Dispatcher.Round;
import com.sfaas3.team3.fms.dispatch.domain.Dispatcher.Waiting;
import com.sfaas3.team3.fms.fleet.domain.FleetRegistry.AgvReport;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * T3-ZZZ: task 를 한 AGV 몫으로 잡아 두는 후보 걸러내기(reservedFor). 가장 가까운 AGV·동률 규칙은 그대로이고,
 * 잡아 둔 task 의 후보를 그 AGV 하나로 줄이기만 한다. 잡아 둔 AGV 를 쓸 수 없으면(통신 끊김·격리) 잡지 않은 것처럼 고른다.
 *
 * <p>상황: V1(CARGO)의 leg 1 은 B01 이 맡았고 S1 END+OK 로 leg 2(S1→Q1)가 준비됐다.
 * S1(N_S1)까지 B02(P2) 8 m, B03(P3) 12 m → 규칙대로면 B02.
 */
class DispatcherReservedForTest {
    static final String LEG2 = "P-1-1-L2";
    final TestWorld w = new TestWorld();

    @BeforeEach
    void leg2IsReady() {
        w.board.applyPlan(plan("P", 1, item(1, "CARGO", 1, 0), item(2, "PASSENGER", 1, 9)));
        w.board.registerBody("P", 1, "V1");
        w.board.registerBody("P", 2, "V2");
        w.board.onStep("V1", "BF", "ARRIVE", null);
        w.idleAt("AGV-B01", "P1");
        assertEquals("AGV-B01", run().assignments().get(0).agvId(), "V1 leg 1 → B01");
        w.board.onStep("V1", "S1", "END", "OK");
    }

    Round run() {
        return w.dispatcher.dispatch(w.board, w.fleet, w.cells());
    }

    void reserveLeg2For(String agv) {
        w.dispatcher.reservedFor(taskId -> LEG2.equals(taskId) ? agv : null);
    }

    Assignment leg2Of(Round r) {
        return r.assignments().stream().filter(a -> a.task().taskId().equals(LEG2)).findFirst().orElseThrow();
    }

    @Test
    void byDefaultNothingIsReservedAndTheNearestAgvWins() {
        w.idleAt("AGV-B02", "P2");
        w.idleAt("AGV-B03", "P3");
        assertEquals("AGV-B02", leg2Of(run()).agvId());
    }

    @Test
    void aReservedTaskGoesToTheReservedAgvEvenIfAnotherIsNearer() {
        w.idleAt("AGV-B02", "P2");
        w.idleAt("AGV-B03", "P3");
        reserveLeg2For("AGV-B03");
        Assignment a = leg2Of(run());
        assertEquals("AGV-B03", a.agvId());
        assertEquals(AssignmentReason.NEAREST, a.reason(), "배정 이유는 그대로(새 이유를 만들지 않음)");
        assertEquals(12.0, a.pickupDistanceM(), 1e-9);
    }

    @Test
    void aReservedTaskWaitsWhileTheReservedAgvIsStillDriving() {
        w.idleAt("AGV-B02", "P2");
        w.fleet.onReport(new AgvReport("AGV-B03", "PARK-STAGE-S1", "J3", true, 80.0, 0, false)); // 도킹으로 가는 중
        reserveLeg2For("AGV-B03");
        Round r = run();
        assertTrue(r.assignments().isEmpty(), "B02 가 더 가까워도 주지 않는다");
        assertEquals(List.of(new Waiting(LEG2, Dispatcher.RESERVED_AGV_NOT_READY)), r.waiting());
    }

    @Test
    void aReservedTaskWaitsWhileTheReservedAgvIsExcludedByItsOpenParkOrder() {
        // 런타임은 PARK order 가 열린 AGV 를 excludeWhen 으로 뺀다. 가는 중인 선행 대기 AGV 는 그래도 잡아 둔다
        w.idleAt("AGV-B02", "P2");
        w.idleAt("AGV-B03", "P3");
        w.dispatcher.excludeWhen(id -> id.equals("AGV-B03"));
        reserveLeg2For("AGV-B03");
        Round r = run();
        assertTrue(r.assignments().isEmpty());
        assertEquals(Dispatcher.RESERVED_AGV_NOT_READY, r.waiting().get(0).reason());
    }

    @Test
    void whenTheReservedAgvIsQuarantinedTheNearestOtherAgvIsAssigned() {
        w.idleAt("AGV-B02", "P2");
        w.idleAt("AGV-B03", "P3");
        w.fleet.quarantine("AGV-B03"); // 재배정 정리 중
        reserveLeg2For("AGV-B03");
        assertEquals("AGV-B02", leg2Of(run()).agvId());
    }

    @Test
    void whenTheReservedAgvLostItsLinkTheNearestOtherAgvIsAssigned() {
        w.idleAt("AGV-B03", "P3");
        w.clock.advance(Duration.ofSeconds(6)); // 통신 끊김 판정 5초
        w.idleAt("AGV-B02", "P2");
        w.fleet.sweep();
        reserveLeg2For("AGV-B03");
        assertEquals("AGV-B02", leg2Of(run()).agvId());
    }

    @Test
    void anUnknownReservedAgvIsIgnored() {
        w.idleAt("AGV-B02", "P2");
        reserveLeg2For("AGV-X99");
        assertEquals("AGV-B02", leg2Of(run()).agvId());
    }

    @Test
    void theReservedAgvIsNotGivenToAnEarlierTaskInTheQueue() {
        // V2(PASSENGER, 우선순위 9)의 leg 1 이 대기열에서 먼저다. 쉬는 AGV 는 B03 하나
        w.board.onStep("V2", "BF", "ARRIVE", null);
        w.idleAt("AGV-B03", "P3");
        reserveLeg2For("AGV-B03");
        Round r = run();
        assertEquals("AGV-B03", leg2Of(r).agvId(), "잡아 둔 AGV 는 그 task 가 받는다");
        assertEquals(List.of("P-2-1-L1"), r.waiting().stream().map(Waiting::taskId).toList());
        assertEquals(Dispatcher.NO_IDLE_AGV, r.waiting().get(0).reason());
    }
}
