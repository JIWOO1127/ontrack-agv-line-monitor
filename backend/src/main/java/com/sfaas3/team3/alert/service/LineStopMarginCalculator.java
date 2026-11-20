package com.sfaas3.team3.alert.service;

import com.sfaas3.team3.alert.domain.AlertMasterData;
import com.sfaas3.team3.alert.domain.AlertNote;
import com.sfaas3.team3.alert.domain.AlertSettings;
import com.sfaas3.team3.alert.domain.MarginCalc;
import com.sfaas3.team3.tracking.domain.EquipState;
import com.sfaas3.team3.tracking.domain.LineCondition;
import com.sfaas3.team3.tracking.domain.LineState;
import com.sfaas3.team3.tracking.domain.StepRecord;
import com.sfaas3.team3.tracking.domain.Vehicle;
import com.sfaas3.team3.tracking.service.CurrentStateStore;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * 메인 라인 정지 권고의 여유 계산 (S09, 계약 §4). Spring 없이 순수 Java, 시각은 매개변수로 받는다.
 *
 * <pre>
 * 여유     = T_full − T_clear
 * T_full  = (BF 칸 수 − 점유 칸 수) × 택트 + t_next
 * T_clear = max(ETA_agv→BF, ETA_cell_ready)
 * </pre>
 *
 * - t_next: 메인 라인에서 BF에 가장 가까운 차가 M5를 나올 때까지. 그 구역 시작 시각 + 택트 − 지금, 남은 구역마다 택트를 더한다.
 *   라인에 차가 없으면 무한대(BF가 찰 일이 없다).
 * - ETA_cell_ready: BF 맨 앞 차(BF에 가장 먼저 도착한 차)의 목적 셀 [기본, 넘침] 중 가장 빨리 받을 수 있는 셀의 시간.
 *   셀 = 사이클 − 작업 경과. 셀 설비 하나라도 고장·통신 끊김이면 그 셀은 무한대. 셀이 없는 사양(CHASSIS)·BF가 비었으면 0.
 * - BF 라인 상태를 아직 못 받았거나 통신 끊김이면 계산하지 않는다(empty).
 */
public class LineStopMarginCalculator {

    private final CurrentStateStore store;
    private final AlertMasterData master;
    private final AlertSettings settings;
    private final EtaSource etaSource;

    public LineStopMarginCalculator(CurrentStateStore store, AlertMasterData master, AlertSettings settings,
                                    EtaSource etaSource) {
        this.store = store;
        this.master = master;
        this.settings = settings;
        this.etaSource = etaSource;
    }

    /** M5 또는 BF가 실제로 막혔다: 권고가 아니라 라인 상태 경보(LINE_BLOCKED)로 다룬다 (B15) */
    public boolean lineBlocked() {
        return blocked(master.bfZone()) || (!master.mainZones().isEmpty() && blocked(master.mainZones().getLast()));
    }

    private boolean blocked(String zoneId) {
        if (zoneId == null) {
            return false; // 빈 기준정보(BF 없음)
        }
        return store.getLine(zoneId).map(l -> l.state() == LineCondition.BLOCKED).orElse(false);
    }

    public Optional<MarginResult> calculate(Instant now) {
        if (master.bfZone() == null) {
            return Optional.empty(); // 빈 기준정보(BF 없음): 판단하지 않는다
        }
        Optional<LineState> bf = store.getLine(master.bfZone());
        if (bf.isEmpty() || bf.get().state() == LineCondition.COMM_LOST) {
            return Optional.empty(); // BF 점유를 모르면 판단하지 않는다
        }
        int capacity = bf.get().capacity() != null && bf.get().capacity() > 0
                ? bf.get().capacity() : settings.bfCapacity();
        int occupied = bf.get().occupied() == null ? 0 : bf.get().occupied();
        int free = Math.max(0, capacity - occupied);
        double takt = settings.takt();

        List<Vehicle> vehicles = store.allVehicles();
        double tNext = nextLeaveM5(vehicles, now, takt);
        double tFull = free * takt + tNext;

        EtaSource.AgvEta agv = etaSource.etaToBf(now);
        CellEta cell = cellEta(vehicles, now);
        double tClear = Math.max(agv.seconds(), cell.seconds());
        MarginCalc calc = new MarginCalc(occupied, capacity, takt, tNext, tFull, tClear, agv.seconds(), cell.seconds());
        return Optional.of(notes(calc, agv, cell));
    }

    // ---- t_next ----

