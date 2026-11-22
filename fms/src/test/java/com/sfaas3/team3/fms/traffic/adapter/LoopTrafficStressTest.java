package com.sfaas3.team3.fms.traffic.adapter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.sfaas3.team3.fms.common.JsonSupport;
import com.sfaas3.team3.fms.masterdata.adapter.MasterDataLoader;
import com.sfaas3.team3.fms.masterdata.domain.Edge;
import com.sfaas3.team3.fms.masterdata.domain.MasterData;
import com.sfaas3.team3.fms.route.domain.RouteFinder;
import com.sfaas3.team3.fms.traffic.domain.ReservationTrafficManager;
import com.sfaas3.team3.fms.traffic.domain.TrafficManager.Grant;
import com.sfaas3.team3.fms.traffic.domain.TrafficManager.WaitReason;
import com.sfaas3.team3.fms.traffic.domain.TrafficManager.Waiting;
import com.sfaas3.team3.fms.traffic.domain.TrafficMap;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * 스트레스(T3-109, ADR-0023): 새 지도 + 실제 {@link ReservationTrafficManager}(lookahead 2, 알림 3초 = 운영 기본값) + 가짜 시계.
 * 차체 4대·부품 2대가 자기 통로망의 스테이션 사이를 무작위로 오간다. 허가된 만큼만 한 노드씩 움직이고(도착하면 onReport,
 * 일이 끝나면 release), 다음 일은 다른 AGV 가 서 있거나 가는 중인 스테이션을 고르지 않는다(FMS 가 셀 하나에 한 대만 보내는 것과 같다).
 *
 * <p>기대: 교착 의심 0, grantViolations 0, 모든 AGV 가 일을 계속 끝낸다(진행 멈춤 없음), 정지 금지 노드에 일 중인 AGV 가 서 있는 순간 0.
 * 숫자(속도 1.2 m/s, 머무는 시간 10~60초, 시드, 시뮬레이션 4시간)는 이 시험에서 정한 값이다.
 */
class LoopTrafficStressTest {
    static final Path LOOP = Path.of("..", "docs", "design", "master-data-loop");
    static final double SPEED_MPS = 1.2;
    static final double HOURS = 4;
    static final double MAX_GAP_S = 15 * 60; // 한 AGV 가 이보다 오래 일을 못 끝내면 진행이 멈춘 것으로 본다

    private static final class MutableClock extends Clock {
        private final Instant start = Instant.parse("2026-11-22T00:00:00Z");
        private Instant now = start;

