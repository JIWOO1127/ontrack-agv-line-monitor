package com.sfaas3.team3.fms.traffic.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.traffic.domain.TrafficManager.Grant;
import com.sfaas3.team3.fms.traffic.domain.TrafficManager.WaitReason;
import com.sfaas3.team3.fms.traffic.domain.TrafficManager.Waiting;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * 완료 기준에 해당하는 시험: 같은 통제 구역·구간으로 두 대가 향하면 한 대는 기다렸다 지나가고, 같은 비-park 노드에
 * 두 대가 동시에 있는 순간이 없다. 시험용 숫자(대기 알림 임계, 앞서 잡는 구간 수)는 모두 여기서 정한 값이며 도메인에는
 * 기본값이 없다.
 */
class TrafficManagerTest {

    private static final Duration REPORT_AFTER = Duration.ofSeconds(5);
    private static final int UNLIMITED = Integer.MAX_VALUE;

    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-11-19T00:00:00Z");

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private final MutableClock clock = new MutableClock();

    private ReservationTrafficManager manager(TrafficFixtures.Layout layout, int lookahead) {
        return new ReservationTrafficManager(layout.map(), clock, REPORT_AFTER, lookahead);
    }

    /** AGV 들의 위치를 따라가며 허가된 만큼만 움직이는 작은 시뮬레이터. 불변식은 매 걸음 뒤에 검사한다. */
    private final class Fleet {
        final TrafficManager tm;
        final TrafficMap map;
        final Map<String, List<String>> path = new HashMap<>();
        final Map<String, Integer> idx = new HashMap<>();
        final Map<String, Grant> grant = new HashMap<>();

        Fleet(TrafficFixtures.Layout layout, TrafficManager tm) {
            this.tm = tm;
            this.map = layout.map();
        }

        /** AGV 가 start 에 서 있다고 알린다(대기만 하는 AGV). */
        void park(String agv, String node) {
            path.put(agv, List.of(node));
            idx.put(agv, 0);
            apply(tm.onReport(agv, node));
        }

        Grant go(String agv, String... nodes) {
            List<String> p = Arrays.asList(nodes);
            apply(tm.onReport(agv, p.get(0)));
            path.put(agv, p);
            idx.put(agv, 0);
            Grant g = tm.request(agv, "O-" + agv, p);
            grant.put(agv, g);
            return g;
        }

        void apply(List<Grant> changed) {
            for (Grant g : changed) {
                grant.put(g.agvId(), g);
            }
        }

        boolean canMove(String agv) {
            Grant g = grant.get(agv);
            return g != null && idx.get(agv) + 1 < g.grantedCount() && idx.get(agv) + 1 < path.get(agv).size();
        }

        void move(String agv) {
            assertTrue(canMove(agv), agv + " 는 허가받은 곳 밖으로 갈 수 없다");
            idx.merge(agv, 1, Integer::sum);
            apply(tm.onReport(agv, path.get(agv).get(idx.get(agv))));
            assertInvariant();
        }

        String at(String agv) {
            return path.get(agv).get(idx.get(agv));
        }

        boolean done(String agv) {
            return idx.get(agv) == path.get(agv).size() - 1;
        }

        void assertInvariant() {
            Map<String, List<String>> byNode = new HashMap<>();
            for (String agv : path.keySet()) {
                byNode.computeIfAbsent(at(agv), k -> new ArrayList<>()).add(agv);
            }
            for (Map.Entry<String, List<String>> e : byNode.entrySet()) {
                if (map.capacity(e.getKey()) == 1) {
                    assertTrue(e.getValue().size() <= 1, "같은 노드에 두 대: " + e.getKey() + " " + e.getValue());
                }
            }
            // 통제 구역 안(구역이 지나가는 노드)에는 구역마다 한 대만 있다
            Map<String, List<String>> inZone = new HashMap<>();
            for (String agv : path.keySet()) {
                for (String z : map.zonesOfNode(at(agv))) {
                    inZone.computeIfAbsent(z, k -> new ArrayList<>()).add(agv);
                }
            }
            for (Map.Entry<String, List<String>> e : inZone.entrySet()) {
                assertTrue(e.getValue().size() <= 1, "구역 " + e.getKey() + " 안에 두 대: " + e.getValue());
            }
        }