    private double nextLeaveM5(List<Vehicle> vehicles, Instant now, double takt) {
        List<String> main = master.mainZones();
        double best = Double.POSITIVE_INFINITY;
        for (Vehicle v : vehicles) {
            StepRecord current = current(v);
            if (current == null || current.endedAt() != null) {
                continue;
            }
            int index = main.indexOf(current.stepId());
            Instant began = current.startedAt() != null ? current.startedAt() : current.arrivedAt();
            if (index < 0 || began == null) {
                continue; // 메인 라인 컨베이어에 있는 차만 센다
            }
            double remainingHere = Math.max(0, takt - seconds(began, now));
            double t = remainingHere + (main.size() - 1 - index) * takt; // 뒤에 남은 구역마다 택트
            best = Math.min(best, t);
        }
        return best;
    }

    // ---- ETA_cell_ready ----

    /**
     * @param seconds  무한대면 목적 셀을 모두 못 씀
     * @param overflow 넘침 셀(S4)을 권할 수 있는지. 목적 셀이 하나뿐이거나 BF가 비었으면 null
     */
    private record CellEta(double seconds, String frontBody, String chosenCell, List<String> faults,
                           List<String> targetCells, Overflow overflow) {

        CellEta(double seconds, String frontBody, String chosenCell, List<String> faults, List<String> targetCells) {
            this(seconds, frontBody, chosenCell, faults, targetCells, null);
        }
    }

    /**
     * 넘침 셀(사양 시트의 마지막 셀, S4) 상태 (T3-87 5번: 실행할 수 있는 대응만 권한다).
     *
     * @param broken         고장·통신 끊김 설비. 없으면 빈 목록
     * @param occupied       셀에 차가 있다(사이클이 끝났어도 아직 나가지 않았으면 있다)
     * @param remaining      남은 작업 시간(초)
     * @param primaryBlocked 기본 셀이 하나라도 고장이거나 차가 있다 = 넘침 셀로 돌릴 이유가 있다
     */
    private record Overflow(String cell, List<String> broken, boolean occupied, double remaining,
                            boolean primaryBlocked) {
    }

    private CellEta cellEta(List<Vehicle> vehicles, Instant now) {
        Optional<Vehicle> front = vehicles.stream()
                .filter(v -> isAt(v, master.bfZone()))
                .min(Comparator.comparing(v -> current(v).arrivedAt(), Comparator.nullsLast(Comparator.naturalOrder())));
        if (front.isEmpty()) {
            return new CellEta(0, null, null, List.of(), List.of()); // BF가 비었다
        }
        String spec = front.get().spec();
        List<String> cells = spec == null ? List.of() : master.specCells().getOrDefault(spec, List.of());
        if (cells.isEmpty()) {
            return new CellEta(0, front.get().bodyNo(), null, List.of(), cells); // CHASSIS: 셀 없이 BF → Q1
        }
        double best = Double.POSITIVE_INFINITY;
        String chosen = null;
        List<String> faults = new ArrayList<>();
        for (String cell : cells) {
            List<String> broken = brokenEquipments(cell);
            if (!broken.isEmpty()) {
                faults.add(cell + "(" + String.join(", ", broken) + ")");
                continue;
            }
            double ready = cellReady(cell, vehicles, now);
            if (ready < best) {
                best = ready;
                chosen = cell;
            }
        }
        return new CellEta(best, front.get().bodyNo(), chosen, faults, cells, overflow(cells, vehicles, now));
    }

    private Overflow overflow(List<String> cells, List<Vehicle> vehicles, Instant now) {
        if (cells.size() < 2) {
            return null; // 넘침 셀이 없는 사양
        }
        String overflow = cells.getLast();
        boolean primaryBlocked = cells.subList(0, cells.size() - 1).stream()
                .anyMatch(c -> !brokenEquipments(c).isEmpty() || occupied(c, vehicles));
        return new Overflow(overflow, brokenEquipments(overflow), occupied(overflow, vehicles),
                cellReady(overflow, vehicles, now), primaryBlocked);
    }

    private static boolean occupied(String cell, List<Vehicle> vehicles) {
        return vehicles.stream().anyMatch(v -> isAt(v, cell));
    }

    private List<String> brokenEquipments(String cell) {
        List<String> broken = new ArrayList<>();
        for (String equipId : master.cellEquipments().getOrDefault(cell, java.util.Set.of()).stream().sorted().toList()) {
            store.getEquipment(equipId)
                    .filter(e -> e.state() == EquipState.FAULT || e.state() == EquipState.COMM_LOST)
                    .ifPresent(e -> broken.add(equipId + " " + e.state()));
        }
        return broken;
    }

