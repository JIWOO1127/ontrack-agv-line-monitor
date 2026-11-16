package com.sfaas3.team3.alert.service;

import com.sfaas3.team3.alert.domain.Alert;
import com.sfaas3.team3.alert.domain.AlertLevel;
import com.sfaas3.team3.alert.domain.AlertNote;
import com.sfaas3.team3.alert.domain.AlertType;
import com.sfaas3.team3.alert.domain.TargetKind;
import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipmentState;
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

    public BasicAlertRules(AlertBook book, Set<String> inverterEquipIds) {
        this.book = book;
        this.inverterEquipIds = Set.copyOf(inverterEquipIds);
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
            case COMM_LOST -> add(changed, book.ensureOpen(comm, AlertLevel.WARNING,
                    List.of(new AlertNote(AlertType.COMM_LOST.name(), id + " 신호 없음")), now));
            case RUN, IDLE, STOP -> {
                add(changed, book.ensureCleared(fault, now));
                add(changed, book.ensureCleared(comm, now));
            }
        }
        return changed;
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

    public List<Alert> onAgv(AgvStatus s, Instant now) {
        List<Alert> changed = new ArrayList<>();
        Alert.Key comm = new Alert.Key(AlertType.COMM_LOST, TargetKind.AGV, s.agvId());
        if (s.commLost()) {
            add(changed, book.ensureOpen(comm, AlertLevel.WARNING,
                    List.of(new AlertNote(AlertType.COMM_LOST.name(), s.agvId() + " 신호 없음")), now));
        } else {
            add(changed, book.ensureCleared(comm, now));
        }
        return changed;
    }

    private static void add(List<Alert> changed, Optional<Alert> alert) {
        alert.ifPresent(changed::add);
    }
}
