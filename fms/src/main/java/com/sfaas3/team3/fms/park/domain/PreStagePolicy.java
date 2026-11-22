package com.sfaas3.team3.fms.park.domain;

import com.sfaas3.team3.fms.masterdata.domain.MasterData.AgvType;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * T3-ZZZ: 셀 작업이 끝나기 직전에 쉬는 차체 AGV 를 그 셀 도킹으로 미리 보낼 "때와 AGV"를 정한다(2구간 선행 대기).
 * 순수 Java, 시각은 인자로 받는다(ParkPolicy 와 같은 방식).
 *
 * <p>셀 START → 예상 끝 = 시작 + 사이클. 판단마다, leg 2 가 아직 ready 가 아니고 도킹이 비어 있고 그 셀에 선행 대기 AGV 가
 * 없으면, 도킹에 가장 빨리 닿는 AGV 를 고른다. {@code 지금 ≥ 예상 끝 − 이동 시간 − 여유}이면 보낸다.
 * "고를 수 있는 AGV"(쉬는 상태·충전·재배정 등)와 "도킹이 찼는가"는 핸들러가 판단해 알려 준다.
 *
 * <p>푸는 때: END+NG, 작업 제한 시간(예상 끝 + 제한 시간이 지나도 END 없음), 도착 한도(예상 도착 + 제한 시간이 지나도 도킹에
 * 못 옴), 핸들러가 알릴 때(task 받음·통신 끊김 등). END+OK 뒤에는 leg 2 가 그 AGV 에 붙을 때까지 둔다.
 */
public final class PreStagePolicy {
    /** 푼 이유. 로그에 그대로 남긴다. */
    public static final String END_NG = "END_NG";
    public static final String WORK_TIMEOUT = "WORK_TIMEOUT";
    public static final String ARRIVAL_TIMEOUT = "ARRIVAL_TIMEOUT";

    /**
     * @param margin  예상 끝보다 이만큼 먼저 도킹에 닿게 보낸다. 이동 시간에 도킹 접근·교차로 저속을 넣지 않아서 크게 잡는다
     * @param timeout 예상 끝(또는 예상 도착) + 이 시간이 지나면 선행 대기를 푼다
     */
    public record Settings(boolean enabled, Duration margin, Duration timeout) {
        public static final Duration DEFAULT_MARGIN = Duration.ofSeconds(20);
        public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(60);

        public Settings {
            if (margin == null || margin.isNegative() || timeout == null || timeout.isNegative()) {
                throw new IllegalArgumentException("여유·제한 시간은 0 이상이어야 한다: " + margin + ", " + timeout);
            }
        }

        /** 기본: 꺼짐, 여유 20초, 제한 시간 60초. */
        public static Settings off() {
            return new Settings(false, DEFAULT_MARGIN, DEFAULT_TIMEOUT);
        }
    }

    /** 고를 수 있는 AGV 하나와 그 셀 도킹까지의 경로 길이(m). */
    public record Candidate(String agvId, double distanceM) {}

    /** 이 AGV 를 이 셀 도킹으로 보낸다. */
    public record Send(String cellId, String agvId, Duration travel) {}

    /** 선행 대기를 풀었다(그 AGV 는 이제 일반 쉬는 AGV). */
    public record Released(String agvId, String cellId, String reason) {}

    /** 셀에서 진행 중인 작업. expired 면 제한 시간이 지나 이 작업에는 더 보내지 않는다. */
    private record Work(String vehicleNo, Instant start, Duration cycle, boolean expired) {
        Work expire() {
            return new Work(vehicleNo, start, cycle, true);
        }

        Optional<Instant> end() {
            return cycle == null ? Optional.empty() : Optional.of(start.plus(cycle));
        }
    }

    /** 선행 대기 AGV. arriveBy = 보낸 시각 + 이동 시간 + 제한 시간(이때까지 도킹에 못 오면 푼다). */
    private record Staged(String cellId, String agvId, String orderId, Instant arriveBy, boolean arrived) {}

    private final Settings settings;
    private final double emptySpeedMps;
    private final Map<String, Duration> cycleOfCell;
    private final Map<String, String> defaultCellOfSpec;
    private final Map<String, AgvType> typeOfAgv;
    // 핸들러가 synchronized 지만 공유 상태 규칙(AGENTS.md §5)대로 ConcurrentHashMap 을 쓴다
    private final Map<String, Work> works = new ConcurrentHashMap<>();       // 셀 → 지금 작업
    private final Map<String, Staged> stagedByCell = new ConcurrentHashMap<>(); // 셀 → 선행 대기 AGV

