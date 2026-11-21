package com.sfaas3.team3.alert.service;

import com.sfaas3.team3.alert.domain.AlertMasterData;
import com.sfaas3.team3.alert.domain.AlertNote;
import com.sfaas3.team3.alert.domain.AlertSettings;
import com.sfaas3.team3.alert.domain.LineStopCause;
import com.sfaas3.team3.alert.domain.MarginCalc;
import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipState;
import com.sfaas3.team3.tracking.domain.FmsTask;
import com.sfaas3.team3.tracking.domain.KitStock;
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
 *   셀에 도착했는데 시작하지 않은 차가 결품(그 셀 키트 재고 ≤ 0)이면 키트 공급 도착 예상 + 사이클. 공급이 없으면 무한대,
 *   공급 ETA를 믿을 수 없으면 무한대 + 모름(UNKNOWN). 원인 줄은 KIT_SHORTAGE (T3-93).
 * - BF 라인 상태를 아직 못 받았거나 통신 끊김이면 계산하지 않는다(empty).
 */
public class LineStopMarginCalculator {

    private static final String KIT_SUPPLY = "KIT_SUPPLY";

    private final CurrentStateStore store;
    private final AlertMasterData master;
    private final AlertSettings settings;
    private final EtaSource etaSource;
    private final KitStockSource kitStocks;

    public LineStopMarginCalculator(CurrentStateStore store, AlertMasterData master, AlertSettings settings,
                                    EtaSource etaSource, KitStockSource kitStocks) {
        this.store = store;
        this.master = master;
        this.settings = settings;
        this.etaSource = etaSource;
        this.kitStocks = kitStocks;
    }

    /** 키트 재고를 보지 않는 계산 (결품 연결 전과 같다). 시험용 */
    public LineStopMarginCalculator(CurrentStateStore store, AlertMasterData master, AlertSettings settings,
                                    EtaSource etaSource) {
        this(store, master, settings, etaSource, KitStockSource.NONE);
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
        MarginCalc calc = new MarginCalc(occupied, capacity, takt, tNext, tFull, tClear, agv.seconds(), cell.seconds(),
                agv.unknown(), cell.unknown(), // 모르는 것이 있으면 UNKNOWN 판단에 쓴다 (AGV T3-87 4번, 셀 결품 T3-93)
                primaryCause(agv, cell));
        return Optional.of(notes(calc, agv, cell));
    }

    // ---- 결정 원인 (T3-100) ----