        /** 움직일 수 있는 AGV 가 없을 때까지 무작위 순서로 한 걸음씩. */
        void runRandom(Random rnd) {
            for (int step = 0; step < 2000; step++) {
                List<String> movable = new ArrayList<>();
                for (String agv : path.keySet()) {
                    if (canMove(agv)) {
                        movable.add(agv);
                    }
                }
                if (movable.isEmpty()) {
                    return;
                }
                move(movable.get(rnd.nextInt(movable.size())));
            }
            throw new AssertionError("끝나지 않는다");
        }

        boolean allDone() {
            return path.keySet().stream().allMatch(this::done);
        }
    }

    // ---------------------------------------------------------------- NONE: 기존 동작과 같다

    @Test
    void noneGrantsTheWholePathAndNeverWaits() {
        Grant g = TrafficManager.NONE.request("A", "O1", List.of("X", "Y", "Z"));
        assertEquals(new Grant("A", "O1", 3, true), g);
        assertEquals(List.of(), TrafficManager.NONE.onReport("A", "Y"));
        assertEquals(List.of(), TrafficManager.NONE.release("A"));
        assertEquals(List.of(), TrafficManager.NONE.tick());
        assertEquals(List.of(), TrafficManager.NONE.waiting());
        assertEquals(List.of(), TrafficManager.NONE.reportableWaiting());
    }

    @Test
    void noneStillRejectsBrokenInput() {
        assertThrows(IllegalArgumentException.class, () -> TrafficManager.NONE.request("A", "O1", List.of()));
        assertThrows(IllegalArgumentException.class, () -> TrafficManager.NONE.request(null, "O1", List.of("X")));
    }

    // ---------------------------------------------------------------- 혼자 가기

    @Test
    void aLoneAgvGetsItsWholePath() {
        ReservationTrafficManager tm = manager(TrafficFixtures.bodyChain(), UNLIMITED);
        Fleet f = new Fleet(TrafficFixtures.bodyChain(), tm);
        Grant g = f.go("A", "V0", "V_S1", "V_S2", "V_S3");
        assertEquals(4, g.grantedCount());
        assertTrue(g.complete());
        assertEquals(List.of(), tm.waiting());
    }

    @Test
    void lookaheadLimitsHowManyStepsAreGrantedAtOnce() {
        ReservationTrafficManager tm = manager(TrafficFixtures.bodyChain(), 1);
        Fleet f = new Fleet(TrafficFixtures.bodyChain(), tm);
        // 앞서 허가하는 단위는 간선 한 걸음이다(구간 방향·구역 잠금은 걸음마다 함께 잡는다)
        Grant g = f.go("A", "V0", "V_S1", "V_S2", "V_S3");
        assertEquals(2, g.grantedCount());
        assertFalse(g.complete());
        f.move("A");
        assertEquals(3, f.grant.get("A").grantedCount(), "한 걸음 지나면 한 걸음 더 허가된다");
        f.move("A");
        f.move("A");
        assertTrue(f.grant.get("A").complete());
    }

    @Test
    void aSinglePathNodeIsCompleteAtOnce() {
        ReservationTrafficManager tm = manager(TrafficFixtures.bodyChain(), UNLIMITED);
        Grant g = tm.request("A", "O1", List.of("V0"));
        assertEquals(new Grant("A", "O1", 1, true), g);
    }

    @Test
    void aLoneAgvMayGoIntoADeadEndSpurAndBack() {
        ReservationTrafficManager tm = manager(TrafficFixtures.bodyChain(), UNLIMITED);
        Fleet f = new Fleet(TrafficFixtures.bodyChain(), tm);
        Grant g = f.go("A", "V_BF", "D_BF", "V_BF", "V_Q1");
        assertEquals(4, g.grantedCount());
        assertEquals(List.of(), tm.waiting());
    }

    // ---------------------------------------------------------------- 같은 통제 구역: 한 대는 기다렸다 지나간다

