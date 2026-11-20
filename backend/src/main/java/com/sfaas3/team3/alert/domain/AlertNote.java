package com.sfaas3.team3.alert.domain;

/**
 * 원인 후보 또는 조치 제안 한 줄. 화면은 code로 아이콘·색을 고르고 message를 그대로 보인다.
 *
 * @param code 원인: CELL_FAULT, CELL_FULL, BODY_AGV_SHORTAGE, KIT_SHORTAGE, 기본 경보는 그 종류 / 조치: PRIORITIZE_IDLE_AGV, USE_S4.
 *             AGV 통신 끊김의 원인·조치 코드는 AgvCommLostNotes (T3-61).
 *             AGV 진행 없음(T3-75): 원인 AGV_STALLED / 조치 FIELD_CHECK(T3-61과 같음), OBSTACLE_CHECK, CALL_FMS
 */
public record AlertNote(String code, String message) {

    public static final String CELL_FAULT = "CELL_FAULT";
    public static final String CELL_FULL = "CELL_FULL";
    public static final String BODY_AGV_SHORTAGE = "BODY_AGV_SHORTAGE";
    public static final String PRIORITIZE_IDLE_AGV = "PRIORITIZE_IDLE_AGV";
    public static final String USE_S4 = "USE_S4";
    /** AGV 진행 없음, 경로 중간 정지: 주변 장애물 확인 (T3-75) */
    public static final String OBSTACLE_CHECK = "OBSTACLE_CHECK";
    /** AGV 진행 없음, 작업 상태 불일치: FMS 담당 호출 (T3-75) */
    public static final String CALL_FMS = "CALL_FMS";
}
