package com.sfaas3.team3.fms.charge.domain;

import com.sfaas3.team3.fms.charge.domain.ChargeSettings.Charger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 충전 관리(T3-44): 배터리로 충전 필요를 판정하고, 충전기 점유를 관리하며, 충전소로 보낼 AGV 를 정한다.
 * order 를 내보내지는 않는다(결정 목록만 돌려준다). 순수 Java, 스레드 안전하지 않다.
 *
 * <p>규칙:
 * <ul>
 * <li>배터리가 진입 기준 <b>이하</b>이면 NEEDED, 완료 기준 <b>이상</b>이 되어야 해제, 사이값은 현재 상태 유지.
 *     배터리가 없거나 0~100 을 벗어나면 상태를 바꾸지 않는다.
 * <li>task 가 있는 AGV 는 하던 일을 끝낸다. NEEDED 로 표시하고 새 배정에서는 빼지만 충전 order 는 task 가 없고 멈춘
 *     AGV 에만 낸다.
 * <li>충전기가 만석이면 WAITING(현재 위치에서 대기). 자리가 나면 다음 {@link #decide} 에서 MOVING 이 된다.
 * <li>MOVING → CHARGING 은 배정된 충전기 위에 멈춰 섰을 때. CHARGING → NONE 은 완료 기준 이상일 때(자리를 돌려준다).
 *     WAITING·MOVING 은 배터리 수치만으로 풀지 않는다.
 * <li>같은 보고가 두 번 와도 점유가 늘지 않는다.
 * </ul>
 */
public final class ChargeManager {

    /** "이 AGV 를 이 충전 스테이션으로 보내라"는 결정. */
    public record ChargeOrder(String agvId, String stationId) {}

    private static final class Agv {
        final String zoneId;
        ChargeState state = ChargeState.NONE;
        Double battery;
        boolean hasTask;
        boolean driving;

        Agv(String zoneId) {
            this.zoneId = zoneId;
        }
    }

    private final ChargeSettings settings;
    private final ChargerPool pool;
    private final Map<String, Agv> agvs = new LinkedHashMap<>();

    /** @param zoneOfAgv AGV ID → 충전 존(차체 CH-B, 부품 CH-A). 여기 없는 AGV 는 모른 채로 둔다 */
    public ChargeManager(ChargeSettings settings, Map<String, String> zoneOfAgv) {
        this.settings = settings;
        this.pool = new ChargerPool(settings.chargers());
        zoneOfAgv.forEach((id, zone) -> agvs.put(id, new Agv(zone)));
    }

    public ChargerPool pool() {
        return pool;
    }

    /**
     * AGV state 한 건을 반영한다.
     *
     * @param battery    배터리 %. null 이거나 0~100 밖이면 판정에 쓰지 않는다
     * @param hasTask    이 AGV 가 일반 task 를 안고 있다
     * @param standingAt 지금 서 있는 스테이션 ID(없으면 null)
     * @param driving    주행 중
     * @return 아는 AGV 면 true
     */
    public boolean onReport(String agvId, Double battery, boolean hasTask, String standingAt, boolean driving) {
        Agv a = agvs.get(agvId);
        if (a == null) {
            return false;
        }
        a.hasTask = hasTask;
        a.driving = driving;
        if (a.state == ChargeState.NONE || a.state == ChargeState.NEEDED) {
            // 이동·충전 중이 아닌데 자리를 들고 있다 = 실패한 뒤 서 있던 AGV. 그 노드를 떠났으면 돌려준다
            pool.chargerOf(agvId).filter(c -> !c.stationId().equals(standingAt)).ifPresent(c -> pool.release(agvId));
        }
        if (battery != null && !battery.isNaN() && battery >= 0 && battery <= 100) {
            a.battery = battery;
        }
        if (a.state == ChargeState.MOVING && !driving) {
            Optional<Charger> held = pool.chargerOf(agvId);
            if (held.isPresent() && held.get().stationId().equals(standingAt)) {
                a.state = ChargeState.CHARGING;
            }
        }
        if (a.battery != null) {
            judgeByBattery(agvId, a);
        }
        return true;
    }

    private void judgeByBattery(String agvId, Agv a) {
        double b = a.battery;
        switch (a.state) {
            case NONE -> {
                if (b <= settings.entryPct()) {
                    a.state = ChargeState.NEEDED;
                }
            }
            case NEEDED -> {
                if (b >= settings.releasePct()) {
                    a.state = ChargeState.NONE;
                }
            }
            case CHARGING -> {
                if (b >= settings.releasePct()) {
                    pool.release(agvId);
                    a.state = ChargeState.NONE; // 상태만 푼다. 충전소에서 나가는 order 는 만들지 않는다
                }
            }
            default -> { /* WAITING·MOVING 은 배터리만으로 풀지 않는다 */ }
        }
    }

    /**
     * 충전이 필요하고 쉬는(task 없음, 멈춤) AGV 에 충전기를 잡아 준다. 배터리가 낮은 AGV 가 먼저 잡는다(같으면 AGV ID 순).
     * 자리가 없으면 WAITING 으로 둔다. 이미 MOVING·CHARGING 인 AGV 에는 다시 내지 않는다.
     *
     * @param distance AGV → 충전기 거리(주입)
     * @return 이번에 새로 정한 충전 order
     */
    public List<ChargeOrder> decide(ChargerPool.Distance distance) {
        List<Map.Entry<String, Agv>> candidates = new ArrayList<>();
        for (Map.Entry<String, Agv> e : agvs.entrySet()) {
            Agv a = e.getValue();
            if ((a.state == ChargeState.NEEDED || a.state == ChargeState.WAITING) && !a.hasTask && !a.driving) {
                candidates.add(e);
            }
        }
        candidates.sort(Comparator
                .comparing((Map.Entry<String, Agv> e) -> e.getValue().battery,
                        Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(Map.Entry::getKey));
        List<ChargeOrder> orders = new ArrayList<>();
        for (Map.Entry<String, Agv> e : candidates) {
            Optional<Charger> c = pool.reserve(e.getKey(), e.getValue().zoneId, distance);
            if (c.isPresent()) {
                e.getValue().state = ChargeState.MOVING;
                orders.add(new ChargeOrder(e.getKey(), c.get().stationId()));
            } else {
                e.getValue().state = ChargeState.WAITING;
            }
        }
        return orders;
    }

    /** 충전을 마치고 떠났거나 충전 order 가 취소됐을 때: 자리를 돌려주고 상태를 푼다. 다음 보고에서 배터리로 다시 판정한다. */
    public void release(String agvId) {
        Agv a = agvs.get(agvId);
        if (a == null) {
            return;
        }
        pool.release(agvId);
        a.state = ChargeState.NONE;
    }

    /**
     * 충전 order 가 거절·취소돼 충전소에 못 갔다. 자리를 돌려주고 상태를 푼다(NONE). 이 AGV 는 다음 보고에서 배터리로 다시
     * 판정한다. 같은 보고에서 곧바로 다시 내보내지 않도록 호출하는 쪽이 그 보고는 {@link #onReport} 에 넘기지 않는다.
     * 모르는 AGV 면 무시하고, 두 번 불러도 같다.
     */
    public void fail(String agvId) {
        fail(agvId, null);
    }

    /**
     * 위 {@link #fail(String)} 와 같되, AGV 가 실제로는 자기가 잡은 충전기 노드에 서 있으면 자리를 돌려주지 않고 점유로
     * 유지한다(시뮬레이터는 점유 상호 배제를 하지 않고 cancelOrder 도 AGV 를 옮기지 않아서, 비운 것으로 보면 다른 AGV 가
     * 같은 노드로 가 겹친다). 유지한 자리는 그 AGV 가 떠나는 보고({@link #onReport})에서 돌려준다.
     *
     * @param standingAt 지금 서 있는 충전 스테이션 ID(충전기 노드가 아니면 null)
     */
    public void fail(String agvId, String standingAt) {
        Agv a = agvs.get(agvId);
        if (a == null) {
            return;
        }
        Optional<Charger> held = pool.chargerOf(agvId);
        if (held.isEmpty() || !held.get().stationId().equals(standingAt)) {
            pool.release(agvId);
        }
        a.state = ChargeState.NONE;
    }

    public ChargeState state(String agvId) {
        Agv a = agvs.get(agvId);
        return a == null ? ChargeState.NONE : a.state;
    }

    /** 새 일반 task 배정에서 뺄 AGV 인가. */
    public boolean excludedFromAssignment(String agvId) {
        return state(agvId).excludesGeneralWork();
    }

    /** 배정에서 뺀 이유(내부 사유·로그용). 계약 reason 이 아니다. */
    public Optional<String> exclusionReason(String agvId) {
        return switch (state(agvId)) {
            case NONE -> Optional.empty();
            case NEEDED -> Optional.of("BATTERY_LOW");
            case WAITING -> Optional.of("CHARGE_WAITING");
            case MOVING -> Optional.of("CHARGE_MOVING");
            case CHARGING -> Optional.of("CHARGING");
        };
    }
}
