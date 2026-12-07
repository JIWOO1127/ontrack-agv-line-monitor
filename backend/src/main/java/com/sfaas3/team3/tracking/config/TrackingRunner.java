package com.sfaas3.team3.tracking.config;

import com.sfaas3.team3.tracking.mqtt.MessageSubscriber;
import com.sfaas3.team3.tracking.service.HandleResult;
import com.sfaas3.team3.tracking.service.IngestStats;
import com.sfaas3.team3.tracking.service.ResyncRequestService;
import com.sfaas3.team3.tracking.service.TrackingService;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * M8을 켜고 끈다. 앱이 뜨면: ① DB로 복구 → ② 구독 시작 → ③ 1초마다 통신 끊김 판정.
 * 복구를 구독보다 먼저 해야, 지속 세션으로 다시 온 메시지를 복구한 중복 기억으로 걸러 낼 수 있다 (decision D-043).
 *
 * <p>T3-73 재동기화: 구독이 <b>끝났다는 알림을 받은 뒤</b> FMS 에 resync-request 를 보낸다. 끊겼다가 다시 붙어 구독이 끝날 때도
 * 다시 보낸다. 구독 전에 보내면 FMS 가 다시 보낸 메시지가 아직 구독하지 않은 세션으로 가서 버려진다(11/20 측정).
 * since 는 구독 전(켜질 때)·연결이 끊긴 때 정해 둔다(ResyncRequestService 설명).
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

    /**
     * 현재값 토픽: 바뀔 때 + 1초마다 다시 온다(계약 2장 주기). QoS 0 으로 구독해 서버가 꺼진 동안 브로커가 쌓지 않게 한다(T3-106).
     * 사건 토픽(event, vehicle/event, fms/*)은 한 번만 오므로 여기에 넣지 않는다.
     */
    public static final Set<String> SNAPSHOT_TOPICS = Set.of(
            "ontrack/v1/equip/+/status",
            "ontrack/v1/equip/+/data",
            "ontrack/v1/line/+/status",
            "uagv/v2/ontrack/+/state");

    private final TrackingService service;
    private final MessageSubscriber subscriber;
    private final ResyncRequestService resync; // T3-73. null 이면 보내지 않는다
    private final Duration resyncRetryEvery;
    private final int resyncMaxAttempts;
    private ScheduledExecutorService commLostTimer;
    private final IngestStats stats;
    private final Duration statsLogInterval;
    /**
     * 요약 로그 전용 스레드. commLostTimer 와 같이 쓰지 않는다: 그 작업은 synchronized 서비스 메서드를 불러서
     * handle 이 잠금을 오래 잡으면 요약도 밀린다(계획 #1 PR4 공통 원칙). 주기가 0 이면 만들지 않는다
     */
    private ScheduledExecutorService statsTimer;
    private volatile boolean running;
    /** 다음 구독 완료 때 보낼 요청(since 를 미리 정해 둔 것). 켜질 때·연결이 끊긴 때 만든다 */
    private volatile ResyncRequestService.Request nextResync;
    private Round resyncRound; // 지금 다시 시도 중인 요청. this 로 잠그고 바꾼다

    public TrackingRunner(TrackingService service, MessageSubscriber subscriber) {
        this(service, subscriber, null, Duration.ofSeconds(2), 30);
    }

    /**
     * @param resync            구독이 끝날 때마다 FMS 에 보낼 재동기화 요청(T3-73)
     * @param resyncRetryEvery  발행 클라이언트가 아직 안 붙었으면 다시 시도하는 간격
     * @param resyncMaxAttempts 요청 하나의 최대 시도 수. 넘으면 포기하고 경고만 남긴다
     */
    public TrackingRunner(TrackingService service, MessageSubscriber subscriber, ResyncRequestService resync,
                          Duration resyncRetryEvery, int resyncMaxAttempts) {
        // 요약 로그 없이(0). 개수는 그대로 센다 (#5)
        this(service, subscriber, resync, resyncRetryEvery, resyncMaxAttempts,
                new IngestStats(service::rejectedCount, service.stateLatency()), Duration.ZERO);
    }

    /**
     * @param stats            받은 메시지의 처리 결과 개수 (#5 PR4-a)
     * @param statsLogInterval 요약 로그 주기. 0 이면 요약 로그를 끈다. 음수면 시작하지 않는다
     */
    public TrackingRunner(TrackingService service, MessageSubscriber subscriber, ResyncRequestService resync,
                          Duration resyncRetryEvery, int resyncMaxAttempts,
                          IngestStats stats, Duration statsLogInterval) {
        if (statsLogInterval.isNegative()) { // 설정 실수를 켜질 때 바로 알린다(빈 생성 실패 → 앱 시작 실패)
            throw new IllegalArgumentException(
                    "ontrack.tracking.stats-log-interval 은 0 이상이어야 한다: " + statsLogInterval);
        }
        this.service = service;
        this.subscriber = subscriber;
        this.resync = resync;
        this.resyncRetryEvery = resyncRetryEvery;
        this.resyncMaxAttempts = resyncMaxAttempts;
        this.stats = stats;
        this.statsLogInterval = statsLogInterval;
    }

    @Override
    public void start() {
        service.restore();
        if (resync != null) {
            nextResync = prepareResync(); // since = 복구한 DB 의 마지막 ts. 구독 뒤 실시간 메시지가 저장되기 전에 정한다
        }
        // 타이머를 구독보다 먼저 만든다: 구독이 곧바로 끝나는 구현은 subscribe 안에서 subscribed() 를 부른다
        commLostTimer = Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "tracking-comm-lost"));
        commLostTimer.scheduleAtFixedRate(this::checkCommLost, 1, 1, TimeUnit.SECONDS);
        if (!statsLogInterval.isZero()) {
            statsTimer = Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "tracking-ingest-stats"));
            long periodMs = statsLogInterval.toMillis();
            statsTimer.scheduleAtFixedRate(this::logStats, periodMs, periodMs, TimeUnit.MILLISECONDS);
        }
        subscriber.subscribe(TOPICS, this::onMessage, new MessageSubscriber.SubscriptionListener() {
            @Override
            public void subscribed(boolean reconnect) {
                onSubscribed(reconnect);
            }

            @Override
            public void connectionLost() {
                if (resync != null) {
                    nextResync = prepareResync(); // since = 끊긴 때의 마지막 ts
                }
            }
        });
        running = true;
    }

    /** 구독이 끝났다(처음·다시 붙은 뒤): 준비해 둔 요청을 보내기 시작한다. */
    private void onSubscribed(boolean reconnect) {
        if (resync == null) {
            return;
        }
        ResyncRequestService.Request request = nextResync;
        nextResync = null;
        if (request == null) { // 끊김 알림 없이 다시 붙은 경우 등: 지금 값으로 만든다
            request = prepareResync();
        }
        if (request == null) {
            return; // DB 를 읽지 못했다(로그 남김). 다음 구독 완료 때 다시 해 본다
        }
        log.info("구독 완료(reconnect={}): resync-request 를 보낸다 msg_id={}", reconnect, request.msgId());
        startRound(request);
    }

    /** 요청 하나를 보낼 때까지(또는 최대 횟수까지) 같은 msg_id 로 다시 시도한다. 앞 요청이 남아 있으면 그만둔다. */
    private synchronized void startRound(ResyncRequestService.Request request) {
        if (resyncRound != null) {
            resyncRound.stop();
        }
        Round round = new Round(request);
        round.future = commLostTimer.scheduleWithFixedDelay(round, 0, resyncRetryEvery.toMillis(),
                TimeUnit.MILLISECONDS);
        if (round.done) { // 첫 시도가 future 를 넣기 전에 끝났으면 여기서 멈춘다
            round.future.cancel(false);
        }
        resyncRound = round;
    }

    /** 요청 하나의 다시 시도. run() 은 타이머 스레드 한 개에서만 돈다. */
    private final class Round implements Runnable {
        private final ResyncRequestService.Request request;
        private volatile ScheduledFuture<?> future;
        private volatile boolean done;
        private int attempts;

        Round(ResyncRequestService.Request request) {
            this.request = request;
        }

        @Override
        public void run() {
            if (done) {
                return;
            }
            try {
                attempts++;
                if (resync.send(request)) {
                    stop();
                } else if (attempts >= resyncMaxAttempts) {
                    stop();
                    log.warn("resync-request 를 {}번 시도했지만 보내지 못했다(FMS 보관분을 받지 못함) msg_id={}",
                            attempts, request.msgId());
                }
            } catch (RuntimeException e) { // 예외가 나가면 이후 실행이 멈춘다
                log.error("resync-request 실패", e);
            }
        }

        void stop() {
            done = true;
            ScheduledFuture<?> f = future;
            if (f != null) {
                f.cancel(false);
            }
        }
    }

    private ResyncRequestService.Request prepareResync() {
        try {
            return resync.prepare();
        } catch (RuntimeException e) { // DB 를 못 읽어도 구독은 계속한다
            log.error("resync-request 준비 실패(마지막 fms_task.ts 를 읽지 못함)", e);
            return null;
        }
    }

    /** 받은 메시지 → TrackingService(파싱 → 검사 → 반영 → 저장). 저장이 실패해도 다음 메시지는 받는다 */
    private void onMessage(String topic, String payload) {
        IngestStats.Kind kind = IngestStats.kindOf(topic);
        stats.received(kind);
        try {
            HandleResult result = service.handle(topic, payload); // 프록시가 커밋까지 끝내고 돌아온다
            stats.handled(kind, result);
        } catch (RuntimeException e) {
            stats.failed(kind, e);
            // 예외가 프록시 밖으로 나와 키를 모르므로, 실패 때만 payload 를 다시 읽어 키를 얻는다
            log.error("메시지 저장 실패 topic={} msg_key={}", topic, service.msgKeyOf(topic, payload), e);
        }
    }

    /** 요약 로그 한 줄 (#5). 예외가 나가면 scheduleAtFixedRate 가 다음 요약을 멈춘다 */
    private void logStats() {
        try {
            log.info(stats.summaryLine(statsLogInterval));
        } catch (RuntimeException e) {
            log.error("요약 로그 실패", e);
        }
    }

    /** 요약 로그가 켜졌는지(테스트용) */
    boolean statsLogScheduled() {
        return statsTimer != null;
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
        if (statsTimer != null) {
            statsTimer.shutdownNow();
        }
        subscriber.close();
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
