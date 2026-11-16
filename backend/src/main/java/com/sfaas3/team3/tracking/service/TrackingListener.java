package com.sfaas3.team3.tracking.service;

/**
 * M8 상태 변화를 바깥(4단계 WebSocket, M9 경보)으로 내보내는 통로.
 * 실시간으로 받은 메시지와 통신 끊김 판정에서만 불린다. 재시작 복구(restore)에서는 불리지 않는다 (decision D-044).
 */
@FunctionalInterface
public interface TrackingListener {

    void onChange(TrackingChange change);
}
