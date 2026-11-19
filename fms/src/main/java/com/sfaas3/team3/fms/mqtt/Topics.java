package com.sfaas3.team3.fms.mqtt;

/**
 * interface.md §2 의 토픽 중 FMS 가 구독·발행하는 것.
 */
public final class Topics {
    private Topics() {}

    // 들어오는 것
    public static final String PLAN_RELEASED = "ontrack/v1/plan/released";
    public static final String VEHICLE_EVENT = "ontrack/v1/vehicle/event";           
    public static final String EQUIP_STATUS_FILTER = "ontrack/v1/equip/+/status";    
    public static final String EQUIP_EVENT_FILTER = "ontrack/v1/equip/+/event";
    public static final String LINE_BF_STATUS = "ontrack/v1/line/BF/status";         
    public static final String AGV_STATE_FILTER = "uagv/v2/ontrack/+/state";
    public static final String AGV_CONNECTION_FILTER = "uagv/v2/ontrack/+/connection";
    /** 수동 재배정 요청(interface.md §3.10, 제안). */
    public static final String REASSIGN_REQUEST = "ontrack/v1/fms/reassign-request";

    // 나가는 것
    public static final String FMS_TASK = "ontrack/v1/fms/task";
    public static final String FMS_ASSIGNMENT = "ontrack/v1/fms/assignment";
    /** 수동 재배정 거절 결과(성공은 FMS_ASSIGNMENT 로 알린다). */
    public static final String FMS_REASSIGN_RESULT = "ontrack/v1/fms/reassign-result";

    public static String equipStatus(String equipId) {
        return "ontrack/v1/equip/" + equipId + "/status";
    }

    public static String equipEvent(String equipId) {
        return "ontrack/v1/equip/" + equipId + "/event";
    }

    public static String lineStatus(String zoneId) {
        return "ontrack/v1/line/" + zoneId + "/status";
    }

    public static String agvOrder(String agvId) {
        return "uagv/v2/ontrack/" + agvId + "/order";
    }

    public static String agvInstantActions(String agvId) {
        return "uagv/v2/ontrack/" + agvId + "/instantActions";
    }

    public static String agvState(String agvId) {
        return "uagv/v2/ontrack/" + agvId + "/state";
    }

    public static String agvConnection(String agvId) {
        return "uagv/v2/ontrack/" + agvId + "/connection";
    }

    /** `uagv/v2/ontrack/{agv_id}/…` 에서 agv_id. 형식이 다르면 null. */
    public static String agvIdOf(String topic) {
        String[] p = topic.split("/");
        return p.length == 5 && p[0].equals("uagv") && p[2].equals("ontrack") ? p[3] : null;
    }
}