    /** 셀에 있는 차의 남은 작업 시간 = 사이클 − 경과. 차가 없으면 0 */
    private double cellReady(String cell, List<Vehicle> vehicles, Instant now) {
        double remaining = 0;
        for (Vehicle v : vehicles) {
            if (!isAt(v, cell)) {
                continue;
            }
            StepRecord here = current(v);
            double elapsed = here.startedAt() == null ? 0 : seconds(here.startedAt(), now);
            remaining = Math.max(remaining, Math.max(0, master.cycleOf(cell, v.spec()) - elapsed));
        }
        return remaining;
    }

    // ---- 원인 후보·조치 제안 ----

    private MarginResult notes(MarginCalc calc, EtaSource.AgvEta agv, CellEta cell) {
        record Weighted(double weight, AlertNote note) {
        }
        List<Weighted> causes = new ArrayList<>();
        List<AlertNote> actions = new ArrayList<>();
        if (agv.seconds() > 0) {
            causes.add(new Weighted(agv.seconds(), new AlertNote(AlertNote.BODY_AGV_SHORTAGE, agv.summary())));
            if (!agv.stalledActions().isEmpty()) {
                actions.addAll(agv.stalledActions()); // 진행 없음 AGV가 있으면 그 AGV의 사람 할 일이 먼저 (T3-75)
            } else if (agv.kind() == EtaSource.Kind.IDLE) {
                actions.add(new AlertNote(AlertNote.PRIORITIZE_IDLE_AGV, "유휴 차체 AGV를 BF에 우선 배정"));
            } else if (agv.kind() == EtaSource.Kind.NONE) {
                actions.add(new AlertNote(AlertNote.ACTION_UNAVAILABLE, "AGV 우선 배정 불가: 쉬는 차체 AGV 없음"));
            } // PICKUP: 담당 AGV가 이미 오고 있다. 배정할 것이 없다 (T3-87)
        }
        if (cell.seconds() > 0) {
            String front = "BF 맨 앞 " + cell.frontBody();
            if (Double.isInfinite(cell.seconds())) {
                causes.add(new Weighted(cell.seconds(), new AlertNote(AlertNote.CELL_FAULT,
                        front + "의 목적 셀을 쓸 수 없음: " + String.join(", ", cell.faults()))));
            } else {
                String faultNote = cell.faults().isEmpty() ? "" : " (고장: " + String.join(", ", cell.faults()) + ")";
                causes.add(new Weighted(cell.seconds(), new AlertNote(AlertNote.CELL_FULL,
                        front + "의 목적 셀 " + cell.chosenCell() + " 작업 중, 남은 " + Math.round(cell.seconds()) + "초"
                                + faultNote)));
            }
        }
        overflowAction(cell.overflow()).ifPresent(actions::add);
        causes.sort(Comparator.comparingDouble(Weighted::weight).reversed()); // 여유를 더 깎은 원인부터
        return new MarginResult(calc, causes.stream().map(Weighted::note).toList(), actions);
    }

    /**
     * 넘침 셀(S4) 대체 투입은 기본 셀이 막혔고 S4가 비어 있고 고장이 아닐 때만 권한다 (T3-87 5번).
     * 기본 셀이 막혔는데 S4도 못 쓰면 못 하는 이유를 보인다. 기본 셀이 비었으면 아무것도 내지 않는다.
     * S4로 가는 중인 운반(예약)은 보지 않는다: 셀 → 스테이션 기준정보가 경보 쪽에 없다 (확인 필요).
     */
    private static Optional<AlertNote> overflowAction(Overflow o) {
        if (o == null || !o.primaryBlocked()) {
            return Optional.empty();
        }
        if (!o.broken().isEmpty()) {
            return Optional.of(new AlertNote(AlertNote.ACTION_UNAVAILABLE,
                    o.cell() + " 대체 투입 불가: " + o.cell() + " 고장(" + String.join(", ", o.broken()) + ")"));
        }
        if (o.occupied()) {
            return Optional.of(new AlertNote(AlertNote.ACTION_UNAVAILABLE,
                    o.cell() + " 대체 투입 불가: " + o.cell() + " 작업 중, 남은 " + Math.round(o.remaining()) + "초"));
        }
        return Optional.of(new AlertNote(AlertNote.USE_S4, o.cell() + "(유연 셀) 대체 투입"));
    }

    // ---- 도움 ----

    /** 차의 지금 공정 = 가장 최근에 기록된 공정 (VehicleResponse.current_step과 같은 기준) */
    private static StepRecord current(Vehicle v) {
        return v.steps().isEmpty() ? null : v.steps().getLast();
    }

    private static boolean isAt(Vehicle v, String zoneId) {
        StepRecord current = current(v);
        return current != null && current.stepId().equals(zoneId) && current.endedAt() == null;
    }

    private static double seconds(Instant from, Instant to) {
        return Duration.between(from, to).toMillis() / 1000.0;
    }
}
