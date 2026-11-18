package com.sfaas3.team3.tracking.config;

import com.sfaas3.team3.tracking.mqtt.MessageSubscriber;
import com.sfaas3.team3.tracking.service.TrackingService;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * M8을 켜고 끈다. 앱이 뜨면: ① DB로 복구 → ② 구독 시작 → ③ 1초마다 통신 끊김 판정.
 * 복구를 구독보다 먼저 해야, 지속 세션으로 다시 온 메시지를 복구한 중복 기억으로 걸러 낼 수 있다 (decision D-043).
 */
public class TrackingRunner implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(TrackingRunner.class);

    /** M8이 받는 토픽 6종 (인터페이스 계약 2장, decision D-003). FMS 2종은 T3-26 */
    public static final List<String> TOPICS = List.of(
            "ontrack/v1/equip/+/status",
            "ontrack/v1/equip/+/event", // T3-47
            "ontrack/v1/equip/+/data",  // T3-47
            "ontrack/v1/line/+/status",
            "ontrack/v1/vehicle/event",
            "uagv/v2/ontrack/+/state",
            "ontrack/v1/fms/task",
            "ontrack/v1/fms/assignment");

    private final TrackingService service;
    private final MessageSubscriber subscriber;
    private ScheduledExecutorService commLostTimer;
    private volatile boolean running;

    public TrackingRunner(TrackingService service, MessageSubscriber subscriber) {
        this.service = service;
        this.subscriber = subscriber;
    }

    @Override
    public void start() {
        service.restore();
        subscriber.subscribe(TOPICS, this::onMessage);
        commLostTimer = Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "tracking-comm-lost"));
        commLostTimer.scheduleAtFixedRate(this::checkCommLost, 1, 1, TimeUnit.SECONDS);
        running = true;
    }

    /** 받은 메시지 → TrackingService(파싱 → 검사 → 반영 → 저장). 저장이 실패해도 다음 메시지는 받는다 */
    private void onMessage(String topic, String payload) {
        try {
            service.handle(topic, payload);
        } catch (RuntimeException e) {
            log.error("메시지 저장 실패 topic={}", topic, e);
        }
    }

    /** 1초마다: 통신 끊김 판정, 끝난 task 정리 (T3-26) */
    private void checkCommLost() {
        try {
            service.checkCommLost();
            service.evictFinishedTasks();
        } catch (RuntimeException e) { // 예외가 나가면 scheduleAtFixedRate가 다음 판정을 멈춘다
            log.error("통신 끊김 판정 실패", e);
        }
    }

    @Override
    public void stop() {
        running = false;
        if (commLostTimer != null) {
            commLostTimer.shutdownNow();
        }
        subscriber.close();
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
