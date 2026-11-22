package com.sfaas3.team3.fms.traffic.domain;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 점유를 정하는 데 쓰는 배치 정보(불변). 노드·간선 목록에서 <b>구간(corridor)</b>과 <b>통제 구역</b>을 도출한다.
 * 순수 Java. 기준정보 파일은 읽지 않는다(2단계의 어댑터가 {@link NodeSpec}·{@link LinkSpec}으로 바꿔 넣는다).
 *
 * <p>도출 규칙(노드 ID·구역 이름·노드 개수·간선 방향을 코드에 박지 않는다)
 * <ul>
 *   <li><b>경계 노드</b>: 이웃이 둘이 아닌 노드(분기·막다른 곳), 여러 대가 있을 수 있는 종류(기본 park)의 노드,
 *       양쪽 간선의 통제 구역이 서로 다른 노드.</li>
 *   <li><b>구간(corridor)</b>: 경계 노드에서 경계 노드까지, 분기 없는 노드 사슬. 경계가 하나도 없는 고리는
 *       가장 작은 ID 의 노드를 경계로 삼아 한 구간으로 본다. 구간 ID 는 사슬의 노드를 "a>b>c"로 이은 것이고,
 *       두 방향 중 사전순으로 앞서는 쪽이 정방향(F)이라 입력 순서와 상관없이 같다.</li>
 *   <li><b>통제 구역</b>: 간선의 zone 값이 같은 것. 그 구역이 <i>지나가는</i> 노드(그 구역 간선이 둘 이상 닿거나,
 *       닿은 간선이 모두 그 구역인 막다른 노드)는 구역 안이다. 구역 간선이 하나만 닿는 입구 노드는 구역 밖이다
 *       (입구에서 기다리는 AGV 가 구역을 쥐고 있으면 안 나오는 쪽이 막히기 때문).</li>
 * </ul>
 *
 * <p><b>도메인 가정(문서화·시험으로 고정)</b>
 * <ul>
 *   <li>노드 용량: kind 가 {@link #DEFAULT_MULTI_OCCUPANCY_KINDS}(park)에 든 노드만 여러 대가 함께 있을 수 있다.
 *       나머지(aisle·dock·charge 등)는 한 대. 대기 노드에 네 대가 서는 배치(D_WB)와 맞추려는 가정이며 팀 확인 대상이다.</li>
 *   <li>간선은 양방향이거나 단방향이다(T3-109, ADR-0023). 구간·선로 도출은 <b>양방향 간선만</b> 본다. 단방향 간선 한 개는
 *       그 간선만의 구간("O:a>b", 방향 F)이다: 반대로 가는 차가 없어 방향 잠금이 부딪치지 않는다.
 *       통제 구역은 단방향 간선도 센다. 같은 두 노드를 단방향과 양방향으로, 또는 서로 반대인 단방향 둘로 적으면 거부한다.</li>
 *   <li>정지 금지 노드({@link #isNoStop}): 단방향 간선이 닿고, 들어오는 길이나 나가는 길이 둘 이상인 노드(갈림·합류·곁가지 입구).
 *       양방향 간선은 들어오는 길·나가는 길 하나씩으로 센다. 옛 지도(전부 양방향)에는 없다.</li>
 *   <li>후진·우회는 없다. 이 객체는 점유 판단만 돕고 AGV 를 되돌리지 않는다.</li>
 * </ul>
 */
public final class TrafficMap {

    /** 여러 대가 함께 있을 수 있다고 보는 노드 종류의 기본값. <b>가정</b>이다(위 설명). */
    public static final Set<String> DEFAULT_MULTI_OCCUPANCY_KINDS = Set.of("park");

    public record NodeSpec(String id, String kind) {
        public NodeSpec {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("노드 id 가 비었다");
            }
            kind = kind == null || kind.isBlank() ? null : kind;
        }
    }

    /**
     * @param network 참고용(점유 판단에 쓰지 않는다)
     * @param zone    통제 구역 이름. 없으면 null
     */
    public record LinkSpec(String from, String to, String network, String zone, boolean bidirectional) {
        public LinkSpec {
            if (from == null || from.isBlank() || to == null || to.isBlank()) {
                throw new IllegalArgumentException("간선 끝점이 비었다");
            }
            zone = zone == null || zone.isBlank() ? null : zone;
        }
    }

    /** 한 간선을 지나는 한 걸음: 어느 구간의 어느 방향("F" 정방향, "B" 역방향)인가. */
    public record Step(String corridorId, String direction) {}

    private record Pair(String lo, String hi) {
        static Pair of(String a, String b) {
            return a.compareTo(b) <= 0 ? new Pair(a, b) : new Pair(b, a);
        }
    }

    private final Map<String, String> kindOf;
    private final Set<String> multiKinds;
    private final Map<String, TreeSet<String>> neighbours;       // 양방향 간선만(구간·선로 도출용)
    private final Map<String, TreeSet<String>> oneWayOut;        // 단방향 간선 a→b: oneWayOut[a] 에 b
    private final Map<Pair, String> zoneOfLink;
    private final Set<String> boundary;
    private final Map<String, List<String>> corridors;
    private final Map<String, Step> stepByDirectedLink;
    private final Map<String, Step> trunkStepByDirectedLink = new HashMap<>();
    private final Map<String, Set<String>> zonesOfNode;
    private final Set<String> zoneIds;
    private final Set<String> noStop;

    private TrafficMap(Map<String, String> kindOf, Set<String> multiKinds, Map<String, TreeSet<String>> neighbours,
            Map<String, TreeSet<String>> oneWayOut, Map<Pair, String> zoneOfLink) {
        this.kindOf = kindOf;
        this.multiKinds = multiKinds;
        this.neighbours = neighbours;
        this.oneWayOut = oneWayOut;
        this.zoneOfLink = zoneOfLink;
        this.boundary = new TreeSet<>();
        this.corridors = new TreeMap<>();
        this.stepByDirectedLink = new HashMap<>();
        findBoundaries();
        buildCorridors();
        buildTrunks();
        this.zonesOfNode = computeZonesOfNode();
        this.zoneIds = Collections.unmodifiableSet(new TreeSet<>(zoneOfLink.values()));
        this.noStop = Collections.unmodifiableSet(computeNoStop());
    }

    public static TrafficMap of(Collection<NodeSpec> nodes, Collection<LinkSpec> links,
            Collection<String> multiOccupancyKinds) {
        if (nodes == null || links == null || multiOccupancyKinds == null) {
            throw new IllegalArgumentException("nodes, links, multiOccupancyKinds 는 null 일 수 없다");
        }
        Map<String, String> kinds = new TreeMap<>();
        for (NodeSpec n : nodes) {
            if (n == null) {
                throw new IllegalArgumentException("nodes 에 null 이 있다");
            }
            String previous = kinds.putIfAbsent(n.id(), n.kind() == null ? "" : n.kind());
            if (previous != null && !previous.equals(n.kind() == null ? "" : n.kind())) {
                throw new IllegalArgumentException("같은 노드가 다른 종류로 두 번 나왔다: " + n.id());
            }
        }
        Map<String, TreeSet<String>> nbrs = new TreeMap<>();
        Map<String, TreeSet<String>> oneWay = new TreeMap<>();
        for (String id : kinds.keySet()) {
            nbrs.put(id, new TreeSet<>());
            oneWay.put(id, new TreeSet<>());
        }
        Map<Pair, String> zones = new HashMap<>();
        for (LinkSpec l : links) {
            if (l == null) {
                throw new IllegalArgumentException("links 에 null 이 있다");
            }
            if (l.from().equals(l.to())) {
                throw new IllegalArgumentException("자기 자신을 잇는 간선: " + l.from());
            }
            if (!kinds.containsKey(l.from()) || !kinds.containsKey(l.to())) {
                throw new IllegalArgumentException("노드 목록에 없는 노드를 잇는 간선: " + l.from() + "-" + l.to());
            }
            Pair p = Pair.of(l.from(), l.to());
            if (l.bidirectional()) {
                nbrs.get(l.from()).add(l.to());
                nbrs.get(l.to()).add(l.from());
            } else {
                oneWay.get(l.from()).add(l.to());
            }
            if (l.zone() != null) {
                String previous = zones.putIfAbsent(p, l.zone());
                if (previous != null && !previous.equals(l.zone())) {
                    throw new IllegalArgumentException("같은 간선에 다른 구역이 두 번: " + l.from() + "-" + l.to());
                }
            }
        }
        // 같은 두 노드를 단방향과 양방향으로, 또는 서로 반대인 단방향 둘로 적으면 어느 쪽을 잠글지 모호하다: 거부한다
        for (Map.Entry<String, TreeSet<String>> e : oneWay.entrySet()) {
            for (String to : e.getValue()) {
                if (nbrs.get(e.getKey()).contains(to)) {
                    throw new IllegalArgumentException("같은 두 노드에 단방향과 양방향 간선: " + e.getKey() + "-" + to);
                }
                if (oneWay.get(to).contains(e.getKey())) {
                    throw new IllegalArgumentException("서로 반대인 단방향 간선 둘(양방향으로 적는다): " + e.getKey() + "-" + to);
                }
            }
        }
        Set<String> multi = new TreeSet<>();
        for (String k : multiOccupancyKinds) {
            if (k != null && !k.isBlank()) {
                multi.add(k);
            }
        }
        return new TrafficMap(kinds, Collections.unmodifiableSet(multi), nbrs, oneWay, zones);
    }

    // ------------------------------------------------------------------ 조회

    public boolean hasNode(String nodeId) {
        return nodeId != null && kindOf.containsKey(nodeId);
    }

    public Set<String> nodeIds() {
        return Collections.unmodifiableSet(kindOf.keySet());
    }

    /** a 에서 b 로 갈 수 있는 간선이 있는가: 양방향 이웃이거나 단방향 a→b. */
    public boolean hasLink(String a, String b) {
        return hasNode(a) && hasNode(b) && (neighbours.get(a).contains(b) || oneWayOut.get(a).contains(b));
    }

    /** from→to 가 단방향 간선인가. */
    public boolean isOneWay(String from, String to) {
        return hasNode(from) && hasNode(to) && oneWayOut.get(from).contains(to);
    }

    /**
     * 서면 안 되는 노드(교차로)인가: 단방향 간선이 닿고, 들어오는 길이나 나가는 길이 둘 이상. 모르는 노드는 false.
     * 정의는 tools/master-data/test_gen_loop_layout.py 의 Graph.junction 과 같다.
     */
    public boolean isNoStop(String nodeId) {
        return nodeId != null && noStop.contains(nodeId);
    }

    /** 한꺼번에 있을 수 있는 AGV 수. 여러 대 종류(park)는 {@link Integer#MAX_VALUE}, 나머지는 1. */
    public int capacity(String nodeId) {
        if (!hasNode(nodeId)) {
            throw new IllegalArgumentException("모르는 노드: " + nodeId);
        }
        return multiKinds.contains(kindOf.get(nodeId)) ? Integer.MAX_VALUE : 1;
    }

    public boolean isBoundary(String nodeId) {
        return boundary.contains(nodeId);
    }

    public Set<String> corridorIds() {
        return Collections.unmodifiableSet(corridors.keySet());
    }

    /** 구간의 노드 사슬(정방향 순서). 모르는 구간이면 IllegalArgumentException. */
    public List<String> corridorNodes(String corridorId) {
        List<String> chain = corridors.get(corridorId);
        if (chain == null) {
            throw new IllegalArgumentException("모르는 구간: " + corridorId);
        }
        return chain;
    }

    /**
     * from→to 한 걸음이 속한 구간과 방향. 간선이 없거나 노드를 모르면 비어 있다.
     * 단방향 간선은 그 간선만의 구간 "O:from>to", 방향 F 다(반대 방향으로 쓰는 차가 없다).
     */
    public Optional<Step> stepOf(String from, String to) {
        if (!hasLink(from, to)) {
            return Optional.empty();
        }
        if (oneWayOut.get(from).contains(to)) {
            return Optional.of(new Step("O:" + from + ">" + to, "F"));
        }
        return Optional.ofNullable(stepByDirectedLink.get(key(from, to)));
    }

    /**
     * from→to 한 걸음이 속한 <b>간선(trunk)</b>과 방향. 간선은 막다른 노드(도킹·충전·대기 같은 스퍼)를 떼어 낸 뒤의 사슬이라
     * 곁가지가 붙은 노드도 지나간다: 한 줄 선로 전체가 한 방향 잠금 하나다. 스퍼로 드나드는 걸음이거나 몸통이 없으면 비어 있다.
     */
    public Optional<Step> trunkStepOf(String from, String to) {
        if (!hasLink(from, to)) {
            return Optional.empty();
        }
        return Optional.ofNullable(trunkStepByDirectedLink.get(key(from, to)));
    }

    public Optional<String> zoneOfLink(String a, String b) {
        if (!hasLink(a, b)) {
            return Optional.empty();
        }
        return Optional.ofNullable(zoneOfLink.get(Pair.of(a, b)));
    }

    /** 그 노드가 <i>안</i>인 통제 구역들(입구 노드는 포함하지 않는다). 모르는 노드는 빈 집합. */
    public Set<String> zonesOfNode(String nodeId) {
        return zonesOfNode.getOrDefault(nodeId, Set.of());
    }

    public Set<String> zoneIds() {
        return zoneIds;
    }

    // ------------------------------------------------------------------ 도출

    private void findBoundaries() {
        for (Map.Entry<String, TreeSet<String>> e : neighbours.entrySet()) {
            String node = e.getKey();
            TreeSet<String> nb = e.getValue();
            boolean isBoundary = nb.size() != 2 || multiKinds.contains(kindOf.get(node));
            if (!isBoundary) {
                String z1 = zoneOfLink.get(Pair.of(node, nb.first()));
                String z2 = zoneOfLink.get(Pair.of(node, nb.last()));
                isBoundary = !java.util.Objects.equals(z1, z2);
            }
            if (isBoundary) {
                boundary.add(node);
            }
        }
    }

    private void buildCorridors() {
        Set<Pair> visited = new HashSet<>();
        for (String b : List.copyOf(boundary)) {
            for (String n : neighbours.get(b)) {
                if (!visited.contains(Pair.of(b, n))) {
                    register(walk(b, n, visited));
                }
            }
        }
        // 경계가 하나도 없는 고리: 가장 작은 노드를 경계로 삼는다(이름 순서라 입력 순서와 무관)
        for (Map.Entry<String, TreeSet<String>> e : neighbours.entrySet()) {
            for (String n : e.getValue()) {
                if (!visited.contains(Pair.of(e.getKey(), n))) {
                    boundary.add(e.getKey());
                    register(walk(e.getKey(), n, visited));
                }
            }
        }
    }

    /** 막다른 노드(이웃이 하나)를 떼어 낸 그래프에서 같은 규칙으로 사슬을 만든다. 구역·여러 대 노드는 사슬을 끊는다. */
    private void buildTrunks() {
        Map<String, TreeSet<String>> tn = new TreeMap<>();
        for (Map.Entry<String, TreeSet<String>> e : neighbours.entrySet()) {
            if (e.getValue().size() > 1) {
                TreeSet<String> kept = new TreeSet<>();
                for (String n : e.getValue()) {
                    if (neighbours.get(n).size() > 1) {
                        kept.add(n);
                    }
                }
                tn.put(e.getKey(), kept);
            }
        }
        Set<String> tb = new TreeSet<>();
        for (Map.Entry<String, TreeSet<String>> e : tn.entrySet()) {
            TreeSet<String> nb = e.getValue();
            boolean b = nb.size() != 2 || multiKinds.contains(kindOf.get(e.getKey()));
            if (!b) {
                b = !java.util.Objects.equals(zoneOfLink.get(Pair.of(e.getKey(), nb.first())),
                        zoneOfLink.get(Pair.of(e.getKey(), nb.last())));
            }
            if (b) {
                tb.add(e.getKey());
            }
        }
        Set<Pair> visited = new HashSet<>();
        List<String> starts = new ArrayList<>(tb);
        starts.addAll(tn.keySet()); // 경계 없는 고리: 이름 순으로 처음 만나는 노드를 경계로 삼는다
        for (String b : starts) {
            for (String n : tn.get(b)) {
                if (visited.contains(Pair.of(b, n))) {
                    continue;
                }
                tb.add(b);
                List<String> chain = new ArrayList<>(List.of(b, n));
                visited.add(Pair.of(b, n));
                String prev = b;
                String cur = n;
                while (!tb.contains(cur)) {
                    String next = null;
                    for (String c : tn.get(cur)) {
                        if (!c.equals(prev)) {
                            next = c;
                        }
                    }
                    chain.add(next);
                    visited.add(Pair.of(cur, next));
                    prev = cur;
                    cur = next;
                }
                registerTrunk(chain);
            }
        }
    }

    private void registerTrunk(List<String> chain) {
        List<String> reversed = new ArrayList<>(chain);
        Collections.reverse(reversed);
        List<String> canonical = compare(chain, reversed) <= 0 ? chain : reversed;
        String id = "T:" + String.join(">", canonical);
        for (int i = 0; i + 1 < canonical.size(); i++) {
            trunkStepByDirectedLink.put(key(canonical.get(i), canonical.get(i + 1)), new Step(id, "F"));
            trunkStepByDirectedLink.put(key(canonical.get(i + 1), canonical.get(i)), new Step(id, "B"));
        }
    }

    private List<String> walk(String start, String first, Set<Pair> visited) {
        List<String> chain = new ArrayList<>();
        chain.add(start);
        chain.add(first);
        visited.add(Pair.of(start, first));
        String prev = start;
        String cur = first;
        while (!boundary.contains(cur)) {
            String next = null;
            for (String candidate : neighbours.get(cur)) {
                if (!candidate.equals(prev)) {
                    next = candidate;
                }
            }
            chain.add(next);
            visited.add(Pair.of(cur, next));
            prev = cur;
            cur = next;
        }
        return chain;
    }

    private void register(List<String> chain) {
        List<String> reversed = new ArrayList<>(chain);
        Collections.reverse(reversed);
        List<String> canonical = compare(chain, reversed) <= 0 ? chain : reversed;
        String id = String.join(">", canonical);
        corridors.put(id, Collections.unmodifiableList(new ArrayList<>(canonical)));
        for (int i = 0; i + 1 < canonical.size(); i++) {
            String a = canonical.get(i);
            String b = canonical.get(i + 1);
            stepByDirectedLink.put(key(a, b), new Step(id, "F"));
            stepByDirectedLink.put(key(b, a), new Step(id, "B"));
        }
    }

    private static int compare(List<String> a, List<String> b) {
        for (int i = 0; i < Math.min(a.size(), b.size()); i++) {
            int c = a.get(i).compareTo(b.get(i));
            if (c != 0) {
                return c;
            }
        }
        return Integer.compare(a.size(), b.size());
    }

    private static String key(String from, String to) {
        return from + "\u0000" + to;
    }

    /** 방향을 빼고 본 이웃(양방향 + 단방향 양쪽 끝). 통제 구역 계산용. */
    private Map<String, TreeSet<String>> allNeighbours() {
        Map<String, TreeSet<String>> all = new TreeMap<>();
        neighbours.forEach((k, v) -> all.put(k, new TreeSet<>(v)));
        oneWayOut.forEach((from, tos) -> {
            for (String to : tos) {
                all.get(from).add(to);
                all.get(to).add(from);
            }
        });
        return all;
    }

    /** 단방향 간선이 닿는 노드 중 들어오는 길 ≥ 2 또는 나가는 길 ≥ 2. 양방향 간선은 들어오고 나가는 길 하나씩. */
    private Set<String> computeNoStop() {
        Map<String, Set<String>> in = new HashMap<>();
        Map<String, Set<String>> out = new HashMap<>();
        Set<String> touched = new HashSet<>();
        neighbours.forEach((node, nb) -> {
            for (String n : nb) {
                out.computeIfAbsent(node, k -> new HashSet<>()).add(n);
                in.computeIfAbsent(node, k -> new HashSet<>()).add(n);
            }
        });
        oneWayOut.forEach((from, tos) -> {
            for (String to : tos) {
                out.computeIfAbsent(from, k -> new HashSet<>()).add(to);
                in.computeIfAbsent(to, k -> new HashSet<>()).add(from);
                touched.add(from);
                touched.add(to);
            }
        });
        Set<String> result = new TreeSet<>();
        for (String n : touched) {
            if (in.getOrDefault(n, Set.of()).size() >= 2 || out.getOrDefault(n, Set.of()).size() >= 2) {
                result.add(n);
            }
        }
        return result;
    }

    private Map<String, Set<String>> computeZonesOfNode() {
        Map<String, Set<String>> out = new HashMap<>();
        for (Map.Entry<String, TreeSet<String>> e : allNeighbours().entrySet()) { // 단방향 간선도 센다(INT-01)
            String node = e.getKey();
            Map<String, Integer> perZone = new TreeMap<>();
            for (String n : e.getValue()) {
                String z = zoneOfLink.get(Pair.of(node, n));
                if (z != null) {
                    perZone.merge(z, 1, Integer::sum);
                }
            }
            Set<String> inside = new TreeSet<>();
            for (Map.Entry<String, Integer> z : perZone.entrySet()) {
                if (z.getValue() >= 2 || z.getValue() == e.getValue().size()) {
                    inside.add(z.getKey());
                }
            }
            if (!inside.isEmpty()) {
                out.put(node, Collections.unmodifiableSet(inside));
            }
        }
        return out;
    }
}
