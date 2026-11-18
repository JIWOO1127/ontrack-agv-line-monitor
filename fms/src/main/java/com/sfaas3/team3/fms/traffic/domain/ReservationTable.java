package com.sfaas3.team3.fms.traffic.domain;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.ToIntFunction;

/**
 * 자원(노드·구간·통제 구역)과 보유자(AGV) 표. 순수 Java. 무엇을 어느 자원으로 잡을지는 {@link TrafficMap}과
 * {@link ReservationTrafficManager}가 정하고, 이 표는 "잡을 수 있는가 / 잡았다 / 놓았다"만 안다.
 *
 * <p>규칙
 * <ul>
 *   <li>노드: 용량만큼의 AGV 가 함께 있을 수 있다(용량은 호출자가 준 함수로 알아낸다).</li>
 *   <li>구간(corridor): 방향이 같은 AGV 는 함께(따라가며) 있을 수 있고, 반대 방향은 보유자가 모두 나갈 때까지 못 든다.
 *       혼자 쓰고 있는 AGV 는 방향을 바꿀 수 있다(막다른 곳에서 되돌아오는 경로).</li>
 *   <li>통제 구역: 한 번에 한 대.</li>
 *   <li>{@link #acquireAll}은 전부 얻거나 하나도 못 얻는다. 일부를 쥔 채 기다리지 않는다.</li>
 * </ul>
 * 같은 요청·같은 해제를 두 번 넣어도 결과가 같다(AGENTS.md §6 정신). 모든 메서드는 동기화되어 있다.
 */
public final class ReservationTable {

    public enum Kind { NODE, CORRIDOR, ZONE }

