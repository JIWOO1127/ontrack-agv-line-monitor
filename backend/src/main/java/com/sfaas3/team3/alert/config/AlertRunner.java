package com.sfaas3.team3.alert.config;

import com.sfaas3.team3.alert.domain.AlertSettings;
import com.sfaas3.team3.alert.service.AlertService;
import com.sfaas3.team3.alert.service.AlertWorker;
import org.springframework.context.SmartLifecycle;

/**
 * M9를 켜고 끈다. ① DB의 열린 경보 복구 → ② 판정 주기마다 evaluate (스레드 하나, AlertWorker).
 * M8(TrackingRunner)보다 먼저 시작한다(phase가 하나 작다): M8이 구독을 시작해 알림이 오기 전에 복구를 끝낸다.
 */
public class AlertRunner implements SmartLifecycle {

    private final AlertService service;
    private final AlertWorker worker;
    private final AlertSettings settings;
    private volatile boolean running;

    public AlertRunner(AlertService service, AlertWorker worker, AlertSettings settings) {
        this.service = service;
        this.worker = worker;
        this.settings = settings;
    }

    @Override
    public void start() {
        service.restore();
        worker.scheduleEvery(settings.judgePeriod(), service::evaluate); // 운영 기준 "정지 권고 판정 주기"
        running = true;
    }

    @Override
    public void stop() {
        running = false;
        worker.close();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return DEFAULT_PHASE - 1; // TrackingRunner(DEFAULT_PHASE)보다 먼저 시작, 나중에 멈춤
    }
}
