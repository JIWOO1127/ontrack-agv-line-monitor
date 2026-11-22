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
 *   <li>교차로 정지 금지(T3-109, ADR-0023): 허가 끝이 {@link TrafficMap#isNoStop 정지 금지 노드}에 걸리면, 다음 정지 가능
 *       노드(또는 경로 끝)까지의 걸음을 묶음으로 보고 한꺼번에 얻거나 하나도 못 얻는다. lookahead 를 넘어도 묶음은 끝까지 준다.
 *       옛 지도(전부 양방향)에는 정지 금지 노드가 없어 한 걸음씩, 예전과 같다.</li>
 *   <li>서로 기다리는 순환은 {@link DeadlockDetector}가 찾아 {@link WaitReason#DEADLOCK_SUSPECTED}로 표시만 한다.
 *       회피 검사로 거절된 AGV 도 대기 그래프에 넣는다. 자동으로 후진시키거나 순서를 바꾸지 않는다.</li>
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
        Set<String> deniedBy = Set.of(); // 이 걸음을 잡으면 서로 기다리게 되는 상대(잡지 않고 기다린다)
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
    public synchronized List<Grant> onReport(String agvId, String lastNodeId, String orderId, Integer lastSeq) {
        AgvState known = agvs.get(agvId);
        Claim c = known == null ? null : known.claim;
        Integer hint = null;
        if (c != null && lastSeq != null && lastSeq >= 0 && lastSeq % 2 == 0 && orderId != null
                && orderId.equals(c.orderKey) && lastSeq / 2 < c.path.size() && lastSeq / 2 >= c.p
                && c.path.get(lastSeq / 2).equals(lastNodeId)) {
            hint = lastSeq / 2;
        }
        return report(agvId, lastNodeId, hint);
    }

    @Override
    public synchronized List<Grant> onReport(String agvId, String lastNodeId) {
        return report(agvId, lastNodeId, null);
    }

    private List<Grant> report(String agvId, String lastNodeId, Integer hintIdx) {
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
            int idx = hintIdx != null ? hintIdx : -1;
            for (int i = c.p; idx < 0 && i < c.path.size(); i++) {
                if (c.path.get(i).equals(lastNodeId)) {
                    idx = i;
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
                Optional<List<Need>> needs = bundleNeeds(c.path, c.g, bundleEnd(c.path, c.g)); // 막힌 첫 묶음
                Optional<Need> first = needs.flatMap(n -> table.firstBlocked(a.id, n));
                blockedBy = needs.map(n -> table.blockers(a.id, n)).orElse(Set.of());
                if (blockedBy.isEmpty()) {
                    blockedBy = c.deniedBy;
                }
                reason = first.map(n -> switch (n.resource().kind()) {
                    case ZONE -> WaitReason.ZONE_HELD;
                    case CORRIDOR -> WaitReason.CORRIDOR_OPPOSITE;
                    case NODE -> WaitReason.NODE_HELD;
                }).orElse(WaitReason.NODE_HELD);
                // 회피로 거절된 AGV(deniedBy)도 넣는다. 빼면 서로 막혀도 교착 의심이 안 뜬다(11/21 리허설 버그, T3-109)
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
        c.deniedBy = Set.of();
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
        // 정지 금지 노드(교차로)에 허가 끝이 걸리면 lookahead 를 넘어서라도 다음 정지 가능 노드까지 넓힌다(T3-109)
        while (c.g < c.last() && (c.g - c.p < lookaheadUnits || map.isNoStop(c.path.get(c.g)))) {
            int end = bundleEnd(c.path, c.g); // 옛 지도(정지 금지 없음)에서는 항상 g+1: 한 걸음씩, 예전과 같다
            Optional<List<Need>> needs = bundleNeeds(c.path, c.g, end);
            if (needs.isEmpty()) {
                c.staticReason = WaitReason.UNKNOWN_ROUTE;
                c.blocked = true;
                break;
            }
            if (!table.canAcquire(a.id, needs.get())) { // 묶음 전체를 한꺼번에 잡거나 하나도 잡지 않는다
                c.blocked = true;
                break;
            }
            Set<String> runBlockers = new LinkedHashSet<>();
            for (int s = c.g; s < end; s++) {
                runBlockers.addAll(trunkRunBlockers(a, s));
            }
            if (!runBlockers.isEmpty()) { // 선로에 올라서려면 그 선로를 나갈 때까지가 모두 비어 있어야 한다
                c.blocked = true;
                c.deniedBy = runBlockers;
                break;
            }
            int from = c.g;
            c.g = end;
            table.replaceHoldings(a.id, holdingsOf(a));
            // 단방향 걸음이 든 묶음은 회피 검사를 하지 않는다. 남은 경로 전체를 보는 이 검사는 같은 차선에서 앞서 가는 차를
            // "기다림"으로 세어, 둘 다 바로 움직일 수 있는데도 서로를 거절해 멈춤을 만든다. 단방향 순환로의 교착은 교차로
            // 정지 금지 + 원을 다 채울 수 없는 배치로 막는다(ADR-0023). 생긴 원은 waiting()이 교착 의심으로 알린다.
            Set<String> partners = hasOneWayStep(c.path, from, end) ? Set.of() : deadlockPartners(a);
            if (!partners.isEmpty()) { // 이 묶음을 잡으면 서로 기다리는 고리가 생긴다: 묶음 전체를 되돌리고 기다린다
                c.g = from;
                table.replaceHoldings(a.id, holdingsOf(a));
                c.blocked = true;
                c.deniedBy = partners;
                break;
            }
        }
        refreshStuck(c);
    }

    /**
     * k 번째 걸음부터 이어서 잡아야 하는 묶음의 끝 위치: k+1 부터 정지 금지 노드가 이어지는 동안 넘어가,
     * 처음 만나는 정지 가능 노드(또는 경로 끝). 정지 금지 노드가 없으면 k+1(한 걸음).
     */
    private int bundleEnd(List<String> path, int k) {
        int end = k + 1;
        while (end < path.size() - 1 && map.isNoStop(path.get(end))) {
            end++;
        }
        return end;
    }

    private boolean hasOneWayStep(List<String> path, int k, int end) {
        for (int s = k; s < end; s++) {
            if (map.isOneWay(path.get(s), path.get(s + 1))) {
                return true;
            }
        }
        return false;
    }

    /** k 번째부터 end-1 번째 걸음까지 필요한 것을 모두 합친 것. 한 걸음이라도 모르는 길이면 비어 있다. */
    private Optional<List<Need>> bundleNeeds(List<String> path, int k, int end) {
        Set<Need> all = new LinkedHashSet<>();
        for (int s = k; s < end; s++) {
            Optional<List<Need>> needs = stepNeeds(path, s);
            if (needs.isEmpty()) {
                return Optional.empty();
            }
            all.addAll(needs.get());
        }
        return Optional.of(List.copyOf(all));
    }

    /**
     * 방금 잡은 걸음 때문에 서로 기다리는 고리가 생기는가. 모든 일 중인 AGV 에 대해 남은 경로의 <b>첫 번째로 막히는 걸음</b>을
     * 막고 있는 AGV 들을 이어, 그 고리에 a 가 끼면 그 고리의 상대를 돌려준다(없으면 빈 집합). 막힌 곳이 지금 움직이는
     * AGV 라서 곧 풀릴 때도 고리가 아니면 걸리지 않는다: 서로가 서로를 기다릴 때만 막는다.
     */
    private Set<String> deadlockPartners(AgvState a) {
        Map<String, Set<String>> waitsFor = new LinkedHashMap<>();
        for (AgvState x : agvs.values()) {
            Claim c = x.claim;
            if (c == null || c.g < 0) {
                continue;
            }
            for (int k = c.g; k < c.last(); ) { // 묶음 단위로 본다(정지 금지 노드에서는 서지 않으므로)
                int end = bundleEnd(c.path, k);
                Optional<List<Need>> needs = bundleNeeds(c.path, k, end);
                if (needs.isEmpty()) {
                    break;
                }
                if (!table.canAcquire(x.id, needs.get())) {
                    Set<String> by = table.blockers(x.id, needs.get());
                    if (!by.isEmpty()) {
                        waitsFor.put(x.id, by);
                    }
                    break;
                }
                k = end;
            }
        }
        for (List<String> cycle : DeadlockDetector.findCycles(waitsFor)) {
            if (cycle.contains(a.id)) {
                Set<String> others = new LinkedHashSet<>(cycle);
                others.remove(a.id);
                return others;
            }
        }
        return Set.of();
    }

    /**
     * k 번째 걸음이 선로(trunk)에 올라서는 걸음이면, 그 선로 구간을 지나 나가는 첫 걸음까지(곁가지로 빠지는 곳까지)에 필요한 것이
     * 한꺼번에 비어 있는지 본다. 비어 있지 않으면 막는 AGV 들을 돌려준다. 올라서는 걸음이 아니거나 모두 비어 있으면 빈 집합.
     * 선로 한가운데에서 서로 길을 막고 서는 일(막다른 곳에 선 차가 나가려는데 마주 오는 차가 그 곳을 목적지로 들어오는 경우 등)을
     * 올라서기 전에 막는다. 올라서 있는 동안은 지금까지처럼 한 걸음씩 잡는다.
     */
    private Set<String> trunkRunBlockers(AgvState a, int k) {
        Claim c = a.claim;
        boolean stepOnTrunk = map.trunkStepOf(c.path.get(k), c.path.get(k + 1)).isPresent();
        boolean nextOnTrunk = k + 2 < c.path.size() && map.trunkStepOf(c.path.get(k + 1), c.path.get(k + 2)).isPresent();
        boolean entering = (k == 0 && stepOnTrunk) || (!stepOnTrunk && nextOnTrunk);
        if (!entering) {
            return Set.of();
        }
        int j = stepOnTrunk ? k : k + 1;
        String trunkId = map.trunkStepOf(c.path.get(j), c.path.get(j + 1)).orElseThrow().corridorId();
        while (j + 1 < c.path.size()
                && map.trunkStepOf(c.path.get(j), c.path.get(j + 1)).map(t -> t.corridorId().equals(trunkId)).orElse(false)) {
            j++;
        }
        // j 는 이 선로가 끝나는 노드. 거기서 곁가지(막다른 곳)로 빠지는 걸음이면 그 걸음까지 본다(다른 선로로 이어지면 거기까지)
        int lastStep = j + 1 < c.path.size() && map.trunkStepOf(c.path.get(j), c.path.get(j + 1)).isEmpty() ? j : j - 1;
        Set<Need> union = new LinkedHashSet<>();
        for (int s = k; s <= lastStep; s++) {
            Optional<List<Need>> needs = stepNeeds(c.path, s);
            if (needs.isEmpty()) {
                return Set.of();
            }
            for (Need n : needs.get()) { // 앞서 가는 같은 방향 차는 곧 비켜 주므로 노드는 보지 않고 잠금(방향·구역)만 본다
                if (n.resource().kind() != ReservationTable.Kind.NODE) {
                    union.add(n);
                }
            }
        }
        if (lastStep == j && j + 1 < c.path.size()) { // 곁가지로 빠지는 걸음이면 막다른 곳의 도착 노드가 비어 있어야 한다
            union.add(Need.node(c.path.get(j + 1)));
        }
        List<Need> all = List.copyOf(union);
        Set<String> blockers = new LinkedHashSet<>();
        if (!table.canAcquire(a.id, all)) {
            blockers.addAll(table.blockers(a.id, all));
        }
        if (lastStep == j && j + 1 < c.path.size() && map.capacity(c.path.get(j + 1)) == 1) {
            // 먼저 요청한 다른 AGV 가 같은 막다른 곳을 앞길에 두고 있으면 뒤따라 올라서지 않는다(올라서서 기다리면 그 AGV 가 나갈 길을 막는다)
            String stub = c.path.get(j + 1);
            for (AgvState x : agvs.values()) {
                Claim cx = x.claim;
                if (x == a || cx == null || cx.seq > c.seq) {
                    continue;
                }
                for (int i = Math.max(cx.p, 0); i < cx.path.size(); i++) {
                    if (cx.path.get(i).equals(stub)) {
                        blockers.add(x.id);
                        break;
                    }
                }
            }
        }
        return blockers;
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
            if (c.p > 0 && c.p < c.last()) { // 선로에 올라선 채 기다리면 이어서 갈 방향의 잠금을 쥐고 있다(올라설 때 함께 잡았다)
                map.trunkStepOf(c.path.get(c.p), c.path.get(c.p + 1))
                        .ifPresent(t -> needs.add(Need.corridor(t.corridorId(), t.direction())));
            }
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
        map.trunkStepOf(from, to).ifPresent(t -> needs.add(Need.corridor(t.corridorId(), t.direction())));
        if (k + 2 < path.size()) { // 선로에 올라서는 걸음은 이어서 갈 방향의 잠금도 함께 잡는다(올라선 뒤 마주 오는 차에 막히지 않게)
            map.trunkStepOf(to, path.get(k + 2)).ifPresent(t -> needs.add(Need.corridor(t.corridorId(), t.direction())));
        }
        map.zoneOfLink(from, to).ifPresent(z -> needs.add(Need.zone(z)));
        addNode(needs, to);
        return Optional.of(List.copyOf(needs));
    }
}
