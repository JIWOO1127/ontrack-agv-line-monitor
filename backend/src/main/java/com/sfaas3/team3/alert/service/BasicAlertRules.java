package com.sfaas3.team3.alert.service;

import com.sfaas3.team3.alert.domain.Alert;
import com.sfaas3.team3.alert.domain.AlertLevel;
import com.sfaas3.team3.alert.domain.AlertNote;
import com.sfaas3.team3.alert.domain.AlertType;
import com.sfaas3.team3.alert.domain.TargetKind;
import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.FmsTask;
import com.sfaas3.team3.tracking.domain.LineCondition;
import com.sfaas3.team3.tracking.domain.LineState;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 기본 경보 (B07, B15). M8의 지금 상태 하나를 보고 열거나 해제할 경보를 돌려준다. 순수 Java.
 *
 * - 설비 FAULT → EQUIP_FAULT(인버터 설비면 INV_TRIP). 메시지로 RUN·IDLE·STOP이 오면 해제
 * - 통신 끊김(설비·구역·AGV) → COMM_LOST. 다시 받으면 해제
 * - 라인 BLOCKED → LINE_BLOCKED. 메시지로 RUN·STOP이 오면 해제
 * 고장 중에 통신이 끊기면(COMM_LOST) 고장 경보는 그대로 둔다: 실제로 고쳐졌는지 모르기 때문이다 (decision D-059).
 */
public class BasicAlertRules {

    private final AlertBook book;
    private final Set<String> inverterEquipIds;
    private final Set<String> nonMonitoredEquipIds;

    public BasicAlertRules(AlertBook book, Set<String> inverterEquipIds) {
        this(book, inverterEquipIds, Set.of());
    }

    public BasicAlertRules(AlertBook book, Set<String> inverterEquipIds, Set<String> nonMonitoredEquipIds) {
        this.book = book;
        this.inverterEquipIds = Set.copyOf(inverterEquipIds);
        this.nonMonitoredEquipIds = Set.copyOf(nonMonitoredEquipIds);
    }

    public List<Alert> onEquipment(EquipmentState s, Instant now) {
        List<Alert> changed = new ArrayList<>();
        String id = s.equipId();
        AlertType faultType = inverterEquipIds.contains(id) ? AlertType.INV_TRIP : AlertType.EQUIP_FAULT;
        Alert.Key fault = new Alert.Key(faultType, TargetKind.EQUIPMENT, id);
        Alert.Key comm = new Alert.Key(AlertType.COMM_LOST, TargetKind.EQUIPMENT, id);
        switch (s.state()) {
            case FAULT -> {
                String alarm = s.alarmCode() == null ? "" : " " + s.alarmCode();
                add(changed, book.ensureOpen(fault, AlertLevel.CRITICAL,
                        List.of(new AlertNote(faultType.name(), id + " 고장" + alarm)), now));
                add(changed, book.ensureCleared(comm, now));
            }
            case COMM_LOST -> {
                if (nonMonitoredEquipIds.contains(id)) {
                    add(changed, book.ensureCleared(comm, now));
                } else {
                    add(changed, book.ensureOpen(comm, AlertLevel.WARNING,
                            List.of(new AlertNote(AlertType.COMM_LOST.name(), id + " 신호 없음")), now));
                }
            }
            case RUN, IDLE, STOP -> {
                add(changed, book.ensureCleared(fault, now));
                add(changed, book.ensureCleared(comm, now));
            }
        }
        return changed;
    }

    /** 기준정보 반영·재시작 시 이미 열려 있는 감시 제외 설비의 통신 끊김 경보를 해제한다. */
    public List<Alert> clearNonMonitoredCommunicationAlerts(Instant now) {
        List<Alert> changed = new ArrayList<>();
        for (String equipId : nonMonitoredEquipIds) {
            add(changed, book.ensureCleared(
                    new Alert.Key(AlertType.COMM_LOST, TargetKind.EQUIPMENT, equipId), now));
        }
        return changed;
    }

    Set<String> nonMonitoredEquipIds() {
        return nonMonitoredEquipIds;
    }

    public List<Alert> onLine(LineState s, Instant now) {
        List<Alert> changed = new ArrayList<>();
        String id = s.zoneId();
        Alert.Key blocked = new Alert.Key(AlertType.LINE_BLOCKED, TargetKind.ZONE, id);
        Alert.Key comm = new Alert.Key(AlertType.COMM_LOST, TargetKind.ZONE, id);
        if (s.state() == LineCondition.COMM_LOST) {
            add(changed, book.ensureOpen(comm, AlertLevel.WARNING,
                    List.of(new AlertNote(AlertType.COMM_LOST.name(), id + " 라인 신호 없음")), now));
            return changed;
        }
        add(changed, book.ensureCleared(comm, now));
        if (s.state() == LineCondition.BLOCKED) {
            String reason = s.stopReason() == null ? "" : " (" + s.stopReason() + ")";
            add(changed, book.ensureOpen(blocked, AlertLevel.CRITICAL,
                    List.of(new AlertNote(AlertType.LINE_BLOCKED.name(), id + " 막힘" + reason)), now));
        } else {
            add(changed, book.ensureCleared(blocked, now));
        }
        return changed;
    }

    /**
     * AGV 통신 끊김 → COMM_LOST(WARNING). 원인·조치는 끊기기 직전 정보로 한 번 만든다(T3-61, AgvCommLostNotes).
     * 이미 열려 있으면(확인했어도) 그대로 둔다: 끊긴 뒤 바뀐 FMS 정보로 "직전" 문구를 덮어쓰지 않고, 다시 보내지도 않는다.
     *
     * @param task s.orderId()로 찾은 FMS task. 없으면 null
     */
    public List<Alert> onAgv(AgvStatus s, FmsTask task, Instant now) {
        List<Alert> changed = new ArrayList<>();
        Alert.Key comm = new Alert.Key(AlertType.COMM_LOST, TargetKind.AGV, s.agvId());
        if (s.commLost()) {
            if (book.active(comm).isEmpty()) {
                add(changed, book.ensureOpen(comm, AlertLevel.WARNING, AgvCommLostNotes.causes(s, task),
                        AgvCommLostNotes.actions(s, task), now));
            }
        } else {
            add(changed, book.ensureCleared(comm, now));
        }
        return changed;
    }

    private static void add(List<Alert> changed, Optional<Alert> alert) {
        alert.ifPresent(changed::add);
    }
}
