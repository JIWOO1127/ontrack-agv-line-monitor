package com.sfaas3.team3.fms.mqtt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.sfaas3.team3.fms.mqtt.VdaOrderBuilder.NodeAction;
import com.sfaas3.team3.fms.task.domain.TaskType;
import java.util.List;
import org.junit.jupiter.api.Test;

/** task → HARD pick/drop 액션(T3-42 2-3). 차체는 BODY·loadId=body_no, 키트는 KIT·loadId=task_id(agv-kit-load.md). */
class OrderActionsTest {

    @Test
    void bodyTransferPicksAtTheSourceAndDropsAtTheLastNodeWithTheBodyNumber() {
        List<NodeAction> a = OrderActions.forTask(TaskType.BODY_TRANSFER, "T-1", "PV5-261119-0001", 6, 2);
        assertEquals(List.of(
                NodeAction.pick(2, "T-1-pick", "PV5-261119-0001", "BODY"),
                NodeAction.drop(5, "T-1-drop", "PV5-261119-0001", "BODY")), a);
    }

    @Test
    void bodyTransferWithoutABodyNumberFallsBackToTheTaskId() {
        List<NodeAction> a = OrderActions.forTask(TaskType.BODY_TRANSFER, "T-1", null, 4, 1);
        assertEquals("T-1", a.get(0).loadId());
        assertEquals("T-1", a.get(1).loadId());
    }

    @Test
    void kitSupplyUsesKitAndTheTaskIdAsTheLoadId() {
        List<NodeAction> a = OrderActions.forTask(TaskType.KIT_SUPPLY, "K-7", null, 5, 0);
        assertEquals(List.of(
                NodeAction.pick(0, "K-7-pick", "K-7", "KIT"),
                NodeAction.drop(4, "K-7-drop", "K-7", "KIT")), a);
    }

    @Test
    void anOutOfRangePickupIndexIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> OrderActions.forTask(TaskType.BODY_TRANSFER, "T", "V", 3, 3));
        assertThrows(IllegalArgumentException.class, () -> OrderActions.forTask(TaskType.BODY_TRANSFER, "T", "V", 3, -1));
        assertThrows(IllegalArgumentException.class, () -> OrderActions.forTask(TaskType.BODY_TRANSFER, "T", "V", 0, 0));
        assertThrows(IllegalArgumentException.class, () -> OrderActions.forTask(null, "T", "V", 3, 1));
        assertThrows(IllegalArgumentException.class, () -> OrderActions.forTask(TaskType.BODY_TRANSFER, " ", "V", 3, 1));
    }
}
