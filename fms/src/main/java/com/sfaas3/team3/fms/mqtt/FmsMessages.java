package com.sfaas3.team3.fms.mqtt;

import com.sfaas3.team3.fms.common.JsonSupport;
import tools.jackson.databind.node.ObjectNode;
import com.sfaas3.team3.fms.dispatch.domain.Dispatcher.Assignment;
import com.sfaas3.team3.fms.dispatch.domain.RemainingTime;
import com.sfaas3.team3.fms.masterdata.domain.MasterData;
import com.sfaas3.team3.fms.masterdata.domain.MasterData.Station;
import com.sfaas3.team3.fms.task.domain.Task;
import com.sfaas3.team3.fms.task.domain.TaskType;
import java.time.Clock;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.UUID;
import java.util.function.Function;

/**
 * FMS 가 OnTrack 으로 내보내는 `fms/task`, `fms/assignment`.
 *
 * <p>interface.md §3.7·§3.8 의 필드(`msg_id`, `type`, `body_no`, `from_station`, `to_station`, …)를 모두 담는다.
 * 계약 밖 필드(`unit`, `leg`, `source`, `destination`, …)는 필드 추가라 v1 에서 허용되어 그대로 둔다.
 * `eta_s` 는 남은 작업 시간(빈 차로 출발지까지 ÷ 무적재 속도 + 출발지에서 도착지까지 ÷ 적재 속도, 올림)이고
 * 배정 때 처음 계산한 뒤 AGV 가 노드를 지날 때마다 다시 계산한다(RemainingTime). `prev_agv_id` 는 재배정 추적이 없어 null.
 */
public final class FmsMessages {
    /** 계약 §1: OnTrack 으로 보내는 시각은 `+09:00`. (VDA order 의 timestamp 는 UTC 를 유지한다.) */
    private static final DateTimeFormatter TS_KST =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSxxx").withZone(ZoneId.of("Asia/Seoul"));

    private final Clock clock;
    private final Function<String, String> stationIdOf;
    private final double emptyMps;
    private final double loadedMps;

    /**
     * @param stationIdOf 도메인의 구역 ID(`BF`, `S2`)를 기준정보 스테이션 ID(`ST-BF-OUT`)로. 모르면 그대로
     */
    public FmsMessages(Clock clock, Function<String, String> stationIdOf, double emptyMps, double loadedMps) {
        this.clock = clock;
        this.stationIdOf = stationIdOf;
        this.emptyMps = emptyMps;
        this.loadedMps = loadedMps;
    }

    public Clock clock() {
        return clock;
    }

    public FmsMessages(Clock clock) {
        this(clock, Function.identity(), 1.2, 1.0);
    }

    /** 기준정보의 스테이션 ID·속도를 쓰는 메시지 만들기. */
    public static FmsMessages from(Clock clock, MasterData md) {
        return new FmsMessages(clock, key -> {
            Station s = md.stations().get(key);
            return s == null ? key : s.stationId();
        }, md.settings().emptySpeedMps(), md.settings().loadedSpeedMps());
    }

    /** 배정 때의 남은 작업 시간(초, 올림). */
    public int etaSeconds(Assignment a) {
        return remaining(a).atAssignment();
    }

    /** 이 배정의 경로로 진행하면서 남은 시간을 다시 계산하는 도구. */
    public RemainingTime remaining(Assignment a) {
        return new RemainingTime(a, emptyMps, loadedMps);
    }

    private String station(String key) {
        return key == null ? null : stationIdOf.apply(key);
    }

    public String task(Task t) {
        return task(t, null);
    }

    /** @param etaS 남은 작업 시간(초). 모르면 null */
    public String task(Task t, Integer etaS) {
        return task(t, etaS, null);
    }

