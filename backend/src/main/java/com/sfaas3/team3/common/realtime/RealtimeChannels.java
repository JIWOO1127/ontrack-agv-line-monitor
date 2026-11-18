package com.sfaas3.team3.common.realtime;

/** WebSocket(STOMP) 구독 채널 이름 (interface.md §4, docs/api/tracking.md) */
public final class RealtimeChannels {

    public static final String EQUIPMENTS = "/topic/equipments";
    public static final String ZONES = "/topic/zones";
    public static final String VEHICLES = "/topic/vehicles";
    public static final String AGVS = "/topic/agvs";
    /** 셀 키트 재고 항목 하나 (T3-64) */
    public static final String KIT_STOCKS = "/topic/kit-stocks";
    /** FMS 작업 때 붙인다. 아직 보내지 않음 */
    public static final String TASKS = "/topic/tasks";
    /** M9 정지 권고 때 붙인다. 아직 보내지 않음 */
    public static final String ALERTS = "/topic/alerts";
    /** 기준정보 새 버전 적용 {version, applied_at}. 화면은 받으면 다시 조회한다 (T3-24) */
    public static final String MASTER_DATA = "/topic/master-data";

    /** 화면이 구독할 수 있는 채널의 앞부분. 단순 브로커가 이 아래를 맡는다 */
    public static final String PREFIX = "/topic/";

    private RealtimeChannels() {
    }
}