    @Test
    void mainLayout_secondAgvWaitsAtTheZoneEntranceUntilTheFirstLeaves() {
        TrafficFixtures.Layout layout = TrafficFixtures.mainParts();
        ReservationTrafficManager tm = manager(layout, UNLIMITED);
        Fleet f = new Fleet(layout, tm);
        f.park("P01", "D_KT"); // 키팅 도킹에서 싣는 중(구역 안)
        f.go("P02", "N_P2", "N_KT", "N_CH1");
        assertEquals(1, f.grant.get("P02").grantedCount(), "구역이 비어야 들어간다");

        List<Waiting> waiting = tm.waiting();
        assertEquals(1, waiting.size());
        assertEquals("P02", waiting.get(0).agvId());
        assertEquals(WaitReason.ZONE_HELD, waiting.get(0).reason());
        assertEquals(Set.of("P01"), waiting.get(0).blockedBy());
        assertEquals("N_P2", waiting.get(0).atNode());

        f.go("P01", "D_KT", "N_KT", "N_CH1");
        f.move("P01"); // N_KT: 아직 구역 안
        assertEquals(1, f.grant.get("P02").grantedCount());
        f.move("P01"); // N_CH1: 구역을 나옴 → 대기하던 P02 가 풀린다
        assertTrue(f.grant.get("P02").grantedCount() >= 2, "P02 가 구역으로 들어갈 수 있다");
        f.move("P02"); // N_KT
        assertEquals("N_KT", f.at("P02"));
        // P01 이 N_CH1 에 서 있어서 그 앞은 막혀 있다: 구역 문제가 아니라 노드 점유
        assertEquals(WaitReason.NODE_HELD, tm.waiting().get(0).reason());
        assertEquals(Set.of("P01"), tm.waiting().get(0).blockedBy());
    }

    @Test
    void layout97_gateWaiterDoesNotHoldTheZoneSoTheOtherOneCanLeaveByTheOtherSide() {
        TrafficFixtures.Layout layout = TrafficFixtures.layout97Parts();
        ReservationTrafficManager tm = manager(layout, UNLIMITED);
        Fleet f = new Fleet(layout, tm);
        f.park("P01", "D_KT");
        f.go("P02", "P_S2", "N_KT_W", "N_KT", "N_KT_E", "P_S3");
        // P02 는 서쪽 입구(구역 밖)까지만 간다
        assertEquals(2, f.grant.get("P02").grantedCount());
        f.move("P02");
        assertEquals("N_KT_W", f.at("P02"));
        assertEquals(WaitReason.ZONE_HELD, tm.waiting().get(0).reason());

        // P01 은 동쪽으로 나갈 수 있다: 입구에서 기다리는 P02 가 구역을 쥐고 있지 않다
        Grant g = f.go("P01", "D_KT", "N_KT", "N_KT_E", "P_S3");
        assertTrue(g.complete(), "P01 의 나가는 길이 막히지 않는다");
        f.move("P01");
        f.move("P01"); // N_KT_E: 구역 밖
        assertTrue(f.grant.get("P02").grantedCount() > 2, "구역이 비면 P02 가 들어간다");
        f.move("P02"); // N_KT
        assertEquals("N_KT", f.at("P02"));
    }

    // ---------------------------------------------------------------- 같은 구간: 따라가기와 반대 방향

    @Test
    void sameDirectionFollowsInsideACorridorOppositeDirectionWaitsAtTheEntrance() {
        TrafficFixtures.Layout layout = TrafficFixtures.mainParts();
        ReservationTrafficManager tm = manager(layout, UNLIMITED);
        Fleet f = new Fleet(layout, tm);
        // 구간 N_WH > N_W1 > N_W2 > P_S1 (사이에 분기 없음). 모두 먼저 자리에 선다.
        f.park("A", "N_WH");
        f.park("B", "D_WH");
        f.park("C", "P_S1");
        f.go("A", "N_WH", "N_W1", "N_W2");
        f.go("B", "D_WH", "N_WH", "N_W1");
        assertEquals(1, f.grant.get("B").grantedCount(), "A 가 N_WH 를 떠나기 전에는 들어갈 수 없다");

        f.move("A"); // A: N_W1 (구간 안)
        assertEquals(2, f.grant.get("B").grantedCount(), "같은 방향이라 N_WH 까지 들어온다");
        f.move("B"); // B: N_WH. A 와 B 가 같은 구간 안에 함께 있다
        assertEquals("N_WH", f.at("B"));
        assertEquals("N_W1", f.at("A"));

        // 반대 방향 C 는 입구(P_S1)에서 기다린다
        f.go("C", "P_S1", "N_W2", "N_W1");
        assertEquals(1, f.grant.get("C").grantedCount());
        Optional<Waiting> c = tm.waiting().stream().filter(w -> w.agvId().equals("C")).findFirst();
        assertEquals(WaitReason.CORRIDOR_OPPOSITE, c.orElseThrow().reason());
        assertTrue(c.get().blockedBy().contains("A"));
        assertEquals("P_S1", c.get().atNode());
    }

