package com.sfaas3.team3.fms.mqtt;

import static com.sfaas3.team3.fms.TestWorld.item;
import static com.sfaas3.team3.fms.TestWorld.plan;
import static org.junit.jupiter.api.Assertions.*;

import com.sfaas3.team3.fms.TestWorld;
import com.sfaas3.team3.fms.task.domain.AgvProgress;
import com.sfaas3.team3.fms.task.domain.TaskStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** PR #108 리뷰(승재) 재현 시험: 건너뛴 단계도 외부에 순서대로 발행하고, 경로 정보가 없으면 픽업 통과 근거로 쓰지 않는다. */
class ReviewProgressEvidenceTest {
    TestWorld w;
    static final String TASK = "P-1-1-L1";

    @BeforeEach
    void setup() {
        w = new TestWorld();
        w.board.applyPlan(plan("P", 1, item(1, "CARGO", 1, 0)));
        w.board.registerBody("P", 1, "V1");
        w.board.onStep("V1", "BF", "ARRIVE", null);
        w.board.assign(TASK, "AGV-B01", "S1");
        w.board.drainChanged();
    }

    @Test
    void correctionMustPublishPickupBeforeUnloadingForProduction() throws Exception {
        var bus = new InMemoryMessageBus();
        var h = new FmsMqttHandler(bus, w.board, w.fleet, w.dispatcher, VdaOrderBuilder.defaults(w.clock),
                new FmsMessages(w.clock), w.cells());
        h.start();
        bus.publish(Topics.agvState("AGV-B01"), "{\"orderId\":\"" + TASK + "\",\"lastNodeId\":\"N_S1\",\"driving\":false,"
                + "\"loads\":[{\"loadId\":\"V1\"}],\"nodeStates\":[{\"nodeId\":\"N_S1\"}],\"edgeStates\":[],"
                + "\"actionStates\":[],\"errors\":[],\"batteryState\":{\"batteryCharge\":80}}");
        assertEquals(TaskStatus.UNLOADING, w.board.task(TASK).orElseThrow().status());
        var json = JsonMapper.builder().build();
        var statuses = new java.util.ArrayList<String>();
        for (String p : bus.publishedTo(Topics.FMS_TASK)) {
            var n = json.readTree(p);
            if (TASK.equals(n.path("task_id").asString())) {
                statuses.add(n.path("status").asString());
            }
        }
        assertEquals(java.util.List.of("TO_PICKUP", "LOADING", "TO_DROPOFF", "UNLOADING"), statuses,
                "건너뛴 단계도 순서대로 발행한다");
    }

    @Test
    void missingNodeStatesMustNotProvePickupPassed() {
        var report = VdaParser.parseState("AGV-B01", "{\"orderId\":\"" + TASK + "\",\"lastNodeId\":\"P1\",\"driving\":false,"
                + "\"loads\":[{\"loadId\":\"V1\"}],\"edgeStates\":[{}],\"actionStates\":[],\"errors\":[]}");
        w.board.onAgvProgress(new AgvProgress(report.agvId(), report.orderId(), report.lastNodeId(), report.driving(),
                report.orderFinished(), report.loadIds(), report.pendingNodes()));
        assertEquals(TaskStatus.TO_PICKUP, w.board.task(TASK).orElseThrow().status(),
                "경로를 모르는 것은 출발지를 지났다는 근거가 아니다");
    }

    @Test
    void wrongTypeNodeStatesIsAlsoUnknownButARealEmptyRouteIsKnown() {
        assertNull(VdaParser.parseState("A", "{\"orderId\":\"x\",\"nodeStates\":\"oops\"}").pendingNodes());
        assertNotNull(VdaParser.parseState("A", "{\"orderId\":\"x\",\"nodeStates\":[]}").pendingNodes());
    }
}