    /**
     * @param emptySpeedMps     빈 차 속도(운영 기준 "AGV 무적재 속도"). 이동 시간 = 경로 길이 ÷ 이 값(올림)
     * @param cycleOfCell       셀 → 사이클(구역 시트 cycle_sec). 숫자가 아닌 셀(S4)은 넣지 않는다
     * @param defaultCellOfSpec 사양 → 기본 셀. 셀 사이클을 모르면 이 셀의 사이클을 쓴다(S4 = "사양별 셀과 같음")
     * @param typeOfAgv         AGV → 종류. 차체 AGV 만 고른다
     */
    public PreStagePolicy(Settings settings, double emptySpeedMps, Map<String, Duration> cycleOfCell,
            Map<String, String> defaultCellOfSpec, Map<String, AgvType> typeOfAgv) {
        if (settings == null || !(emptySpeedMps > 0)) {
            throw new IllegalArgumentException("설정이 없거나 속도가 0 이하다: " + emptySpeedMps);
        }
        this.settings = settings;
        this.emptySpeedMps = emptySpeedMps;
        this.cycleOfCell = Map.copyOf(cycleOfCell);
        this.defaultCellOfSpec = Map.copyOf(defaultCellOfSpec);
        this.typeOfAgv = Map.copyOf(typeOfAgv);
    }

    public boolean enabled() {
        return settings.enabled();
    }

    public Optional<AgvType> typeOf(String agvId) {
        return Optional.ofNullable(typeOfAgv.get(agvId));
    }

    // ------------------------------------------------------------------ 셀 단계
    /**
     * 셀 START. END 없이 같은 차의 START 가 또 오면 재전송으로 보고 무시한다(시작 시각도 그대로).
     * END 뒤의 START 는 재작업이라 새 작업이다(interface.md §3.5).
     *
     * @return 새 작업으로 기억했으면 true
     */
    public boolean onStart(String cellId, String vehicleNo, String spec, Instant at) {
        if (!enabled()) {
            return false;
        }
        Work now = works.get(cellId);
        if (now != null && now.vehicleNo().equals(vehicleNo)) {
            return false;
        }
        works.put(cellId, new Work(vehicleNo, at, cycleOf(cellId, spec), false));
        return true;
    }

    /**
     * 셀 END. 작업을 지운다. OK 면 선행 대기 AGV 를 leg 2 까지 둔다. NG 면 바로 푼다(재작업 START 가 오면 새로 판단).
     *
     * @return NG 로 푼 선행 대기
     */
    public Optional<Released> onEnd(String cellId, String vehicleNo, boolean ok) {
        if (!enabled()) {
            return Optional.empty();
        }
        Work w = works.get(cellId);
        if (w != null && w.vehicleNo().equals(vehicleNo)) {
            works.remove(cellId);
        }
        if (ok) {
            return Optional.empty();
        }
        Staged st = stagedByCell.remove(cellId);
        return st == null ? Optional.empty() : Optional.of(new Released(st.agvId(), cellId, END_NG));
    }

    /** 예상 끝(시작 + 사이클). 작업이 없거나 사이클을 모르면 비어 있다. */
    public Optional<Instant> expectedEnd(String cellId) {
        Work w = works.get(cellId);
        return w == null ? Optional.empty() : w.end();
    }

    private Duration cycleOf(String cellId, String spec) {
        Duration own = cycleOfCell.get(cellId);
        if (own != null) {
            return own;
        }
        String defaultCell = spec == null ? null : defaultCellOfSpec.get(spec);
        return defaultCell == null ? null : cycleOfCell.get(defaultCell); // 둘 다 모르면 null = 선행 대기 안 함
    }

    // ------------------------------------------------------------------ 판단
    /**
     * 지금 보낼 것. 셀 ID 순으로 보고, 한 라운드에서 한 AGV 를 두 셀에 주지 않는다. 보낸 것은 {@link #sent}로 알려 줘야
     * 기억한다(점유 허가가 없어 못 보냈으면 다음 판단에서 다시).
     *
     * @param leg2ReadyOfVehicle 그 차의 leg 2 가 이미 ready(또는 그 뒤)인가
     * @param dockOccupied       그 셀 도킹에 AGV 가 있거나 갈 AGV 가 있는가(선행 대기 AGV 제외)
     * @param candidatesForCell  그 셀 도킹으로 보낼 수 있는 AGV 와 거리. 앞 조건을 통과한 셀에만 부른다
     */
    public List<Send> decide(Instant now, Predicate<String> leg2ReadyOfVehicle, Predicate<String> dockOccupied,
            Function<String, List<Candidate>> candidatesForCell) {
        if (!enabled()) {
            return List.of();
        }
        List<Send> out = new ArrayList<>();
        Set<String> used = new HashSet<>();
        for (String cell : new TreeSet<>(works.keySet())) {
            Work w = works.get(cell);
            if (w == null || w.expired() || w.end().isEmpty() || stagedByCell.containsKey(cell)) {
                continue; // 사이클 모름, 이미 한 대 있음
            }
            Instant end = w.end().get();
            if (now.isAfter(end.plus(settings.timeout()))) {
                works.put(cell, w.expire()); // 제한 시간이 지난 작업에는 보내지 않는다
                continue;
            }
            if (leg2ReadyOfVehicle.test(w.vehicleNo()) || dockOccupied.test(cell)) {
                continue;
            }
            Candidate best = null;
            Duration bestTravel = null;
            for (Candidate c : candidatesForCell.apply(cell)) {
                if (c == null || used.contains(c.agvId()) || isStaged(c.agvId())
                        || typeOfAgv.get(c.agvId()) != AgvType.BODY) {
                    continue;
                }
                Duration t = travelOf(c.distanceM());
                if (best == null || t.compareTo(bestTravel) < 0
                        || (t.equals(bestTravel) && c.agvId().compareTo(best.agvId()) < 0)) {
                    best = c;
                    bestTravel = t;
                }
            }
            // 보내는 때 = 예상 끝 − 가장 빠른 AGV 의 이동 시간 − 여유
            if (best == null || now.isBefore(end.minus(bestTravel).minus(settings.margin()))) {
                continue;
            }
            out.add(new Send(cell, best.agvId(), bestTravel));
            used.add(best.agvId());
        }
        return out;
    }