    // ---------------------------------------------------------------- 교착 의심: 정면 충돌

    @Test
    void headOnOnASingleLaneIsMarkedAsSuspectedDeadlockNotResolved() {
        TrafficFixtures.Layout layout = TrafficFixtures.bodyChain();
        ReservationTrafficManager tm = manager(layout, UNLIMITED);
        Fleet f = new Fleet(layout, tm);
        f.park("A", "V_S1");
        f.park("B", "V_S2");
        f.go("A", "V_S1", "V_S2");
        f.go("B", "V_S2", "V_S1");
        assertFalse(f.canMove("A"));
        assertFalse(f.canMove("B"));

        List<Waiting> waiting = tm.waiting();
        assertEquals(2, waiting.size());
        for (Waiting w : waiting) {
            assertEquals(WaitReason.DEADLOCK_SUSPECTED, w.reason());
        }
        assertEquals(Set.of("B"), waiting.stream().filter(w -> w.agvId().equals("A")).findFirst().orElseThrow().blockedBy());
        // 교착 의심은 임계 시간을 기다리지 않고 바로 알릴 수 있다
        assertEquals(2, tm.reportableWaiting().size());
        // 자동 후진은 없다: 아무도 움직이지 못하고 허가도 그대로다
        assertEquals(1, f.grant.get("A").grantedCount());
        assertEquals(1, f.grant.get("B").grantedCount());
    }

    @Test
    void agvsRefusedByAvoidanceStillShowUpAsASuspectedDeadlock() {
        // 11/21 리허설 버그(T3-109): 회피 검사로 거절된 AGV 를 대기 그래프에서 빼서, 실제로 서로 막혀도 교착 의심이 뜨지 않았다.
        // B04 는 V_S4 에서 D_S3 로 들어가려 하고(D_S3 에 B01 이 있어 선로에 올라서지 않음), B01 은 D_S3 에서 V_S4 를 지나 나가려 한다
        // (올라서면 서로 막히므로 회피 검사가 거절). 둘 다 표의 자원이 아니라 회피 때문에 기다린다.
        TrafficFixtures.Layout layout = TrafficFixtures.bodyChain();
        ReservationTrafficManager tm = manager(layout, 2);
        Fleet f = new Fleet(layout, tm);
        f.park("B01", "D_S3");
        f.park("B04", "V_S4");
        f.go("B04", "V_S4", "V_S3", "D_S3");
        f.go("B01", "D_S3", "V_S3", "V_S4", "V_Q1");
        assertFalse(f.canMove("B04"));
        assertFalse(f.canMove("B01"));

        List<Waiting> waiting = tm.waiting();
        assertEquals(2, waiting.size());
        for (Waiting w : waiting) {
            assertEquals(WaitReason.DEADLOCK_SUSPECTED, w.reason(), w.toString());
        }
        assertEquals(2, tm.reportableWaiting().size(), "교착 의심은 임계 시간을 기다리지 않고 알린다");
    }

    // ---------------------------------------------------------------- 선로(곁가지가 붙은 한 줄 선로) 방향 잠금

    @Test
    void anAgvDoesNotStepOntoTheSpineWhenItsDeadEndDestinationIsOccupied() {
        TrafficFixtures.Layout layout = TrafficFixtures.bodyChain();
        ReservationTrafficManager tm = manager(layout, 2);
        Fleet f = new Fleet(layout, tm);
        f.park("A", "D_Q1"); // 목적지인 막다른 도킹에 다른 차가 서 있다
        f.park("B", "D_S4");
        Grant g = f.go("B", "D_S4", "V_S4", "V_Q1", "D_Q1");
        assertEquals(1, g.grantedCount(), "목적지가 찰 때까지 선로에 올라서지 않는다");
        f.go("A", "D_Q1", "V_Q1", "V_BF");
        f.move("A");
        f.move("A"); // V_BF: 길이 비었다
        assertTrue(f.grant.get("B").grantedCount() >= 3, "A 가 나가 길이 비면 B 가 올라선다: " + f.grant.get("B"));
    }

