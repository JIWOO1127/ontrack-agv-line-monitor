package com.sfaas3.team3.fms.fleet.domain;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * AGV 현재 위치·쉬는지·배터리·오류와 통신 상태. 순수 Java, 시각은 주입된 {@link Clock}.
 *
 * <p>통신 끊김: 마지막 state 로부터 commLost(기본 5초)를 <b>넘기면</b> 끊김(5초 "안에" 오면 정상),
 * 또는 connection 메시지가 OFFLINE/CONNECTIONBROKEN 이면 즉시 끊김. state 를 한 번도 못 받았으면 NEVER_SEEN
 * (위치를 모르므로 배차 후보가 아니다 — 알 수 없는 것을 정상으로 가정하지 않는다).
 */
public final class FleetRegistry {

    public enum Link { NEVER_SEEN, ONLINE, LOST }

    /** VDA 5050 connection 의 connectionState. */
    public enum ConnectionState { ONLINE, OFFLINE, CONNECTIONBROKEN }

    /** state.actionStates 의 한 줄. {@code errorType} 는 FAILED 일 때 이 actionId 를 가리키는 errors 의 errorType(없으면 null). */
    public record ActionResult(String actionId, String actionType, String status, String errorType) {}

    /**
     * @param orderFinished order 의 남은 노드/간선이 없고 order 의 액션이 모두 끝남(instantActions 결과는 보지 않는다)
     * @param actions       state.actionStates (instantActions 결과 포함)
     * @param paused        state.paused
     * @param loaded        state.loads 가 비어 있지 않음
     * @param routeEmpty    nodeStates·edgeStates 가 모두 비어 있음
     * @param pendingNodes  nodeStates 에 남은 노드 ID(순서대로). 모르면 빈 목록
     */
    public record AgvReport(String agvId, String orderId, String lastNodeId, boolean driving, Double batteryPct,
                            int errorCount, boolean orderFinished, List<ActionResult> actions, boolean paused,
                            boolean loaded, boolean routeEmpty, List<String> pendingNodes,
                            List<String> loadIds) {
        public AgvReport {
            actions = actions == null ? List.of() : List.copyOf(actions);
            pendingNodes = pendingNodes == null ? null : List.copyOf(pendingNodes); // null = 경로 미확인
            loadIds = loadIds == null ? null : List.copyOf(loadIds); // null = 적재물 ID 를 모른다
        }

        public AgvReport(String agvId, String orderId, String lastNodeId, boolean driving, Double batteryPct,
                         int errorCount, boolean orderFinished, List<ActionResult> actions, boolean paused,
                         boolean loaded, boolean routeEmpty, List<String> pendingNodes) {
            this(agvId, orderId, lastNodeId, driving, batteryPct, errorCount, orderFinished, actions, paused,
                    loaded, routeEmpty, pendingNodes, null);
        }

        public AgvReport(String agvId, String orderId, String lastNodeId, boolean driving, Double batteryPct,
                         int errorCount, boolean orderFinished, List<ActionResult> actions, boolean paused,
                         boolean loaded, boolean routeEmpty) {
            this(agvId, orderId, lastNodeId, driving, batteryPct, errorCount, orderFinished, actions, paused,
                    loaded, routeEmpty, List.of());
        }

        /** instantActions 정보가 없는 보고(시험·단순 보고용). */
        public AgvReport(String agvId, String orderId, String lastNodeId, boolean driving, Double batteryPct,
                         int errorCount, boolean orderFinished) {
            this(agvId, orderId, lastNodeId, driving, batteryPct, errorCount, orderFinished, List.of(), false,
                    false, orderFinished);
        }
    }

    public record AgvSnapshot(String agvId, Link link, String lastNodeId, boolean driving, Double batteryPct,
                              int errorCount, String orderId, boolean orderFinished, Instant lastSeen) {
        /** 쉬는 AGV: 통신 정상, 오류 없음, 멈춰 있음, 위치를 안다. (task 보유 여부는 배차 쪽에서 따로 본다) */
        public boolean idle() {
            return link == Link.ONLINE && errorCount == 0 && !driving && lastNodeId != null;
        }
    }

    public record LinkChange(String agvId, Link from, Link to, Instant at) {}

    private static final class Entry {
        AgvReport last;
        Instant lastSeen;
        ConnectionState connection;
        Link reported = Link.NEVER_SEEN;
        String stillNode;   // 진행 없음 판정(T3-77): 빈 채로 서 있는 노드
        Instant stillSince; // 그 상태가 시작된 시각. 조건이 깨지면 null
    }

    private final Clock clock;
    private final Duration commLost;
    private final Duration reassignWait;
    private final Duration stallAfter;
    private final Map<String, Entry> agvs = new LinkedHashMap<>();
    /** 다른 AGV 에 task 를 넘긴 뒤 돌아온 AGV: 정리(취소 FINISHED 등)가 끝날 때까지 배차 후보가 아니다. */
    private final java.util.Set<String> quarantined = new java.util.HashSet<>();

    public FleetRegistry(Clock clock, Duration commLost, Collection<String> agvIds) {
        this(clock, commLost, Duration.ofSeconds(10), agvIds);
    }

    /** @param reassignWait 끊김 판정 뒤 재배정까지 더 기다리는 시간(마지막 state 기준 commLost + reassignWait) */
    public FleetRegistry(Clock clock, Duration commLost, Duration reassignWait, Collection<String> agvIds) {
        this(clock, commLost, reassignWait, Duration.ofSeconds(20), agvIds); // 운영 기준 행이 없을 때 20초(가정)
    }