    /** 이동 시간 = 거리 ÷ 빈 차 속도, 초 단위 올림(기존 ETA 와 같은 계산). */
    private Duration travelOf(double distanceM) {
        long s = (long) Math.ceil(distanceM / emptySpeedMps - 1e-9);
        return Duration.ofSeconds(Math.max(0, s));
    }

    /** 실제로 PARK-STAGE order 를 보냈다. */
    public void sent(String cellId, String agvId, String orderId, Duration travel, Instant now) {
        if (!enabled()) {
            return;
        }
        stagedByCell.put(cellId, new Staged(cellId, agvId, orderId, now.plus(travel).plus(settings.timeout()), false));
    }

    /** 그 AGV 가 도킹에 닿았다(PARK-STAGE order 가 도킹에서 끝남). 도착 한도는 더 보지 않는다. */
    public void arrived(String agvId) {
        find(agvId).ifPresent(st -> stagedByCell.put(st.cellId(),
                new Staged(st.cellId(), st.agvId(), st.orderId(), st.arriveBy(), true)));
    }

    /** 시간이 지난 선행 대기를 푼다: 도착 한도, 그리고 END 가 오지 않은 작업의 제한 시간. */
    public List<Released> expire(Instant now) {
        if (!enabled()) {
            return List.of();
        }
        List<Released> out = new ArrayList<>();
        for (String cell : new TreeSet<>(stagedByCell.keySet())) {
            Staged st = stagedByCell.get(cell);
            if (st == null) {
                continue;
            }
            if (!st.arrived() && now.isAfter(st.arriveBy())) {
                stagedByCell.remove(cell);
                out.add(new Released(st.agvId(), cell, ARRIVAL_TIMEOUT));
                continue;
            }
            Work w = works.get(cell); // END+OK 뒤에는 작업이 없다 → 작업 제한 시간을 보지 않는다
            if (w != null && w.end().isPresent() && now.isAfter(w.end().get().plus(settings.timeout()))) {
                stagedByCell.remove(cell);
                works.put(cell, w.expire());
                out.add(new Released(st.agvId(), cell, WORK_TIMEOUT));
            }
        }
        return out;
    }

    /** 핸들러가 "이 AGV 는 더 선행 대기가 아니다"를 알린다(task 받음·통신 끊김·order 끝남 등). */
    public Optional<Released> release(String agvId, String reason) {
        Optional<Staged> st = find(agvId);
        st.ifPresent(s -> stagedByCell.remove(s.cellId()));
        return st.map(s -> new Released(s.agvId(), s.cellId(), reason));
    }

    // ------------------------------------------------------------------ 조회
    public boolean isStaged(String agvId) {
        return find(agvId).isPresent();
    }

    public Optional<String> stagedAgvOf(String cellId) {
        Staged st = stagedByCell.get(cellId);
        return st == null ? Optional.empty() : Optional.of(st.agvId());
    }

    public Optional<String> cellOf(String agvId) {
        return find(agvId).map(Staged::cellId);
    }

    public Optional<String> orderOf(String agvId) {
        return find(agvId).map(Staged::orderId);
    }

    public boolean hasArrived(String agvId) {
        return find(agvId).map(Staged::arrived).orElse(false);
    }

    /** 선행 대기 중인 AGV(ID 순). */
    public List<String> stagedAgvs() {
        return stagedByCell.values().stream().map(Staged::agvId).sorted().toList();
    }

    private Optional<Staged> find(String agvId) {
        return stagedByCell.values().stream().filter(s -> s.agvId().equals(agvId)).findFirst();
    }
}