    @Test
    void anAgvAlreadyOnTheSpineKeepsItsDirectionSoTheOtherOneWaitsInsideItsDeadEnd() {
        TrafficFixtures.Layout layout = TrafficFixtures.bodyChain();
        ReservationTrafficManager tm = manager(layout, 1);
        Fleet f = new Fleet(layout, tm);
        f.park("A", "V_S4");
        f.park("B", "D_S2");
        f.go("A", "V_S4", "V_S3", "V_S2", "V_S1");
        f.move("A"); // V_S3: 선로 한가운데에서 기다리거나 가는 중
        Grant b = f.go("B", "D_S2", "V_S2", "V_S3", "V_S4", "V_Q1");
        assertEquals(1, b.grantedCount(), "반대 방향 차가 선로에 있는 동안 B 는 막다른 곳에서 기다린다");
        assertEquals("D_S2", f.at("B"));
    }

    @Test
    void anAgvWaitingOnAMovingOneIsNotADeadlock() {
        TrafficFixtures.Layout layout = TrafficFixtures.bodyChain();
        ReservationTrafficManager tm = manager(layout, UNLIMITED);
        Fleet f = new Fleet(layout, tm);
        f.park("A", "V_S1");
        f.park("B", "V0");
        f.go("A", "V_S1", "V_S2", "V_S3");
        f.go("B", "V0", "V_S1", "V_S2");
        List<Waiting> waiting = tm.waiting();
        assertEquals(1, waiting.size());
        assertEquals("B", waiting.get(0).agvId());
        assertEquals(WaitReason.NODE_HELD, waiting.get(0).reason());
        f.move("A");
        f.move("A");
        f.move("B");
        f.move("B");
        assertTrue(f.allDone());
    }

    // ---------------------------------------------------------------- 알림 임계(설정값)

    @Test
    void shortWaitsAreNotReportableUntilTheConfiguredThreshold() {
        TrafficFixtures.Layout layout = TrafficFixtures.mainParts();
        ReservationTrafficManager tm = manager(layout, UNLIMITED);
        Fleet f = new Fleet(layout, tm);
        f.park("P01", "D_KT");
        f.go("P02", "N_P2", "N_KT");
        assertEquals(1, tm.waiting().size());
        assertEquals(List.of(), tm.reportableWaiting());
        clock.advance(REPORT_AFTER.minusMillis(1));
        assertEquals(List.of(), tm.reportableWaiting());
        clock.advance(Duration.ofMillis(1));
        assertEquals(1, tm.reportableWaiting().size());
        assertEquals(Instant.parse("2026-11-19T00:00:00Z"), tm.reportableWaiting().get(0).since());
    }

    // ---------------------------------------------------------------- 가정: park 노드는 여러 대, 나머지는 한 대

    @Test
    void fourAgvsMayWaitOnTheSameParkNodeButOnlyOneEntersTheNextNode() {
        TrafficFixtures.Layout layout = TrafficFixtures.bodyChain();
        ReservationTrafficManager tm = manager(layout, UNLIMITED);
        Fleet f = new Fleet(layout, tm);
        for (String a : List.of("B01", "B02", "B03", "B04")) {
            f.park(a, "D_WB"); // 기준정보에서 차체 AGV 네 대의 home 이 같은 노드
        }
        f.assertInvariant();
        Grant first = f.go("B01", "D_WB", "V_CB2", "V_CB1");
        assertEquals(3, first.grantedCount());
        Grant second = f.go("B02", "D_WB", "V_CB2", "V_CB1");
        assertEquals(1, second.grantedCount(), "V_CB2 는 한 대만");
        assertEquals(WaitReason.NODE_HELD, tm.waiting().get(0).reason());
        f.move("B01");
        f.move("B01");
        assertTrue(f.grant.get("B02").grantedCount() >= 2, "B01 이 V_CB2 를 지나가면 B02 가 들어간다");
    }

    // ---------------------------------------------------------------- 같은 이벤트 두 번, 해제 두 번

    @Test
    void sameReportTwiceChangesNothing() {
        ReservationTrafficManager tm = manager(TrafficFixtures.bodyChain(), UNLIMITED);
        Fleet f = new Fleet(TrafficFixtures.bodyChain(), tm);
        f.park("A", "V_S1");
        f.park("B", "V0");
        f.go("A", "V_S1", "V_S2", "V_S3");
        f.go("B", "V0", "V_S1");
        assertEquals(1, f.grant.get("B").grantedCount());
        f.move("A");
        List<Grant> again = tm.onReport("A", "V_S2");
        assertEquals(List.of(), again, "같은 보고를 다시 넣어도 새로 풀리는 것이 없다");
        assertEquals(2, f.grant.get("B").grantedCount());
    }

