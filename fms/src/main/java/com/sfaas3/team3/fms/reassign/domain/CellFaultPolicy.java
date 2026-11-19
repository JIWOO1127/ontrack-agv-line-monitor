package com.sfaas3.team3.fms.reassign.domain;

import com.sfaas3.team3.fms.cell.domain.CellSelector.CellStatus;
import com.sfaas3.team3.fms.task.domain.Task;
import com.sfaas3.team3.fms.task.domain.TaskStatus;
import com.sfaas3.team3.fms.task.domain.TaskType;
import java.util.Set;

/**
 * 셀 고장 재배정 규칙(T3-27, 서지우 11/18 22:16 결정). 순수 Java.
 * <ul>
 *   <li>트리거: 설비 상태 FAULT 뿐. 복구·다른 상태는 무시한다.
 *   <li>대상: 그 셀을 도착지로 가는 차체 운반 leg 1 중 하역 지점에 도착하기 전(ASSIGNED·TO_PICKUP·TO_DROPOFF).
 *       LOADING(싣는 중)·UNLOADING 이후는 건드리지 않는다.
 *   <li>새 도착지는 S4 하나. S4 가 고장·점유·다른 task 예약이면 옮기지 않고 BLOCKED(CELL_FAULT)로 둔다.
 *   <li>복구돼도 되돌리지 않는다(되돌리는 코드가 없다).
 * </ul>
 */
public final class CellFaultPolicy {
    private CellFaultPolicy() {}

    /** 고장 셀의 task 를 보내는 곳(기준정보 specs 의 넘침 셀 S4). */
    public static final String FALLBACK_CELL = "S4";
    /** 옮길 수 없어 task 를 막을 때의 block_cause. */
    public static final String CELL_FAULT = "CELL_FAULT";

    private static final Set<TaskStatus> MOVABLE = Set.of(TaskStatus.ASSIGNED, TaskStatus.TO_PICKUP, TaskStatus.TO_DROPOFF);

    /** @param faultedZone 고장 난 셀(`S1`) */
    public static boolean isAffected(Task t, String faultedZone) {
        return t.type() == TaskType.BODY_TRANSFER && t.leg() == 1 && faultedZone.equals(t.destination())
                && t.agvId() != null && MOVABLE.contains(t.status());
    }

    /** S4 로 옮길 수 있나: 고장 난 셀이 S4 자신이 아니고, S4 가 고장·점유가 아니며 다른 task 가 잡지 않았다. */
    public static boolean fallbackUsable(String faultedZone, CellStatus fallback, Set<String> reservedCells) {
        return !FALLBACK_CELL.equals(faultedZone) && fallback.usable() && !reservedCells.contains(FALLBACK_CELL);
    }

    /** 싣기 전이면 새 경로는 출발지를 거친다. 싣고 가는 중이면 현재 노드에서 곧장 S4 로 간다. */
    public static boolean viaPickup(TaskStatus suspended) {
        return suspended == TaskStatus.ASSIGNED || suspended == TaskStatus.TO_PICKUP;
    }
}
