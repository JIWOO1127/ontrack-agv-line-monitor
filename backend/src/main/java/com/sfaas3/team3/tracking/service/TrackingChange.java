package com.sfaas3.team3.tracking.service;

/**
 * M8 상태가 바뀌었다는 알림. 무엇이 바뀌었는지만 담고, 값은 받는 쪽이 TrackingService에서 읽는다.
 *
 * @param id 설비 ID, 구역 ID, AGV ID, 차체 번호, FMS task ID
 */
public record TrackingChange(Kind kind, String id) {

    public enum Kind { EQUIPMENT, LINE, AGV, VEHICLE, TASK }
}
