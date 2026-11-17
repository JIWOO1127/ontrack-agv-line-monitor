package com.sfaas3.team3.alert.service;

import com.sfaas3.team3.alert.domain.AlertMasterData;
import com.sfaas3.team3.alert.domain.AlertSettings;
import com.sfaas3.team3.alert.repository.MasterDataAlertProvider;
import com.sfaas3.team3.masterdata.service.MasterDataAppliedEvent;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 기준정보 반영(커밋 후) → M9(AlertService)가 기준값·기준정보를 다시 읽는다 (master-data-admin.md 5장).
 * 판정 스레드(AlertWorker)에서 읽고 바꾼다: 판정 도중에 값이 바뀌지 않고, 반영 응답이 판정을 기다리지 않는다.
 * 읽기는 한 버전에 고정한다(MasterDataAlertProvider.snapshot). 읽기에 실패하면 옛 값을 그대로 쓴다.
 */
public class AlertMasterDataReloader {

    private static final Logger log = LoggerFactory.getLogger(AlertMasterDataReloader.class);

    private final MasterDataAlertProvider provider;
    private final AlertService service;
    private final Consumer<Runnable> worker;
    private final AlertSettings startSettings;

    /**
     * @param worker        판정 스레드에 일을 맡긴다(AlertWorker::submit). 시험은 바로 실행한다
     * @param startSettings 시작할 때의 기준값. 판정 주기가 바뀌었는지 알리는 데만 쓴다
     */
    public AlertMasterDataReloader(MasterDataAlertProvider provider, AlertService service, Consumer<Runnable> worker,
                                   AlertSettings startSettings) {
        this.provider = provider;
        this.service = service;
        this.worker = worker;
        this.startSettings = startSettings;
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onApplied(MasterDataAppliedEvent event) {
        try {
            worker.accept(() -> reload(event.version()));
        } catch (RuntimeException e) { // 판정 스레드가 멈춘 경우(종료 중)
            log.warn("M9 기준정보 재적재를 맡기지 못했다: 버전 {}", event.version(), e);
        }
    }

    void reload(long version) {
        try {
            MasterDataAlertProvider snapshot = provider.snapshot();
            AlertSettings settings = snapshot.settings();
            AlertMasterData master = snapshot.master();
            service.reload(settings, master);
            log.info("M9 기준정보 재적재: 버전 {} 반영 뒤", version);
            if (!settings.judgePeriod().equals(startSettings.judgePeriod())) {
                log.warn("M9 판정 주기가 {} → {}로 바뀌었지만 주기는 서버를 다시 시작해야 반영된다",
                        startSettings.judgePeriod(), settings.judgePeriod());
            }
        } catch (RuntimeException e) {
            log.error("M9 기준정보 재적재 실패: 버전 {} 반영 뒤에도 옛 기준값을 쓴다", version, e);
        }
    }
}