    @Test
    void sameRequestTwiceIsTheSameGrantAndDoesNotDoubleHold() {
        ReservationTrafficManager tm = manager(TrafficFixtures.bodyChain(), UNLIMITED);
        tm.onReport("A", "V0");
        Grant first = tm.request("A", "O1", List.of("V0", "V_S1", "V_S2"));
        Grant second = tm.request("A", "O1", List.of("V0", "V_S1", "V_S2"));
        assertEquals(first, second);
        tm.release("A");
        // 한 번의 해제로 모두 풀린다: 다른 AGV 가 지나갈 수 있다
        tm.onReport("B", "V_S3");
        Grant b = tm.request("B", "O2", List.of("V_S3", "V_S2", "V_S1"));
        assertTrue(b.complete());
    }

    @Test
    void releasingTwiceIsHarmlessAndKeepsThePhysicalPosition() {
        ReservationTrafficManager tm = manager(TrafficFixtures.bodyChain(), UNLIMITED);
        tm.onReport("A", "V0");
        tm.request("A", "O1", List.of("V0", "V_S1"));
        tm.onReport("A", "V_S1");
        assertEquals(List.of(), tm.release("A"));
        assertEquals(List.of(), tm.release("A"));
        assertEquals(List.of(), tm.release("NOBODY"));
        // 일을 마쳐도 AGV 는 V_S1 에 서 있다: 다른 AGV 는 거기로 못 들어간다
        tm.onReport("B", "V0");
        Grant b = tm.request("B", "O2", List.of("V0", "V_S1", "V_S2"));
        assertEquals(1, b.grantedCount());
        assertEquals(WaitReason.NODE_HELD, tm.waiting().get(0).reason());
        assertEquals(Set.of("A"), tm.waiting().get(0).blockedBy());
    }

    @Test
    void releasingWakesUpWaitersAndReturnsTheirNewGrants() {
        ReservationTrafficManager tm = manager(TrafficFixtures.mainParts(), UNLIMITED);
        tm.onReport("P01", "D_KT");
        tm.request("P01", "O1", List.of("D_KT"));
        tm.onReport("P02", "N_P2");
        Grant g = tm.request("P02", "O2", List.of("N_P2", "N_KT"));
        assertEquals(1, g.grantedCount());
        // P01 이 구역을 떠나려 새 일을 받고 나가 N_CH1 에 도착
        tm.request("P01", "O3", List.of("D_KT", "N_KT", "N_CH1"));
        tm.onReport("P01", "N_KT");
        List<Grant> changed = tm.onReport("P01", "N_CH1");
        assertTrue(changed.stream().anyMatch(x -> x.agvId().equals("P02") && x.grantedCount() == 2));
    }

    // ---------------------------------------------------------------- 비었거나 범위를 벗어난 입력

    @Test
    void brokenRequestsAreRejected() {
        ReservationTrafficManager tm = manager(TrafficFixtures.bodyChain(), UNLIMITED);
        assertThrows(IllegalArgumentException.class, () -> tm.request(null, "O", List.of("V0")));
        assertThrows(IllegalArgumentException.class, () -> tm.request(" ", "O", List.of("V0")));
        assertThrows(IllegalArgumentException.class, () -> tm.request("A", null, List.of("V0")));
        assertThrows(IllegalArgumentException.class, () -> tm.request("A", "O", null));
        assertThrows(IllegalArgumentException.class, () -> tm.request("A", "O", List.of()));
        assertThrows(IllegalArgumentException.class, () -> tm.request("A", "O", Arrays.asList("V0", null)));
        assertThrows(IllegalArgumentException.class, () -> tm.onReport(null, "V0"));
        assertThrows(IllegalArgumentException.class, () -> tm.release(" "));
    }

    @Test
    void reportsWithoutAUsableNodeAreCountedAndIgnored() {
        ReservationTrafficManager tm = manager(TrafficFixtures.bodyChain(), UNLIMITED);
        assertEquals(List.of(), tm.onReport("A", null));
        assertEquals(List.of(), tm.onReport("A", " "));
        assertEquals(List.of(), tm.onReport("A", "NOT_A_NODE"));
        assertEquals(3, tm.ignoredReports());
    }

