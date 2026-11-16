package com.sfaas3.team3.alert.service;

import com.sfaas3.team3.tracking.service.TrackingChange;
import com.sfaas3.team3.tracking.service.TrackingListener;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * M8 알림 통로(D-044) → 경보. M8 스레드에서는 할 일을 판정 스레드에 넘기기만 한다.
 * M8은 복구(restore) 중에 리스너를 부르지 않으므로, 복구 중에는 경보가 생기지 않는다.
 */
public class AlertTrackingListener implements TrackingListener {

    private static final Logger log = LoggerFactory.getLogger(AlertTrackingListener.class);

    private final Executor worker;
    private final AlertService alerts;

    /** @param worker 운영은 AlertWorker::submit, 테스트는 바로 실행(Runnable::run) */
    public AlertTrackingListener(Executor worker, AlertService alerts) {
        this.worker = worker;
        this.alerts = alerts;
    }

    @Override
    public void onChange(TrackingChange change) {
        try {
            worker.execute(() -> alerts.onTrackingChange(change));
        } catch (RejectedExecutionException e) { // 앱이 내려가는 중
            log.debug("경보 판정 스레드가 멈춰 알림을 버림 {}", change);
        }
    }
}