    /** @param pickupEtaS 싣고 TO_DROPOFF 로 바뀔 때까지 남은 초. 모르면 null(0 이어도 픽업 완료가 아니다) */
    public String task(Task t, Integer etaS, Integer pickupEtaS) {
        ObjectNode o = JsonSupport.newObject();
        o.put("msg_id", UUID.randomUUID().toString());
        o.put("ts", TS_KST.format(clock.instant()));
        o.put("task_id", t.taskId());
        o.put("type", t.type().name());
        o.put("body_no", t.vehicleNo());
        o.put("from_station", station(t.source()));
        o.put("to_station", station(t.destination()));
        boolean kit = t.type() == TaskType.KIT_SUPPLY;
        o.put("plan_id", t.planId());
        if (kit) { // 키트 공급은 계획·구간이 없다. 백엔드는 0 을 거부하므로 null 로 보낸다
            o.putNull("plan_seq");
            o.putNull("unit");
            o.putNull("leg");
            o.put("kit_code", t.kitCode());
            o.put("qty", t.qty());
        } else {
            o.put("plan_seq", t.planSeq());
            o.put("unit", t.unit());
            o.put("leg", t.leg());
        }
        o.put("spec", t.spec());
        o.put("vehicle_no", t.vehicleNo());
        o.put("status", t.status().name());
        o.put("ready", t.ready());
        o.put("source", t.source());
        o.put("destination", t.destination());
        o.put("agv_id", t.agvId());
        o.put("priority", t.priority());
        o.put("planned_start", t.plannedStart() == null ? null : t.plannedStart().toString());
        o.put("block_cause", t.blockCause());
        if (etaS == null) {
            o.putNull("eta_s");
        } else {
            o.put("eta_s", etaS.intValue());
        }
        if (pickupEtaS == null) {
            o.putNull("pickup_eta_s");
        } else {
            o.put("pickup_eta_s", pickupEtaS.intValue());
        }
        o.put("revision", t.revision());
        return o.toString();
    }

    public String assignment(Assignment a) {
        ObjectNode o = JsonSupport.newObject();
        o.put("msg_id", UUID.randomUUID().toString());
        o.put("ts", TS_KST.format(clock.instant()));
        o.put("task_id", a.task().taskId());
        o.put("agv_id", a.agvId());
        String prev = a.reason().name().equals("REASSIGN_AGV_LOST") || a.reason().name().equals("MANUAL")
                || a.reason().name().equals("REASSIGN_AGV_STALLED") ? a.task().prevAgvId() : null;
        o.put("prev_agv_id", prev);
        o.put("reason", a.reason().name());
        o.put("detail", a.reason().name().equals("NEAREST")
                ? "가장 가까운 쉬는 AGV (" + a.pickupDistanceM() + " m)"
                : a.reason().name().equals("REASSIGN_CELL_FAULT") ? "목적 셀 고장으로 도착지를 " + a.cellId() + " 로 변경"
                : a.reason().name().equals("REASSIGN_AGV_STALLED")
                        ? prev + " 진행 없음(빈 채로 정지), 취소 확인 뒤 다른 AGV 로 재배정"
                : a.reason().name().equals("MANUAL") ? "관제 요원 수동 재배정" + (prev == null ? "" : " (" + prev + " → " + a.agvId() + ")")
                : prev != null ? prev + " 통신 끊김, 마지막 state 기준 재배정 대기 뒤 다른 AGV 로 재배정" : null);
        o.put("pickup_distance_m", a.pickupDistanceM());
        o.put("cell", a.cellId());
        var path = o.putArray("node_path");
        a.nodePath().forEach(path::add);
        return o.toString();
    }

    /** 수동 재배정 거절(`fms/reassign-result`, §3.10). 성공은 {@link #assignment} 로 알린다. */
    public String reassignRejected(String requestMsgId, String taskId, String rejectCode, String detail) {
        ObjectNode o = JsonSupport.newObject();
        o.put("msg_id", UUID.randomUUID().toString());
        o.put("ts", TS_KST.format(clock.instant()));
        o.put("request_msg_id", requestMsgId);
        o.put("task_id", taskId);
        o.put("result", "REJECTED");
        o.put("reject_code", rejectCode);
        o.put("detail", detail);
        return o.toString();
    }
}