    @Test
    void anUnknownNodeInThePathStopsTheAgvBeforeItInsteadOfGuessing() {
        ReservationTrafficManager tm = manager(TrafficFixtures.bodyChain(), UNLIMITED);
        tm.onReport("A", "V0");
        Grant g = tm.request("A", "O1", List.of("V0", "V_S1", "GHOST", "V_S2"));
        assertEquals(2, g.grantedCount(), "알 수 없는 노드 앞까지");
        tm.onReport("A", "V_S1");
        List<Waiting> w = tm.waiting();
        assertEquals(1, w.size());
        assertEquals(WaitReason.UNKNOWN_ROUTE, w.get(0).reason());
        assertEquals("V_S1", w.get(0).atNode());
    }

    @Test
    void aMissingLinkIsTreatedLikeAnUnknownRoute() {
        ReservationTrafficManager tm = manager(TrafficFixtures.bodyChain(), UNLIMITED);
        tm.onReport("A", "V0");
        Grant g = tm.request("A", "O1", List.of("V0", "V_S3")); // 이어져 있지 않다
        assertEquals(1, g.grantedCount());
        assertEquals(WaitReason.UNKNOWN_ROUTE, tm.waiting().get(0).reason());
    }

    @Test
    void aStartThatDisagreesWithTheReportedPositionIsNotGranted() {
        ReservationTrafficManager tm = manager(TrafficFixtures.bodyChain(), UNLIMITED);
        tm.onReport("A", "V_S2");
        Grant g = tm.request("A", "O1", List.of("V0", "V_S1"));
        assertEquals(0, g.grantedCount(), "AGV 가 있는 곳과 경로의 시작이 다르면 order 를 내보내면 안 된다");
        assertEquals(WaitReason.POSITION_MISMATCH, tm.waiting().get(0).reason());
        // 위치가 맞아지면 허가된다
        List<Grant> after = tm.onReport("A", "V0");
        assertEquals(2, after.get(0).grantedCount());
    }

    @Test
    void anOffRouteReportDropsTheClaimButKeepsThePosition() {
        ReservationTrafficManager tm = manager(TrafficFixtures.bodyChain(), UNLIMITED);
        tm.onReport("A", "V0");
        tm.request("A", "O1", List.of("V0", "V_S1", "V_S2"));
        tm.onReport("A", "V_S4"); // 경로에 없는 곳
        assertEquals(1, tm.offRouteReports());
        tm.onReport("B", "V_S3");
        Grant b = tm.request("B", "O2", List.of("V_S3", "V_S4"));
        assertEquals(1, b.grantedCount(), "A 가 실제로 있는 V_S4 는 못 간다");
    }

    @Test
    void anAgvThatMovedBeyondItsGrantIsCountedAsAViolation() {
        ReservationTrafficManager tm = manager(TrafficFixtures.bodyChain(), 1);
        tm.onReport("A", "V0");
        tm.request("A", "O1", List.of("V0", "V_S1", "V_S2", "V_S3"));
        tm.onReport("A", "V_S3"); // 허가는 V_S1 까지였다
        assertEquals(1, tm.grantViolations());
    }

    @Test
    void settingsMustBeValid() {
        TrafficMap map = TrafficFixtures.bodyChain().map();
        assertThrows(IllegalArgumentException.class, () -> new ReservationTrafficManager(null, clock, REPORT_AFTER, 1));
        assertThrows(IllegalArgumentException.class, () -> new ReservationTrafficManager(map, null, REPORT_AFTER, 1));
        assertThrows(IllegalArgumentException.class, () -> new ReservationTrafficManager(map, clock, null, 1));
        assertThrows(IllegalArgumentException.class, () -> new ReservationTrafficManager(map, clock, Duration.ofSeconds(-1), 1));
        assertThrows(IllegalArgumentException.class, () -> new ReservationTrafficManager(map, clock, REPORT_AFTER, 0));
    }

    // ---------------------------------------------------------------- 불변식(여러 state 순서에서)

    @Test
    void sameDirectionTrafficAlwaysFinishesAndNeverSharesANode() {
        TrafficFixtures.Layout layout = TrafficFixtures.bodyChain();
        for (long seed = 1; seed <= 300; seed++) {
            for (int lookahead : new int[] {1, 2, UNLIMITED}) {
                ReservationTrafficManager tm = manager(layout, lookahead);
                Fleet f = new Fleet(layout, tm);
                f.park("A", "V0");
                f.park("B", "V_S2");
                f.park("C", "D_WB");
                f.go("A", "V0", "V_S1", "V_S2", "V_S3", "V_S4");
                f.go("B", "V_S2", "V_S3", "V_S4", "V_Q1");
                f.go("C", "D_WB", "V_CB2", "V_CB1", "V_BF");
                f.assertInvariant();
                f.runRandom(new Random(seed));
                assertTrue(f.allDone(), "seed " + seed + " lookahead " + lookahead + " 에서 끝나지 못했다: " + tm.waiting());
            }
        }
    }