    public record Resource(Kind kind, String id) {
        public Resource {
            Objects.requireNonNull(kind, "kind");
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("자원 id 가 비었다");
            }
        }
    }

    /** 잡으려는 것. 구간은 들어가는 방향(임의의 문자열 토큰, 예 "F"/"B")이 필요하다. */
    public record Need(Resource resource, String direction) {
        public Need {
            Objects.requireNonNull(resource, "resource");
            if (resource.kind() == Kind.CORRIDOR) {
                if (direction == null || direction.isBlank()) {
                    throw new IllegalArgumentException("구간에는 방향이 필요하다: " + resource.id());
                }
            } else {
                direction = null;
            }
        }

        public static Need node(String nodeId) {
            return new Need(new Resource(Kind.NODE, nodeId), null);
        }

        public static Need corridor(String corridorId, String direction) {
            return new Need(new Resource(Kind.CORRIDOR, corridorId), direction);
        }

        public static Need zone(String zoneId) {
            return new Need(new Resource(Kind.ZONE, zoneId), null);
        }
    }

    private static final class Entry {
        final Set<String> holders = new LinkedHashSet<>();
        String direction; // 구간만. 보유자가 있을 때만 뜻이 있다
    }

    private final ToIntFunction<String> nodeCapacity;
    private final Map<Resource, Entry> entries = new ConcurrentHashMap<>();
    private final Map<String, Set<Resource>> held = new ConcurrentHashMap<>();

    /** @param nodeCapacity 노드 ID → 한꺼번에 있을 수 있는 AGV 수(1 미만은 1로 본다) */
    public ReservationTable(ToIntFunction<String> nodeCapacity) {
        this.nodeCapacity = Objects.requireNonNull(nodeCapacity, "nodeCapacity");
    }

    public synchronized boolean canAcquire(String agvId, Collection<Need> needs) {
        return firstBlocked(agvId, needs).isEmpty();
    }

    /** 순서대로 보아 처음으로 잡을 수 없는 것. 모두 잡을 수 있으면 비어 있다. */
    public synchronized Optional<Need> firstBlocked(String agvId, Collection<Need> needs) {
        check(agvId, needs);
        for (Need need : needs) {
            if (conflict(agvId, need).isPresent()) {
                return Optional.of(need);
            }
        }
        return Optional.empty();
    }

    /** 잡을 수 없는 것들을 쥐고 있는 AGV(자기 자신 제외). */
    public synchronized Set<String> blockers(String agvId, Collection<Need> needs) {
        check(agvId, needs);
        Set<String> out = new LinkedHashSet<>();
        for (Need need : needs) {
            conflict(agvId, need).ifPresent(out::addAll);
        }
        return Collections.unmodifiableSet(out);
    }

    /** 전부 잡을 수 있으면 잡고 true. 하나라도 못 잡으면 아무것도 잡지 않고 false. */
    public synchronized boolean acquireAll(String agvId, Collection<Need> needs) {
        if (firstBlocked(agvId, needs).isPresent()) {
            return false;
        }
        for (Need need : needs) {
            add(agvId, need);
        }
        return true;
    }

    /**
     * 사실 반영: 이 AGV 가 쥔 것을 정확히 주어진 것으로 맞춘다. 용량을 보지 않는다(AGV 가 실제로 거기 있다는 사실이므로).
     * 같은 값을 두 번 넣어도 같다.
     */
    public synchronized void replaceHoldings(String agvId, Collection<Need> needs) {
        check(agvId, needs);
        Set<Resource> keep = new LinkedHashSet<>();
        for (Need need : needs) {
            keep.add(need.resource());
        }
        for (Resource r : Set.copyOf(held.getOrDefault(agvId, Set.of()))) {
            if (!keep.contains(r)) {
                remove(agvId, r);
            }
        }
        for (Need need : needs) {
            add(agvId, need);
        }
    }

    public synchronized void releaseAll(String agvId) {
        replaceHoldings(agvId, Set.of());
    }

    public synchronized Set<String> holders(Resource resource) {
        Entry e = entries.get(Objects.requireNonNull(resource, "resource"));
        return e == null ? Set.of() : Set.copyOf(e.holders);
    }

    public synchronized Set<Resource> heldBy(String agvId) {
        return Set.copyOf(held.getOrDefault(agvId, Set.of()));
    }

    public synchronized Optional<String> directionOf(Resource resource) {
        Entry e = entries.get(Objects.requireNonNull(resource, "resource"));
        return e == null || e.holders.isEmpty() ? Optional.empty() : Optional.ofNullable(e.direction);
    }

    // ------------------------------------------------------------------ 내부

    private static void check(String agvId, Collection<Need> needs) {
        if (agvId == null || agvId.isBlank()) {
            throw new IllegalArgumentException("agvId 가 비었다");
        }
        if (needs == null) {
            throw new IllegalArgumentException("needs 가 null 이다");
        }
        for (Need need : needs) {
            if (need == null) {
                throw new IllegalArgumentException("needs 에 null 이 있다");
            }
        }
    }

    /** need 를 못 잡으면 그 자원을 쥔 다른 AGV 들. 잡을 수 있으면 비어 있다. */
    private Optional<Set<String>> conflict(String agvId, Need need) {
        Entry e = entries.get(need.resource());
        if (e == null || e.holders.isEmpty()) {
            return Optional.empty();
        }
        Set<String> others = new LinkedHashSet<>(e.holders);
        others.remove(agvId);
        if (others.isEmpty()) {
            return Optional.empty();
        }
        boolean blocked = switch (need.resource().kind()) {
            case NODE -> others.size() + 1 > Math.max(1, nodeCapacity.applyAsInt(need.resource().id()));
            case CORRIDOR -> !need.direction().equals(e.direction);
            case ZONE -> true;
        };
        return blocked ? Optional.of(others) : Optional.empty();
    }

    private void add(String agvId, Need need) {
        Entry e = entries.computeIfAbsent(need.resource(), k -> new Entry());
        e.holders.add(agvId);
        held.computeIfAbsent(agvId, k -> new LinkedHashSet<>()).add(need.resource());
        if (need.resource().kind() == Kind.CORRIDOR && e.holders.size() == 1) {
            e.direction = need.direction(); // 혼자 쓸 때만 방향을 바꾼다. 따라가는 AGV 가 있으면 방향은 그대로
        }
    }

    private void remove(String agvId, Resource r) {
        Entry e = entries.get(r);
        if (e != null) {
            e.holders.remove(agvId);
            if (e.holders.isEmpty()) {
                entries.remove(r);
            }
        }
        Set<Resource> mine = held.get(agvId);
        if (mine != null) {
            mine.remove(r);
            if (mine.isEmpty()) {
                held.remove(agvId);
            }
        }
    }
}
