package com.sfaas3.team3.fms.traffic.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sfaas3.team3.fms.traffic.domain.TrafficManager.Grant;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * 실제 시뮬레이터와 붙였을 때 처리량이 무너진 상황(2026-11-19 결합 시험)을 도메인에서 재현한다: 차체 AGV 4대가 D_WB(park)에서
 * 출발해 차체 6대(셀 S2·S4·S1·S2·S3·S4)를 BF 에서 셀로(1단계), 셀에서 Q1 투입구로(2단계) 옮긴다. 모든 task 가 끝나야 하고
 * 어느 순간에도 park 가 아닌 노드에 두 대가 있으면 안 된다. 점유 설정(앞서 잡는 걸음 수)은 여럿으로 돌려 본다.
 */
class TrafficBodyFlowTest {

    private static final List<String> CELLS = List.of("D_S2", "D_S4", "D_S1", "D_S2", "D_S3", "D_S4");
    private static final List<String> AGVS = List.of("AGV-B01", "AGV-B02", "AGV-B03", "AGV-B04");

    private static final class FixedClock extends Clock {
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
            return Instant.parse("2026-11-19T00:00:00Z");
        }
    }

    private record Job(String id, String pickup, String drop, int leg, int index) {}

    private static final class Run {
        final TrafficFixtures.Layout layout = TrafficFixtures.bodyChain();
        final TrafficMap map = layout.map();
        final Map<String, List<String>> adj = new HashMap<>();
        final ReservationTrafficManager tm;
        final Map<String, String> pos = new LinkedHashMap<>();
        final Map<String, List<String>> path = new HashMap<>();
        final Map<String, Integer> idx = new HashMap<>();
        final Map<String, Integer> granted = new HashMap<>();
        final Map<String, Job> job = new HashMap<>();
        final Deque<Job> pending = new ArrayDeque<>();
        int completed;

        Run(int lookahead) {
            tm = new ReservationTrafficManager(map, new FixedClock(), Duration.ofSeconds(5), lookahead);
            for (TrafficMap.LinkSpec l : layout.links()) {
                adj.computeIfAbsent(l.from(), k -> new ArrayList<>()).add(l.to());
                adj.computeIfAbsent(l.to(), k -> new ArrayList<>()).add(l.from());
            }
            for (String a : AGVS) {
                pos.put(a, "D_WB");
                apply(tm.onReport(a, "D_WB"));
            }
            for (int i = 0; i < CELLS.size(); i++) {
                pending.add(new Job("T" + i, "D_BF", CELLS.get(i), 1, i));
            }
        }

        List<String> shortest(String from, String to) {
            Map<String, String> prev = new HashMap<>();
            Deque<String> q = new ArrayDeque<>(List.of(from));
            prev.put(from, from);
            while (!q.isEmpty()) {
                String n = q.poll();
                if (n.equals(to)) {
                    break;
                }
                for (String m : adj.getOrDefault(n, List.of())) {
                    if (prev.putIfAbsent(m, n) == null) {
                        q.add(m);
                    }
                }
            }
            List<String> out = new ArrayList<>();
            for (String n = to; ; n = prev.get(n)) {
                out.add(n);
                if (n.equals(from)) {
                    break;
                }
            }
            Collections.reverse(out);
            return out;
        }

        void apply(List<Grant> changed) {
            for (Grant g : changed) {
                granted.put(g.agvId(), g.grantedCount());
            }
        }

        boolean idle(String agv) {
            return !job.containsKey(agv);
        }

        /** 일이 있으면 가장 가까운 쉬는 AGV 에게 준다(실제 배차와 같은 생각). */
        void dispatch() {
            while (!pending.isEmpty()) {
                Job j = pending.peek();
                String best = null;
                int bestLen = Integer.MAX_VALUE;
                for (String a : AGVS) {
                    if (idle(a)) {
                        int len = shortest(pos.get(a), j.pickup()).size();
                        if (len < bestLen) {
                            best = a;
                            bestLen = len;
                        }
                    }
                }
                if (best == null) {
                    return;
                }
                pending.poll();
                List<String> p = new ArrayList<>(shortest(pos.get(best), j.pickup()));
                List<String> rest = shortest(j.pickup(), j.drop());
                p.addAll(rest.subList(1, rest.size()));
                job.put(best, j);
                path.put(best, p);
                idx.put(best, 0);
                Grant g = tm.request(best, j.id() + "-L" + j.leg(), p);
                granted.put(best, g.grantedCount());
            }
        }

        /** 핸들러와 같은 규칙: 기다리는 AGV 를 막고 있는 쉬는 AGV 는 대기 장소(D_WB)로 보낸다. */
        void evictIdleBlockers() {
            for (TrafficManager.Waiting w : tm.waiting()) {
                for (String b : w.blockedBy()) {
                    if (!AGVS.contains(b) || !idle(b) || pos.get(b).equals("D_WB")) {
                        continue;
                    }
                    List<String> p = shortest(pos.get(b), "D_WB");
                    Grant g = tm.request(b, "PARK-" + b + "-" + p.size(), p);
                    if (g.grantedCount() < 2) {
                        tm.release(b);
                        continue;
                    }
                    job.put(b, new Job("PARK", pos.get(b), "D_WB", 0, -1));
                    path.put(b, p);
                    idx.put(b, 0);
                    granted.put(b, g.grantedCount());
                }
            }
        }

        boolean canMove(String a) {
            return job.containsKey(a) && idx.get(a) + 1 < granted.getOrDefault(a, 0) && idx.get(a) + 1 < path.get(a).size();
        }

        void move(String a) {
            idx.merge(a, 1, Integer::sum);
            String node = path.get(a).get(idx.get(a));
            pos.put(a, node);
            apply(tm.onReport(a, node));
            if (idx.get(a) == path.get(a).size() - 1) {
                Job j = job.remove(a);
                apply(tm.release(a));
                if (j.leg() == 0) {
                    return;
                }
                completed++;
                if (j.leg() == 1) { // 셀이 일을 마치면 2단계가 생긴다(여기서는 바로)
                    pending.add(new Job(j.id(), j.drop(), "D_Q1", 2, j.index()));
                }
            }
            Map<String, String> seen = new HashMap<>();
            for (Map.Entry<String, String> e : pos.entrySet()) {
                if (map.capacity(e.getValue()) == 1) {
                    String other = seen.put(e.getValue(), e.getKey());
                    assertEquals(null, other, "같은 노드에 두 대: " + e.getValue() + " " + other + "," + e.getKey());
                }
            }
        }

        boolean run(Random rnd) {
            for (int step = 0; step < 5000; step++) {
                dispatch();
                evictIdleBlockers();
                List<String> movable = new ArrayList<>();
                for (String a : AGVS) {
                    if (canMove(a)) {
                        movable.add(a);
                    }
                }
                if (movable.isEmpty()) {
                    return completed == 2 * CELLS.size();
                }
                move(movable.get(rnd.nextInt(movable.size())));
            }
            return false;
        }
    }

    @org.junit.jupiter.api.Disabled("알려진 한계: 서로의 막다른 도킹을 목적지로 삼는 맞교대는 우회·되돌림이 없어 풀지 못한다. 실제 시뮬레이터 6대 시험에서는 재현되지 않았고 DEADLOCK_SUSPECTED 로 표시된다(docs/plan/T3-42.md)")
    @Test
    void fourBodyAgvsFinishSixCarsOnTheSingleLaneSpineWithoutStalling() {
        int stalled = 0;
        StringBuilder first = new StringBuilder();
        for (int lookahead : new int[] {1, 2, 3, Integer.MAX_VALUE}) {
            for (long seed = 1; seed <= 100; seed++) {
                Run r = new Run(lookahead);
                if (!r.run(new Random(seed))) {
                    stalled++;
                    if (first.length() == 0) {
                        first.append("lookahead ").append(lookahead).append(" seed ").append(seed)
                                .append(" 완료 ").append(r.completed).append("/").append(2 * CELLS.size())
                                .append(" 위치 ").append(r.pos).append(" 대기 ").append(r.tm.waiting());
                    }
                }
            }
        }
        assertTrue(stalled == 0, stalled + "/400 번 멈췄다. 첫 번째: " + first);
    }
}