    /**
     * T_clear를 정한 쪽의 원인 하나. etaCell ≥ etaAgv면 셀 쪽(둘 다 무한대여도 셀 쪽), 아니면 AGV 쪽.
     * T_clear가 0이면 여유를 깎은 쪽이 없으므로 null. 기준표는 docs/api/alerts.md "결정 원인".
     */
    private static LineStopCause primaryCause(EtaSource.AgvEta agv, CellEta cell) {
        if (Math.max(agv.seconds(), cell.seconds()) <= 0) {
            return null;
        }
        if (cell.seconds() >= agv.seconds()) {
            if (Double.isInfinite(cell.seconds())) {
                // 목적 셀을 모두 못 쓴다: 고장 셀이 하나라도 있으면 고장, 없으면 결품 셀뿐이다
                return cell.faults().isEmpty() ? LineStopCause.KIT_SHORTAGE : LineStopCause.CELL_FAULT;
            }
            return cell.shortageAt(cell.chosenCell()) ? LineStopCause.KIT_SHORTAGE : LineStopCause.CELL_FULL;
        }
        // AGV 쪽: 유한·무한 관계없이 진행 없음 → 통신 끊김 순(담당 AGV 무효 또는 뺀 AGV가 더 가까움, 11/21 조정).
        // 모름은 무한대일 때만
        if (agv.stalled()) {
            return LineStopCause.AGV_STALLED;
        }
        if (agv.commLost()) {
            return LineStopCause.AGV_COMM_LOST;
        }
        if (Double.isInfinite(agv.seconds()) && agv.unknown()) {
            return LineStopCause.UNKNOWN;
        }
        return LineStopCause.AGV_SHORTAGE;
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
     * @param seconds     무한대면 목적 셀을 모두 못 씀
     * @param unknown     목적 셀 중 모르는 셀(결품인데 키트 공급 ETA가 무효)이 있다 (T3-93, MarginCalc.cellUnknown)
     * @param shortages   결품인 목적 셀의 원인 줄. 목적 셀 순서
     * @param overflow    넘침 셀(S4)을 권할 수 있는지. 목적 셀이 하나뿐이거나 BF가 비었으면 null
     */
    private record CellEta(double seconds, String frontBody, String chosenCell, List<String> faults,
                           List<String> targetCells, boolean unknown, List<Shortage> shortages, Overflow overflow) {

        CellEta(double seconds, String frontBody, String chosenCell, List<String> faults, List<String> targetCells) {
            this(seconds, frontBody, chosenCell, faults, targetCells, false, List.of(), null);
        }

        boolean shortageAt(String cell) {
            return shortages.stream().anyMatch(s -> s.cell().equals(cell));
        }
    }

    /**
     * 넘침 셀(사양 시트의 마지막 셀, S4) 상태 (T3-87 5번: 실행할 수 있는 대응만 권한다).
     *
     * @param broken         고장·통신 끊김 설비. 없으면 빈 목록
     * @param occupied       셀에 차가 있다(사이클이 끝났어도 아직 나가지 않았으면 있다)
     * @param remaining      남은 작업 시간(초)
     * @param primaryBlocked 기본 셀이 하나라도 고장이거나 차가 있다 = 넘침 셀로 돌릴 이유가 있다
     * @param shortage       넘침 셀의 차가 키트 결품으로 시작하지 못하고 있다 (T3-93)
     */
    private record Overflow(String cell, List<String> broken, boolean occupied, double remaining,
                            boolean primaryBlocked, boolean shortage) {
    }

    /**
     * 셀 하나가 차를 받을 수 있게 되는 시간.
     *
     * @param unknown  결품인데 키트 공급 ETA를 믿을 수 없어 무한대로 둔 것 (확정이 아님)
     * @param shortage 결품이면 그 원인 줄, 아니면 null
     */
    private record Ready(double seconds, boolean unknown, Shortage shortage) {
    }

    /** 결품 셀 하나의 원인 줄 (T3-93) */
    private record Shortage(String cell, AlertNote note) {
    }

    /** 결품 셀의 키트 공급: 키트가 셀에 오기까지 남은 초(무한대 가능)와 원인 줄 끝에 붙일 설명 */
    private record Supply(double seconds, boolean unknown, String text) {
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
        boolean unknown = false;
        List<String> faults = new ArrayList<>();
        List<Shortage> shortages = new ArrayList<>();
        for (String cell : cells) {
            List<String> broken = brokenEquipments(cell);
            if (!broken.isEmpty()) {
                faults.add(cell + "(" + String.join(", ", broken) + ")");
                continue;
            }
            Ready ready = cellReady(cell, vehicles, now);
            unknown |= ready.unknown();
            if (ready.shortage() != null) {
                shortages.add(ready.shortage());
            }
            if (ready.seconds() < best) {
                best = ready.seconds();
                chosen = cell;
            }
        }
        return new CellEta(best, front.get().bodyNo(), chosen, faults, cells, unknown, shortages,
                overflow(cells, vehicles, now));
    }

    private Overflow overflow(List<String> cells, List<Vehicle> vehicles, Instant now) {
        if (cells.size() < 2) {
            return null; // 넘침 셀이 없는 사양
        }
        String overflow = cells.getLast();
        boolean primaryBlocked = cells.subList(0, cells.size() - 1).stream()
                .anyMatch(c -> !brokenEquipments(c).isEmpty() || occupied(c, vehicles));
        Ready ready = cellReady(overflow, vehicles, now);
        return new Overflow(overflow, brokenEquipments(overflow), occupied(overflow, vehicles), ready.seconds(),
                primaryBlocked, ready.shortage() != null);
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

    /**
     * 셀에 있는 차의 남은 작업 시간 = 사이클 − 경과. 차가 없으면 0.
     * 도착했는데 시작하지 않은 차가 결품(그 셀 키트 재고 ≤ 0)이면 키트 도착 예상 + 사이클 (T3-93 D1).
     * 키트가 와야 시작하고, 시작한 뒤 사이클만큼 더 있어야 셀이 빈다.
     */
    private Ready cellReady(String cell, List<Vehicle> vehicles, Instant now) {
        double remaining = 0;
        boolean unknown = false;
        Shortage shortage = null;
        for (Vehicle v : vehicles) {
            if (!isAt(v, cell)) {
                continue;
            }
            StepRecord here = current(v);
            double cycle = master.cycleOf(cell, v.spec());
            if (here.startedAt() != null) {
                remaining = Math.max(remaining, Math.max(0, cycle - seconds(here.startedAt(), now)));
                continue; // 이미 시작했다 = 키트를 이미 썼다. 지금 재고가 0이어도 결품이 아니다
            }
            Optional<KitStock> stock = shortStock(cell, v.spec());
            if (stock.isEmpty()) {
                remaining = Math.max(remaining, cycle); // 곧 시작한다(또는 재고 값을 몰라 결품으로 보지 않는다)
                continue;
            }
            Supply supply = supply(cell, stock.get(), now);
            remaining = Math.max(remaining, supply.seconds() + cycle); // 무한대 + 사이클 = 무한대
            unknown |= supply.unknown();
            shortage = new Shortage(cell, new AlertNote(AlertNote.KIT_SHORTAGE,
                    "결품: " + cell + " 키트 " + stock.get().qty() + "개, 공급 중 " + stock.get().inboundQty() + "개 · "
                            + supply.text()));
        }
        return new Ready(remaining, unknown, shortage);
    }

    /** 이 사양 차가 이 셀에서 쓸 키트의 재고가 0 이하면 그 재고. 키트가 없는 사양·재고 값 없음(이벤트 못 받음)은 empty */
    private Optional<KitStock> shortStock(String cell, String spec) {
        String kit = spec == null ? null : master.specKits().get(spec);
        if (kit == null) {
            return Optional.empty();
        }
        return kitStocks.find(cell, kit).filter(s -> s.qty() <= 0);
    }

    /**
     * 결품 셀로 오는 키트 공급 (T3-93). KIT_SUPPLY의 eta_s는 키트 하역 스테이션 도착(최종 배송 완료)까지 남은 시간이라
     * 그대로 "키트가 셀에 오는 시간"이다. BF 쪽 pickup_eta_s처럼 받은 값을 그대로 쓴다(ts 이후 경과는 빼지 않는다).
     *
     * - 끝나지 않은 KIT_SUPPLY 중 하역 셀·키트가 같은 task만 본다. 없으면 무한대(확정): '공급 작업 없음'
     * - ETA가 유효한 task를 빠른 순으로 qty를 더해 재고가 1개 이상이 되는 task의 ETA
     * - 유효한 task로 모자라는데 ETA를 믿을 수 없는 task가 있으면 무한대 + 모름(#128 원칙: 자료 누락만으로 확정하지 않음)
     * - 모두 유효한데도 모자라면 무한대(확정): '공급 수량 부족'
     */
    private Supply supply(String cell, KitStock stock, Instant now) {
        List<FmsTask> tasks = store.allTasks().stream()
                .filter(t -> KIT_SUPPLY.equals(t.type()) && !t.finished())
                .filter(t -> stock.kitCode().equals(t.kitCode()))
                .filter(t -> cell.equals(master.kitStationZones().get(t.toStation())))
                .sorted(Comparator.comparing(FmsTask::taskId)) // 같은 입력이면 같은 결과
                .toList();
        if (tasks.isEmpty()) {
            return new Supply(Double.POSITIVE_INFINITY, false, "공급 작업 없음");
        }
        List<FmsTask> valid = new ArrayList<>();
        List<String> invalid = new ArrayList<>();
        for (FmsTask t : tasks) {
            String reason = invalidSupplyReason(t, now);
            if (reason == null) {
                valid.add(t);
            } else {
                invalid.add(supplyLabel(t) + " 도착 확인 필요(" + reason + ")");
            }
        }
        valid.sort(Comparator.comparing(FmsTask::etaS).thenComparing(FmsTask::taskId));
        int after = stock.qty();
        for (FmsTask t : valid) {
            after += t.qty() == null ? 0 : t.qty();
            if (after >= 1) { // 차 1대당 1키트 (키트 시트 per_vehicle, 가정)
                return new Supply(t.etaS(), false, supplyLabel(t) + " 도착 " + t.etaS() + "초");
            }
        }
        if (!invalid.isEmpty()) {
            return new Supply(Double.POSITIVE_INFINITY, true, String.join(", ", invalid));
        }
        return new Supply(Double.POSITIVE_INFINITY, false, "공급 수량 부족");
    }

    /** @return 공급 ETA를 믿을 수 없는 이유. 믿을 수 있으면 null. BfPickupEtaSource와 같은 기준 */
    private String invalidSupplyReason(FmsTask t, Instant now) {
        if ("BLOCKED".equals(t.status())) {
            return "BLOCKED"; // FMS는 BLOCKED에서 마지막 eta_s를 다시 낸다(interface.md §3.7)
        }
        if (t.agvId() == null || "PLANNED".equals(t.status())) {
            return "배정 전";
        }
        if (t.etaS() == null) {
            return "값 없음";
        }
        Duration age = Duration.between(t.ts(), now);
        if (age.compareTo(BfPickupEtaSource.DEFAULT_STALE_AFTER) > 0) {
            return age.toSeconds() + "초 전 값";
        }
        Optional<AgvStatus> agv = store.getAgv(t.agvId());
        if (agv.isEmpty()) {
            return "AGV 상태 모름";
        }
        if (agv.get().commLost()) {
            return "통신 끊김";
        }
        return null;
    }

    private static String supplyLabel(FmsTask t) {
        return t.agvId() != null ? t.agvId() : t.taskId();
    }

    // ---- 원인 후보·조치 제안 ----

    private MarginResult notes(MarginCalc calc, EtaSource.AgvEta agv, CellEta cell) {
        /** cellSide: 같은 무게면 셀 쪽 줄을 먼저 둔다(결정 원인 규칙 etaCell ≥ etaAgv → 셀 쪽과 맞춤, T3-100) */
        record Weighted(double weight, boolean cellSide, AlertNote note) {
            Weighted(double weight, AlertNote note) {
                this(weight, true, note);
            }
        }
        List<Weighted> causes = new ArrayList<>();
        List<AlertNote> actions = new ArrayList<>();
        if (agv.seconds() > 0) {
            causes.add(new Weighted(agv.seconds(), false,
                    new AlertNote(AlertNote.BODY_AGV_SHORTAGE, agv.summary())));
            // 진행 없음 AGV의 사람 할 일만 권한다 (T3-75). 어떤 AGV를 BF로 보낼지는 FMS가 정하므로
            // "유휴 AGV 우선 배정"이나 "배정 불가" 안내는 내지 않는다. AGV 부족은 위 원인으로 보인다 (T3-88)
            actions.addAll(agv.stalledActions());
        }
        if (cell.seconds() > 0) {
            String front = "BF 맨 앞 " + cell.frontBody();
            if (Double.isInfinite(cell.seconds())) {
                if (!cell.faults().isEmpty()) { // 결품만으로 무한대면 아래 결품 줄이 원인이다
                    causes.add(new Weighted(cell.seconds(), new AlertNote(AlertNote.CELL_FAULT,
                            front + "의 목적 셀을 쓸 수 없음: " + String.join(", ", cell.faults()))));
                }
            } else if (!cell.shortageAt(cell.chosenCell())) { // 고른 셀이 결품이면 만재가 아니라 결품 줄로 보인다
                String faultNote = cell.faults().isEmpty() ? "" : " (고장: " + String.join(", ", cell.faults()) + ")";
                causes.add(new Weighted(cell.seconds(), new AlertNote(AlertNote.CELL_FULL,
                        front + "의 목적 셀 " + cell.chosenCell() + " 작업 중, 남은 " + Math.round(cell.seconds()) + "초"
                                + faultNote)));
            }
        }
        // 결품 셀 줄 (T3-93). 무게는 셀 쪽 시간: 다른 셀(S4)이 받을 수 있으면 여유를 깎지 않았으니 뒤로 간다
        cell.shortages().forEach(s -> causes.add(new Weighted(cell.seconds(), s.note())));
        overflowAction(cell.overflow()).ifPresent(actions::add);
        // 여유를 더 깎은 원인부터. 같으면 셀 쪽 먼저(첫 줄 = 결정 원인). 셀 쪽끼리는 넣은 순서(안정 정렬)
        causes.sort(Comparator.comparingDouble(Weighted::weight).reversed()
                .thenComparing(Weighted::cellSide, Comparator.reverseOrder()));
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
        if (o.shortage()) { // 차가 키트를 기다린다: "작업 중"이 아니다 (T3-93)
            return Optional.of(new AlertNote(AlertNote.ACTION_UNAVAILABLE,
                    o.cell() + " 대체 투입 불가: " + o.cell() + " 키트 결품"));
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