    /** @param stallAfter 빈 채로 같은 노드에 서 있으면 진행 없음으로 보는 시간(운영 기준 "AGV 진행 없음 판정 시간") */
    public FleetRegistry(Clock clock, Duration commLost, Duration reassignWait, Duration stallAfter,
            Collection<String> agvIds) {
        this.clock = clock;
        this.commLost = commLost;
        this.reassignWait = reassignWait;
        this.stallAfter = stallAfter;
        for (String id : agvIds) {
            agvs.put(id, new Entry());
        }
    }

    /** @return 등록된 AGV 의 보고면 true, 모르는 AGV 면 무시하고 false */
    public boolean onReport(AgvReport r) {
        Entry e = agvs.get(r.agvId());
        if (e == null) {
            return false;
        }
        Instant now = clock.instant();
        boolean gap = e.lastSeen != null && Duration.between(e.lastSeen, now).compareTo(commLost) > 0;
        boolean still = !r.driving() && !r.paused() && !r.loaded() && r.lastNodeId() != null;
        if (!still) {
            e.stillNode = null;
            e.stillSince = null;
        } else if (gap || e.stillSince == null || !r.lastNodeId().equals(e.stillNode)) {
            e.stillNode = r.lastNodeId(); // 끊겼다 돌아왔거나 새로 섰다: 처음부터 다시 잰다
            e.stillSince = now;
        }
        e.last = r;
        e.lastSeen = now;
        return true;
    }

    public boolean onConnection(String agvId, ConnectionState s) {
        Entry e = agvs.get(agvId);
        if (e == null) {
            return false;
        }
        e.connection = s;
        if (s != ConnectionState.ONLINE) {
            e.stillSince = null; // 끊긴 사이의 시간은 진행 없음으로 세지 않는다
        }
        return true;
    }

    private Link linkOf(Entry e) {
        if (e.connection == ConnectionState.OFFLINE || e.connection == ConnectionState.CONNECTIONBROKEN) {
            return Link.LOST;
        }
        if (e.last == null) {
            return Link.NEVER_SEEN;
        }
        return Duration.between(e.lastSeen, clock.instant()).compareTo(commLost) > 0 ? Link.LOST : Link.ONLINE;
    }

    /** 마지막으로 받은 state 보고(없으면 empty). */
    public Optional<AgvReport> lastReport(String agvId) {
        Entry e = agvs.get(agvId);
        return e == null ? Optional.empty() : Optional.ofNullable(e.last);
    }

    /** 끊긴 상태이고 마지막 state 로부터 commLost + reassignWait 가 지났으면 true(15초 뒤). */
    public boolean reassignDue(String agvId) {
        Entry e = agvs.get(agvId);
        if (e == null || e.lastSeen == null || linkOf(e) != Link.LOST) {
            return false;
        }
        return Duration.between(e.lastSeen, clock.instant()).compareTo(commLost.plus(reassignWait)) >= 0;
    }

    /**
     * 진행 없음(T3-77): 통신 정상이고, 빈 채로·일시정지 없이 같은 노드에 stallAfter 이상 서 있으면 true.
     * task 단계 조건은 호출하는 쪽이 본다.
     */
    public boolean stallDue(String agvId) {
        Entry e = agvs.get(agvId);
        if (e == null || e.stillSince == null || linkOf(e) != Link.ONLINE) {
            return false;
        }
        return Duration.between(e.stillSince, clock.instant()).compareTo(stallAfter) >= 0;
    }

    /** order 를 보낸 때부터 다시 잰다(그 전에 쉬던 시간을 진행 없음으로 세지 않게). 서 있는 중이 아니면 그대로. */
    public void restartStallTimer(String agvId) {
        Entry e = agvs.get(agvId);
        if (e != null && e.stillSince != null) {
            e.stillSince = clock.instant();
        }
    }

    public void quarantine(String agvId) {
        quarantined.add(agvId);
    }

    public void release(String agvId) {
        quarantined.remove(agvId);
    }

    public boolean isQuarantined(String agvId) {
        return quarantined.contains(agvId);
    }

    public Optional<AgvSnapshot> snapshot(String agvId) {
        Entry e = agvs.get(agvId);
        if (e == null) {
            return Optional.empty();
        }
        AgvReport r = e.last;
        return Optional.of(new AgvSnapshot(agvId, linkOf(e), r == null ? null : r.lastNodeId(),
                r != null && r.driving(), r == null ? null : r.batteryPct(), r == null ? 0 : r.errorCount(),
                r == null ? null : r.orderId(), r != null && r.orderFinished(), e.lastSeen));
    }

    public List<AgvSnapshot> snapshots() {
        List<AgvSnapshot> out = new ArrayList<>();
        for (String id : agvs.keySet()) {
            snapshot(id).ifPresent(out::add);
        }
        return out;
    }

    /** 지난 sweep 이후 통신 상태가 바뀐 AGV(최초 NEVER_SEEN→ONLINE 포함). */
    public List<LinkChange> sweep() {
        List<LinkChange> changes = new ArrayList<>();
        Instant now = clock.instant();
        for (Map.Entry<String, Entry> me : agvs.entrySet()) {
            Link cur = linkOf(me.getValue());
            if (cur != me.getValue().reported) {
                changes.add(new LinkChange(me.getKey(), me.getValue().reported, cur, now));
                me.getValue().reported = cur;
            }
        }
        return changes;
    }
}
