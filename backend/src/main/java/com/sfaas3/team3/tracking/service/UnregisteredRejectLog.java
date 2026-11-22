package com.sfaas3.team3.tracking.service;

import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;

/**
 * 기준정보 미등록 동안 모르는 ID(UNKNOWN_ID) 거부 로그를 요약한다 (T3-VVV).
 * 미등록이면 모든 메시지가 거부되므로, 메시지마다 WARN을 남기면 초당 수십 줄이 쌓인다.
 * 처음 한 줄 + {@link #EVERY}마다 요약 한 줄만 남기고, 등록되면 남은 건수를 한 줄 남긴다.
 *
 * <p>스레드 안전하지 않다. TrackingService의 synchronized 메서드(handle, reloadMasterData) 안에서만 부른다.
 */
final class UnregisteredRejectLog {

    static final Duration EVERY = Duration.ofSeconds(60);

    private final Logger log;
    private boolean started;
    private Instant windowStart;
    private long count;
    private String lastTopic;

    UnregisteredRejectLog(Logger log) {
        this.log = log;
    }

    /** 미등록 동안 모르는 ID 거부 한 건 */
    void rejected(String topic, Instant now) {
        if (!started) {
            started = true;
            windowStart = now;
            log.warn("기준정보 미등록: 모르는 ID 메시지를 거부한다. 메시지마다 남기지 않고 {}초마다 요약한다 (첫 topic={})",
                    EVERY.toSeconds(), topic);
        }
        count++;
        lastTopic = topic;
        if (!now.isBefore(windowStart.plus(EVERY))) {
            log.warn("기준정보 미등록: 최근 {}초 모르는 ID 거부 {}건 (마지막 topic={})",
                    Duration.between(windowStart, now).toSeconds(), count, lastTopic);
            windowStart = now;
            count = 0;
        }
    }

    /** 기준정보가 등록됐다. 아직 요약하지 않은 건수를 남기고 처음 상태로 돌아간다 */
    void registered() {
        if (count > 0) {
            log.info("기준정보 등록: 미등록 동안 요약하지 않은 모르는 ID 거부 {}건 (마지막 topic={})", count, lastTopic);
        }
        started = false;
        count = 0;
        lastTopic = null;
    }
}
