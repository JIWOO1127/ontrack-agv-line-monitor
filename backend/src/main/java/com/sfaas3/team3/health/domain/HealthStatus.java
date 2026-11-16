package com.sfaas3.team3.health.domain;

import java.time.OffsetDateTime;

/**
 * 상태 확인 결과 (Service → Controller). Spring·HTTP·DB 프레임워크에 의존하지 않는다.
 * dbTime은 DB가 DOWN이면 null.
 */
public record HealthStatus(State application, State database, OffsetDateTime dbTime) {

    public enum State {
        UP,
        DOWN
    }

    public static HealthStatus dbUp(OffsetDateTime dbTime) {
        return new HealthStatus(State.UP, State.UP, dbTime);
    }

    /** 앱은 떠 있지만 DB에 닿지 못한 상태. */
    public static HealthStatus dbDown() {
        return new HealthStatus(State.UP, State.DOWN, null);
    }

    public boolean isDbUp() {
        return database == State.UP;
    }
}
