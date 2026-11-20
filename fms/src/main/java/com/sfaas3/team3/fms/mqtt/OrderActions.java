package com.sfaas3.team3.fms.mqtt;

import com.sfaas3.team3.fms.mqtt.VdaOrderBuilder.NodeAction;
import com.sfaas3.team3.fms.task.domain.TaskType;
import java.util.List;

/**
 * task 한 건의 HARD pick/drop 액션(T3-42). 점유를 켠 order 에서만 쓴다 — base/horizon order 는 시뮬레이터가
 * 명시적 취급으로 다루므로 액션이 없으면 AGV 가 싣고 내리지 않는다(docs/design/agv-order-execution.md).
 *
 * <p>차체 운반은 BODY·loadId=차체 번호(없으면 task_id), 키트 공급은 KIT·loadId=task_id(FMS KIT 작업의 body_no 는 null,
 * docs/design/agv-kit-load.md). actionId 는 `{task_id}-pick`·`{task_id}-drop` — 같은 order 의 갱신에서도 바뀌지 않아
 * 시뮬레이터가 같은 액션을 두 번 하지 않는다.
 */
public final class OrderActions {
    private OrderActions() {}

    /**
     * @param pickupIndex 경로에서 싣는 노드의 위치. 0 이면 첫 노드에 액션이 붙는다(시뮬레이터가 첫 노드의 액션을
     *                    어떻게 다루는지는 결합 시험으로 확인해야 한다)
     */
    public static List<NodeAction> forTask(TaskType type, String taskId, String vehicleNo, int pathSize, int pickupIndex) {
        if (type == null || taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("type·taskId 가 필요하다");
        }
        if (pathSize < 1 || pickupIndex < 0 || pickupIndex >= pathSize) {
            throw new IllegalArgumentException("싣는 노드가 경로 밖이다: " + pickupIndex + " / " + pathSize);
        }
        boolean kit = type == TaskType.KIT_SUPPLY;
        String loadType = kit ? "KIT" : "BODY";
        String loadId = kit || vehicleNo == null || vehicleNo.isBlank() ? taskId : vehicleNo;
        return List.of(
                NodeAction.pick(pickupIndex, taskId + "-pick", loadId, loadType),
                NodeAction.drop(pathSize - 1, taskId + "-drop", loadId, loadType));
    }

    /**
     * 취소 뒤 같은 orderId 로 이어 보내는 order 의 액션. 옛 `{task_id}-pick|drop` 은 취소로 FAILED 가 되어 시뮬레이터 이력에 남아
     * 있으므로(같은 actionId 를 다른 위치에 다시 쓸 수 없다) `-u{orderUpdateId}` 를 붙인 새 id 를 쓴다. 이미 실었으면(pickupIndex < 0)
     * 하역만 담는다.
     *
     * @param pickupIndex 경로에서 싣는 노드의 위치, 이미 싣고 있으면 -1
     */
    public static List<NodeAction> forResume(TaskType type, String taskId, String vehicleNo, int pathSize, int pickupIndex,
            long orderUpdateId) {
        if (type == null || taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("type·taskId 가 필요하다");
        }
        if (pathSize < 1 || pickupIndex >= pathSize) {
            throw new IllegalArgumentException("싣는 노드가 경로 밖이다: " + pickupIndex + " / " + pathSize);
        }
        boolean kit = type == TaskType.KIT_SUPPLY;
        String loadType = kit ? "KIT" : "BODY";
        String loadId = kit || vehicleNo == null || vehicleNo.isBlank() ? taskId : vehicleNo;
        NodeAction drop = NodeAction.drop(pathSize - 1, taskId + "-drop-u" + orderUpdateId, loadId, loadType);
        return pickupIndex < 0 ? List.of(drop)
                : List.of(NodeAction.pick(pickupIndex, taskId + "-pick-u" + orderUpdateId, loadId, loadType), drop);
    }
}
