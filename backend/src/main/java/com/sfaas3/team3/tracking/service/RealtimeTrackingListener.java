package com.sfaas3.team3.tracking.service;

import com.sfaas3.team3.common.realtime.RealtimeChannels;
import com.sfaas3.team3.common.realtime.RealtimePublisher;
import com.sfaas3.team3.tracking.dto.AgvResponse;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * M8 상태 변화 → 화면 실시간 전송 (decision D-050). D-044의 알림 통로(TrackingListener) 하나로만 내보낸다.
 * TrackingService는 실시간 메시지와 통신 끊김 판정에서만 이 리스너를 부르고, 복구(restore)에서는 부르지 않는다.
 *
 * - 설비·구역·차량·FMS task·키트 재고: 알림마다 바로 보낸다. 내용은 REST 상세와 같은 DTO(TrackingQueryService).
 * - AGV: AGV마다 초당 2번까지(LatestValueThrottle). 0.1초 타이머가 맡아 둔 마지막 값을 내보낸다 (D-051).
 */
public class RealtimeTrackingListener implements TrackingListener, SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(RealtimeTrackingListener.class);
    /** AGV마다 보내는 최소 간격 = 초당 2번 (계약 §4) */
    static final Duration AGV_MIN_INTERVAL = Duration.ofMillis(500);
    /** 맡아 둔 AGV 값을 확인하는 간격. 0.5초보다 충분히 짧게 둬서 늦어지는 시간이 최대 0.1초 */
    static final long FLUSH_PERIOD_MS = 100;

    /**
     * 조회 서비스는 알림이 올 때 꺼낸다. TrackingService가 생성자에서 이 리스너를 받으므로,
     * 여기서 조회 서비스(→ TrackingService)를 바로 받으면 서로를 기다리는 순환 참조가 된다.
     */
    private final Supplier<TrackingQueryService> query;
    private final RealtimePublisher publisher;
    private final LatestValueThrottle<AgvResponse> agvThrottle;
    private ScheduledExecutorService flushTimer;
    private volatile boolean running;

    public RealtimeTrackingListener(Supplier<TrackingQueryService> query, RealtimePublisher publisher, Clock clock) {
        this.query = query;
        this.publisher = publisher;
        this.agvThrottle = new LatestValueThrottle<>(clock, AGV_MIN_INTERVAL);
    }

    @Override
    public void onChange(TrackingChange change) {
        TrackingQueryService q = query.get();
        switch (change.kind()) {
            case EQUIPMENT -> publisher.publish(RealtimeChannels.EQUIPMENTS, q.equipment(change.id()));
            case LINE -> publisher.publish(RealtimeChannels.ZONES, q.zone(change.id()));
            case VEHICLE -> publisher.publish(RealtimeChannels.VEHICLES, q.vehicle(change.id()));
            case TASK -> publisher.publish(RealtimeChannels.TASKS, q.task(change.id()));
            case KIT_STOCK -> { // id = "zone_id/kit_code". 보낼 때의 현재값을 보낸다(커밋 순서가 바뀌어도 마지막 값이 맞다)
                String[] key = change.id().split(TrackingChange.KIT_STOCK_SEPARATOR, 2);
                publisher.publish(RealtimeChannels.KIT_STOCKS, q.kitStock(key[0], key[1]));
            }
            case AGV -> agvThrottle.offer(change.id(), q.agv(change.id()))
                    .ifPresent(agv -> publisher.publish(RealtimeChannels.AGVS, agv));
        }
    }

    /** 맡아 둔 AGV 값 중 보낼 차례가 된 것을 보낸다. 타이머가 0.1초마다 부른다 */
    public void flushAgvs() {
        for (AgvResponse agv : agvThrottle.flushDue()) {
            publisher.publish(RealtimeChannels.AGVS, agv);
        }
    }

    @Override
    public void start() {
        flushTimer = Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "realtime-agv-flush"));
        flushTimer.scheduleAtFixedRate(this::flushSafely, FLUSH_PERIOD_MS, FLUSH_PERIOD_MS, TimeUnit.MILLISECONDS);
        running = true;
    }

    private void flushSafely() {
        try {
            flushAgvs();
        } catch (RuntimeException e) { // 예외가 나가면 scheduleAtFixedRate가 다음 실행을 멈춘다
            log.warn("AGV 실시간 전송 실패", e);
        }
    }

    @Override
    public void stop() {
        running = false;
        if (flushTimer != null) {
            flushTimer.shutdownNow();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
