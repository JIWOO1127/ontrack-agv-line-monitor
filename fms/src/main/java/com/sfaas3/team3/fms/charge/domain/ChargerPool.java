package com.sfaas3.team3.fms.charge.domain;

import com.sfaas3.team3.fms.charge.domain.ChargeSettings.Charger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;

/**
 * 존별 충전기 점유 표. 충전기 수를 넘겨 잡지 않고, 같은 AGV 가 다시 잡아도 한 자리만 쓴다.
 * 순수 Java, 스레드 안전하지 않다(호출하는 쪽이 직렬화한다).
 */
public final class ChargerPool {

    /** AGV 에서 충전기까지 거리(m). 갈 수 없으면 empty. 경로 계산은 바깥에서 주입한다. */
    @FunctionalInterface
    public interface Distance {
        OptionalDouble meters(String agvId, Charger charger);
    }

    private final List<Charger> chargers;
    /** stationId → 점유한 AGV. */
    private final Map<String, String> holders = new LinkedHashMap<>();

    public ChargerPool(List<Charger> chargers) {
        this.chargers = List.copyOf(chargers);
    }

    /**
     * 그 존에서 가장 가까운 빈 충전기를 잡는다(동률은 스테이션 ID 순). 이미 잡은 AGV 는 같은 자리를 그대로 돌려준다.
     *
     * @return 잡은 충전기. 만석이거나 갈 수 있는 빈 충전기가 없으면 empty
     */
    public Optional<Charger> reserve(String agvId, String zoneId, Distance distance) {
        Optional<Charger> held = chargerOf(agvId);
        if (held.isPresent()) {
            return held;
        }
        Charger best = null;
        double bestMeters = 0;
        List<Charger> sorted = new ArrayList<>(chargers);
        sorted.sort(Comparator.comparing(Charger::stationId));
        for (Charger c : sorted) {
            if (!c.zoneId().equals(zoneId) || holders.containsKey(c.stationId())) {
                continue;
            }
            OptionalDouble m = distance.meters(agvId, c);
            if (m.isEmpty()) {
                continue;
            }
            if (best == null || m.getAsDouble() < bestMeters) {
                best = c;
                bestMeters = m.getAsDouble();
            }
        }
        if (best == null) {
            return Optional.empty();
        }
        holders.put(best.stationId(), agvId);
        return Optional.of(best);
    }

    /** @return 자리를 갖고 있었으면 true */
    public boolean release(String agvId) {
        return holders.values().removeIf(agvId::equals);
    }

    public Optional<Charger> chargerOf(String agvId) {
        return chargers.stream().filter(c -> agvId.equals(holders.get(c.stationId()))).findFirst();
    }

    public int occupied(String zoneId) {
        return (int) chargers.stream().filter(c -> c.zoneId().equals(zoneId) && holders.containsKey(c.stationId()))
                .count();
    }

    /** 그 존의 빈 자리가 없다. 충전기가 하나도 없는 존도 true. */
    public boolean isFull(String zoneId) {
        return chargers.stream().noneMatch(c -> c.zoneId().equals(zoneId) && !holders.containsKey(c.stationId()));
    }
}
