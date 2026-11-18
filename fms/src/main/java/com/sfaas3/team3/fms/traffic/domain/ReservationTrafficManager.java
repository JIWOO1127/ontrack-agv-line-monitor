package com.sfaas3.team3.fms.traffic.domain;

import com.sfaas3.team3.fms.traffic.domain.ReservationTable.Need;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 예약표 기반 {@link TrafficManager}. 순수 Java, 시각은 주입된 {@link Clock}.
 *
 * <p>동작(설계안 D)
 * <ul>
 *   <li>AGV 의 경로를 간선 한 걸음씩 본다. 한 걸음에 필요한 것 — 그 간선이 속한 구간의 방향 잠금, 간선이 구역이면 그 구역,
 *       들어가는 노드(와 그 노드가 안인 구역) — 을 <b>한꺼번에 얻거나 하나도 못 얻는다</b>.</li>
 *   <li>한 번에 몇 걸음까지 앞서 잡을지는 설정값(lookaheadUnits)이다. 막히면 그 앞에서 멈추고(허가는 거기까지), 기다리는 동안
 *       더 잡지 않는다. 지금 서 있는 곳과 이미 허가받은 걸음의 자원만 쥔다.</li>
 *   <li>AGV 가 노드에 도착했다고 보고하면 지나온 자원을 놓는다. 놓은 것을 기다리던 AGV 는 먼저 기다린 순서로 풀린다.</li>
 *   <li>일이 끝나(release) 경로가 없어도 AGV 는 마지막으로 보고한 노드에 서 있는 것으로 본다(그 노드의 점유는 남는다).</li>
 *   <li>서로 기다리는 순환은 {@link DeadlockDetector}가 찾아 {@link WaitReason#DEADLOCK_SUSPECTED}로 표시만 한다.
 *       자동으로 후진시키거나 순서를 바꾸지 않는다.</li>
 * </ul>
 *
 * <p>모든 공개 메서드는 동기화되어 있다. 시각 판단(대기 시작·알림 임계)은 주입된 Clock 으로만 한다.
 */
public final class ReservationTrafficManager implements TrafficManager {

    private static final class AgvState {
        final String id;
        String pos; // 마지막으로 알려진 노드(사실)
        Claim claim;

        AgvState(String id) {
            this.id = id;
        }
    }

    private static final class Claim {
        final String orderKey;
        final List<String> path;
        final long seq; // 먼저 요청한 순서(대기자를 풀어 줄 때의 순서)
        int p;          // 도착을 확인한 마지막 경로 위치
        int g = -1;     // 허가한 마지막 경로 위치(-1: 아직 아무것도)
        int reported;   // 지금까지 돌려준 grantedCount
        boolean blocked;
        WaitReason staticReason;
        Instant waitSince;

        Claim(String orderKey, List<String> path, long seq) {
            this.orderKey = orderKey;
            this.path = path;
            this.seq = seq;
        }

        int last() {
            return path.size() - 1;
        }
    }

    private final TrafficMap map;
    private final Clock clock;
    private final Duration reportAfter;
    private final int lookaheadUnits;
    private final ReservationTable table;
    private final Map<String, AgvState> agvs = new ConcurrentHashMap<>();
    private long claimSeq;
    private int ignoredReports;
    private int offRouteReports;
    private int grantViolations;

    /**
     * @param reportAfter    이만큼 기다려야 {@link #reportableWaiting()}에 오른다(교착 의심은 제외). 0 이상
     * @param lookaheadUnits 한 AGV 가 지금 위치보다 몇 걸음(간선) 앞까지 허가받을 수 있는가. 1 이상,
     *                       {@link Integer#MAX_VALUE}면 경로 끝까지
     */
    public ReservationTrafficManager(TrafficMap map, Clock clock, Duration reportAfter, int lookaheadUnits) {
        if (map == null || clock == null || reportAfter == null) {
            throw new IllegalArgumentException("map, clock, reportAfter 는 null 일 수 없다");
        }
        this.map = map;
        this.clock = clock;
        this.reportAfter = reportAfter;
        if (reportAfter.isNegative()) {
            throw new IllegalArgumentException("reportAfter 는 0 이상이어야 한다");
        }
        if (lookaheadUnits < 1) {
            throw new IllegalArgumentException("lookaheadUnits 는 1 이상이어야 한다");
        }
        this.lookaheadUnits = lookaheadUnits;
        this.table = new ReservationTable(map::capacity);
    }

    // ------------------------------------------------------------------ 입구

    @Override
    public synchronized Grant request(String agvId, String orderKey, List<String> path) {
        if (agvId == null || agvId.isBlank() || orderKey == null || orderKey.isBlank()) {
            throw new IllegalArgumentException("agvId·orderKey 가 비었다");
        }
        if (path == null || path.isEmpty() || path.stream().anyMatch(n -> n == null || n.isBlank())) {
            throw new IllegalArgumentException("경로가 비었거나 빈 노드가 있다");
        }
        AgvState a = agvs.computeIfAbsent(agvId, AgvState::new);
        if (a.claim != null && a.claim.orderKey.equals(orderKey) && a.claim.path.equals(path)) {
            return grantOf(a);
        }
        if (a.pos == null && map.hasNode(path.get(0))) {
            a.pos = path.get(0);
        }
        a.claim = new Claim(orderKey, List.copyOf(path), ++claimSeq);
        table.replaceHoldings(agvId, holdingsOf(a));
        advance(a);
        a.claim.reported = a.claim.g + 1;
        return grantOf(a);
    }

    @Override
    public synchronized List<Grant> onReport(String agvId, String lastNodeId) {
        if (agvId == null || agvId.isBlank()) {
            throw new IllegalArgumentException("agvId 가 비었다");
        }
        if (lastNodeId == null || lastNodeId.isBlank() || !map.hasNode(lastNodeId)) {
            ignoredReports++;
            return List.of();
        }
        AgvState a = agvs.computeIfAbsent(agvId, AgvState::new);
        a.pos = lastNodeId;
        Claim c = a.claim;
        if (c != null && c.g >= 0) {
            int idx = -1;
            for (int i = c.p; i < c.path.size(); i++) {
                if (c.path.get(i).equals(lastNodeId)) {
                    idx = i;
                    break;
                }
            }
            if (idx < 0) {
                offRouteReports++; // 경로 밖으로 나갔다: 일은 놓고 AGV 가 있는 곳만 남긴다
                a.claim = null;
            } else {
                c.p = idx;
                if (idx > c.g) {
                    grantViolations++; // 허가보다 멀리 갔다. 사실을 따라 허가 범위를 넓혀 점유를 맞춘다
                    c.g = idx;
                }
            }
        }
        table.replaceHoldings(agvId, holdingsOf(a));
        return advanceAll();
    }

    @Override
    public synchronized List<Grant> release(String agvId) {
        if (agvId == null || agvId.isBlank()) {
            throw new IllegalArgumentException("agvId 가 비었다");
        }
        AgvState a = agvs.get(agvId);
        if (a == null) {
            return List.of();
        }
        a.claim = null;
        table.replaceHoldings(agvId, holdingsOf(a));
        return advanceAll();
    }

    @Override
    public synchronized List<Grant> tick() {
        return advanceAll();
    }

    @Override
    public synchronized List<Waiting> waiting() {
        Map<String, Waiting> byAgv = new LinkedHashMap<>();
        Map<String, Set<String>> waitsFor = new LinkedHashMap<>();
        for (AgvState a : agvs.values()) {
            Claim c = a.claim;
            if (c == null || !isStuck(c)) {
                continue;
            }
            WaitReason reason;
            Set<String> blockedBy = Set.of();
            if (c.staticReason != null) {
                reason = c.staticReason;
            } else {
                Optional<List<Need>> needs = stepNeeds(c.path, c.g);
                Optional<Need> first = needs.flatMap(n -> table.firstBlocked(a.id, n));
                blockedBy = needs.map(n -> table.blockers(a.id, n)).orElse(Set.of());
                reason = first.map(n -> switch (n.resource().kind()) {
                    case ZONE -> WaitReason.ZONE_HELD;
                    case CORRIDOR -> WaitReason.CORRIDOR_OPPOSITE;
                    case NODE -> WaitReason.NODE_HELD;
                }).orElse(WaitReason.NODE_HELD);
                waitsFor.put(a.id, blockedBy);
            }
            String at = a.pos != null ? a.pos : c.path.get(Math.max(c.p, 0));
            byAgv.put(a.id, new Waiting(a.id, c.orderKey, reason, at, blockedBy, c.waitSince));
        }
        Set<String> inCycle = new LinkedHashSet<>();
        for (List<String> cycle : DeadlockDetector.findCycles(waitsFor)) {
            inCycle.addAll(cycle);
        }
        List<Waiting> out = new ArrayList<>();
        for (Waiting w : byAgv.values()) {
            out.add(inCycle.contains(w.agvId())
                    ? new Waiting(w.agvId(), w.orderKey(), WaitReason.DEADLOCK_SUSPECTED, w.atNode(), w.blockedBy(), w.since())
                    : w);
        }
        out.sort(Comparator.comparing(Waiting::since).thenComparing(Waiting::agvId));
        return List.copyOf(out);
    }

    @Override
    public synchronized List<Waiting> reportableWaiting() {
        Instant now = clock.instant();
        List<Waiting> out = new ArrayList<>();
        for (Waiting w : waiting()) {
            if (w.reason() == WaitReason.DEADLOCK_SUSPECTED || !w.since().plus(reportAfter).isAfter(now)) {
                out.add(w);
            }
        }
        return List.copyOf(out);
    }

    // ------------------------------------------------------------------ 진단용 숫자

    /** 위치를 알 수 없어 버린 보고 수(노드 없음·모르는 노드). */
    public synchronized int ignoredReports() {
        return ignoredReports;
    }

    /** 경로에 없는 노드를 보고해 일을 놓은 횟수. */
    public synchronized int offRouteReports() {
        return offRouteReports;
    }

    /** 허가받지 않은 곳까지 갔다고 보고한 횟수. 0 이어야 정상이다. */
    public synchronized int grantViolations() {
        return grantViolations;
    }

    // ------------------------------------------------------------------ 안쪽

    private Grant grantOf(AgvState a) {
        Claim c = a.claim;
        return new Grant(a.id, c.orderKey, c.g + 1, c.g == c.last());
    }

    /** 기다리는 AGV 를 먼저 요청한 순서로 한 번씩 다시 평가한다(놓기만 했으므로 한 번이면 충분하다). */
    private List<Grant> advanceAll() {
        List<AgvState> waiting = new ArrayList<>();
        for (AgvState a : agvs.values()) {
            if (a.claim != null) {
                waiting.add(a);
            }
        }
        waiting.sort(Comparator.comparingLong(a -> a.claim.seq));
        List<Grant> changed = new ArrayList<>();
        for (AgvState a : waiting) {
            Claim c = a.claim;
            advance(a);
            if (c.g + 1 > c.reported) {
                c.reported = c.g + 1;
                changed.add(grantOf(a));
            }
        }
        return List.copyOf(changed);
    }

    private void advance(AgvState a) {
        Claim c = a.claim;
        c.blocked = false;
        c.staticReason = null;
        if (c.g < 0) {
            String start = c.path.get(0);
            if (!map.hasNode(start)) {
                c.staticReason = WaitReason.UNKNOWN_ROUTE;
                refreshStuck(c);
                return;
            }
            if (a.pos == null) {
                a.pos = start;
            }
            if (!start.equals(a.pos)) {
                c.staticReason = WaitReason.POSITION_MISMATCH;
                refreshStuck(c);
                return;
            }
            c.g = 0;
            c.p = 0;
            table.replaceHoldings(a.id, holdingsOf(a));
        }
        while (c.g < c.last() && c.g - c.p < lookaheadUnits) {
            Optional<List<Need>> needs = stepNeeds(c.path, c.g);
            if (needs.isEmpty()) {
                c.staticReason = WaitReason.UNKNOWN_ROUTE;
                c.blocked = true;
                break;
            }
            if (!table.canAcquire(a.id, needs.get())) {
                c.blocked = true;
                break;
            }
            c.g++;
            table.replaceHoldings(a.id, holdingsOf(a));
        }
        refreshStuck(c);
    }

    private static boolean isStuck(Claim c) {
        return (c.staticReason != null || c.blocked) && c.p >= c.g && c.g < c.last();
    }

    private void refreshStuck(Claim c) {
        if (isStuck(c)) {
            if (c.waitSince == null) {
                c.waitSince = clock.instant();
            }
        } else {
            c.waitSince = null;
        }
    }

    /** 지금 AGV 가 쥐고 있어야 하는 것: 서 있는 노드(와 그 노드가 안인 구역) + 허가받은 앞길. */
    private Set<Need> holdingsOf(AgvState a) {
        Set<Need> needs = new LinkedHashSet<>();
        if (a.pos != null && map.hasNode(a.pos)) {
            addNode(needs, a.pos);
        }
        Claim c = a.claim;
        if (c != null && c.g >= 0) {
            for (int k = c.p; k < c.g; k++) {
                stepNeeds(c.path, k).ifPresent(needs::addAll);
            }
        }
        return needs;
    }

    private void addNode(Set<Need> needs, String node) {
        needs.add(Need.node(node));
        for (String z : map.zonesOfNode(node)) {
            needs.add(Need.zone(z));
        }
    }

    /** 경로의 k → k+1 한 걸음에 필요한 것. 노드를 모르거나 이어져 있지 않으면 비어 있다. */
    private Optional<List<Need>> stepNeeds(List<String> path, int k) {
        String from = path.get(k);
        String to = path.get(k + 1);
        Optional<TrafficMap.Step> step = map.stepOf(from, to);
        if (step.isEmpty()) {
            return Optional.empty();
        }
        Set<Need> needs = new LinkedHashSet<>();
        needs.add(Need.corridor(step.get().corridorId(), step.get().direction()));
        map.zoneOfLink(from, to).ifPresent(z -> needs.add(Need.zone(z)));
        addNode(needs, to);
        return Optional.of(List.copyOf(needs));
    }
}