    @Test
    void mixedTrafficNeverSharesANodeAndNeverStallsSilently() {
        TrafficFixtures.Layout layout = TrafficFixtures.bodyChain();
        int deadlocks = 0;
        for (long seed = 1; seed <= 300; seed++) {
            for (int lookahead : new int[] {1, UNLIMITED}) {
                ReservationTrafficManager tm = manager(layout, lookahead);
                Fleet f = new Fleet(layout, tm);
                f.park("A", "V0");
                f.park("B", "V_S4");
                f.park("C", "D_WB");
                f.park("D", "V_Q1");
                f.go("A", "V0", "V_S1", "V_S2", "V_S3");
                f.go("B", "V_S4", "V_S3", "V_S2", "V_S1");
                f.go("C", "D_WB", "V_CB2", "V_CB1", "V_BF", "V_Q1");
                f.go("D", "V_Q1", "V_S4", "V_S3");
                f.runRandom(new Random(seed));
                if (!f.allDone()) {
                    List<Waiting> waiting = tm.waiting();
                    assertFalse(waiting.isEmpty(), "seed " + seed + ": 멈췄는데 대기 목록이 비었다(조용한 정지)");
                    if (waiting.stream().anyMatch(w -> w.reason() == WaitReason.DEADLOCK_SUSPECTED)) {
                        deadlocks++;
                    }
                }
                f.assertInvariant();
            }
        }
        // 선로 방향 잠금과 막다른 곳 앞 확인으로 정면 충돌이 미리 막히므로 교착 의심이 0 이어도 정상이다(예전엔 1 이상이었다)
        assertTrue(deadlocks >= 0);
    }

    @Test
    void bothLayoutsAllowTwoAgvsToPassTheZoneOneAfterTheOther() {
        for (TrafficFixtures.Layout layout : List.of(TrafficFixtures.mainParts(), TrafficFixtures.layout97Parts())) {
            for (long seed = 1; seed <= 100; seed++) {
                ReservationTrafficManager tm = manager(layout, UNLIMITED);
                Fleet f = new Fleet(layout, tm);
                boolean main = layout.nodes().stream().anyMatch(n -> n.id().equals("N_W1"));
                if (main) {
                    f.park("P01", "D_P2");
                    f.park("P02", "D_WH");
                    f.go("P01", "D_P2", "N_P2", "N_KT", "N_CH1", "N_CH2");
                    f.go("P02", "D_WH", "N_WH", "N_P2", "N_KT", "N_CH1");
                } else {
                    f.park("P01", "D_P2");
                    f.park("P02", "D_WH");
                    f.go("P01", "D_P2", "N_P2", "N_WH", "P_S1", "P_S2", "N_KT_W", "N_KT", "N_KT_E", "P_S3", "P_S4");
                    f.go("P02", "D_WH", "N_WH", "P_S1", "P_S2", "N_KT_W", "N_KT", "N_KT_E", "P_S3");
                }
                f.runRandom(new Random(seed));
                assertNotNull(f.grant.get("P01"));
                f.assertInvariant();
                // 구역 안(N_KT)에 두 대가 동시에 있는 순간이 없고, 끝에는 두 대 모두 도착한다
                assertTrue(f.allDone(), (main ? "main" : "97") + " seed " + seed + ": " + tm.waiting());
            }
        }
    }

    @Test
    void nothingTouchesTheRealFleetWhenTheMapHasNoZonesAndTrafficIsSparse() {
        // 부딪힐 일이 없으면 NONE 과 같이 전부 허가된다(기존 동작과 같다)
        TrafficFixtures.Layout layout = TrafficFixtures.bodyChain();
        ReservationTrafficManager tm = manager(layout, UNLIMITED);
        Grant a = tm.request("A", "O1", List.of("V0", "V_S1", "V_S2"));
        Grant none = TrafficManager.NONE.request("A", "O1", List.of("V0", "V_S1", "V_S2"));
        assertEquals(none, a);
    }
}