        void setSeconds(double s) {
            now = start.plusMillis(Math.round(s * 1000));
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

    private static final class Agv {
        final String id;
        final String network;
        final List<String> targets;
        String pos;
        List<String> path; // 일 중일 때만
        String dest;
        int idx;
        int granted;
        boolean inTransit;
        double eventAt; // 도착 시각(이동 중) 또는 다음 일을 고를 시각(쉬는 중)
        int jobsDone;
        double lastDone;
        double maxGap;

        Agv(String id, String network, List<String> targets, String home) {
            this.id = id;
            this.network = network;
            this.targets = targets;
            this.pos = home;
        }

        boolean canMove() {
            return path != null && !inTransit && idx + 1 < granted && idx + 1 < path.size();
        }
    }

    @Test
    void sixAgvsKeepWorkingForHoursWithoutDeadlockOrStoppingOnAJunction() throws Exception {
        for (long seed : new long[] {109, 2026}) {
            run(seed);
        }
    }

    private void run(long seed) throws Exception {
        MasterData md = MasterDataLoader.load(LOOP);
        TrafficMap map = TrafficMapLoader.load(LOOP);
        RouteFinder routes = new RouteFinder(md.graph());
        MutableClock clock = new MutableClock();
        ReservationTrafficManager tm = new ReservationTrafficManager(map, clock, Duration.ofSeconds(3), 2);
        Random rnd = new Random(seed);

        Map<String, String> homes = TrafficMapLoader.homeNodes(LOOP);
        Map<String, Agv> fleet = new LinkedHashMap<>();
        for (MasterData.AgvProfile p : md.agvs().values()) {
            fleet.put(p.agvId(), new Agv(p.agvId(), p.network(), targetsOf(p.network(), homes.get(p.agvId())),
                    homes.get(p.agvId())));
        }
        for (Agv a : fleet.values()) {
            tm.onReport(a.id, a.pos);
            a.eventAt = rnd.nextDouble() * 10;
        }

        double now = 0;
        int events = 0;
        int deadlockMoments = 0;
        int noStopStops = 0;
        String firstProblem = null;
        while (now < HOURS * 3600) {
            for (Agv a : fleet.values()) { // 허가가 있으면 바로 다음 노드로 출발한다
                if (a.canMove()) {
                    a.inTransit = true;
                    a.eventAt = now + length(md, a.path.get(a.idx), a.path.get(a.idx + 1)) / SPEED_MPS;
                }
            }
            for (Agv a : fleet.values()) { // 일 중인데 정지 금지 노드에 서 있다(출발하지 못함)
                if (a.path != null && !a.inTransit && map.isNoStop(a.pos)) {
                    noStopStops++;
                    firstProblem = firstProblem != null ? firstProblem
                            : "t=" + now + " " + a.id + " 가 정지 금지 노드 " + a.pos + " 에 섰다";
                }
            }
            Agv next = null;
            for (Agv a : fleet.values()) {
                boolean hasEvent = a.inTransit || a.path == null;
                if (hasEvent && (next == null || a.eventAt < next.eventAt)) {
                    next = a;
                }
            }
            if (next == null) {
                fail("seed " + seed + " t=" + now + ": 모든 AGV 가 멈췄다. 대기: " + tm.waiting());
            }
            now = Math.max(now, next.eventAt);
            clock.setSeconds(now);
            events++;
            if (next.inTransit) {
                next.inTransit = false;
                next.idx++;
                next.pos = next.path.get(next.idx);
                apply(fleet, tm.onReport(next.id, next.pos));
                if (next.idx == next.path.size() - 1) {
                    apply(fleet, tm.release(next.id));
                    next.path = null;
                    next.dest = null;
                    next.jobsDone++;
                    next.maxGap = Math.max(next.maxGap, now - next.lastDone);
                    next.lastDone = now;
                    next.eventAt = now + 10 + rnd.nextDouble() * 50; // 싣고 내리는 시간
                }
            } else {
                startJob(next, fleet, routes, tm, rnd, now);
            }

            for (Waiting w : tm.waiting()) {
                if (w.reason() == WaitReason.DEADLOCK_SUSPECTED) {
                    deadlockMoments++;
                    firstProblem = firstProblem != null ? firstProblem : "t=" + now + " 교착 의심: " + tm.waiting();
                    break;
                }
            }
            for (Agv a : fleet.values()) {
                if (now - a.lastDone > MAX_GAP_S) {
                    fail("seed " + seed + " t=" + now + ": " + a.id + " 가 " + MAX_GAP_S + "초 넘게 일을 못 끝냈다("
                            + a.pos + ", 경로 " + a.path + ", 허가 " + a.granted + "). 대기: " + tm.waiting());
                }
            }
            assertNoSharedNodes(map, fleet, seed, now);
        }

        String summary = "seed " + seed + ": 사건 " + events + "개, 끝낸 일 "
                + fleet.values().stream().map(a -> a.id + "=" + a.jobsDone + "(최대 간격 " + Math.round(a.maxGap) + "초)")
                        .toList();
        System.out.println("[LoopTrafficStressTest] " + summary);
        assertEquals(0, deadlockMoments, summary + " / " + firstProblem);
        assertEquals(0, noStopStops, summary + " / " + firstProblem);
        assertEquals(0, tm.grantViolations(), summary);
        assertEquals(0, tm.offRouteReports(), summary);
        for (Agv a : fleet.values()) {
            assertTrue(a.jobsDone >= 20, summary);
        }
    }

    private static void startJob(Agv a, Map<String, Agv> fleet, RouteFinder routes, ReservationTrafficManager tm,
            Random rnd, double now) {
        List<String> free = new ArrayList<>();
        for (String t : a.targets) {
            boolean taken = t.equals(a.pos);
            for (Agv o : fleet.values()) {
                taken |= o != a && (t.equals(o.pos) || t.equals(o.dest));
            }
            if (!taken) {
                free.add(t);
            }
        }
        if (free.isEmpty()) {
            a.eventAt = now + 5;
            return;
        }
        a.dest = free.get(rnd.nextInt(free.size()));
        a.path = routes.find(a.pos, a.dest, a.network).nodePath();
        a.idx = 0;
        Grant g = tm.request(a.id, "O-" + a.id + "-" + a.jobsDone, a.path);
        a.granted = g.grantedCount();
    }

    private static void apply(Map<String, Agv> fleet, List<Grant> changed) {
        for (Grant g : changed) {
            Agv a = fleet.get(g.agvId());
            if (a.path != null) {
                a.granted = g.grantedCount();
            }
        }
    }

    private static void assertNoSharedNodes(TrafficMap map, Map<String, Agv> fleet, long seed, double now) {
        Map<String, String> at = new HashMap<>();
        Map<String, String> inZone = new HashMap<>();
        for (Agv a : fleet.values()) {
            if (map.capacity(a.pos) == 1) {
                String other = at.put(a.pos, a.id);
                assertEquals(null, other, "seed " + seed + " t=" + now + ": 같은 노드에 두 대 " + a.pos);
            }
            for (String z : map.zonesOfNode(a.pos)) {
                String other = inZone.put(z, a.id);
                assertEquals(null, other, "seed " + seed + " t=" + now + ": 구역 " + z + " 안에 두 대");
            }
        }
    }

    private static double length(MasterData md, String from, String to) {
        for (Edge e : md.graph().edgesFrom(from)) {
            if (e.to().equals(to)) {
                return e.lengthM();
            }
        }
        throw new IllegalStateException("간선 없음: " + from + "->" + to);
    }

    /** 그 통로망의 스테이션 노드. 대기 자리는 자기 것만 넣는다(대기 자리는 AGV 마다 따로다). */
    private static List<String> targetsOf(String network, String home) throws Exception {
        JsonNode rows = JsonSupport.readObject(
                Files.readString(LOOP.resolve("stations.json"), StandardCharsets.UTF_8)).get("rows");
        List<String> out = new ArrayList<>();
        for (JsonNode s : rows) {
            String node = s.get("node_id").asString();
            boolean park = "대기".equals(s.get("station_type").asString());
            if (network.equals(s.get("agv_kind").asString()) && (!park || node.equals(home))) {
                out.add(node);
            }
        }
        return out;
    }
}
