package com.sfaas3.team3.masterdata.service;

import com.sfaas3.team3.common.realtime.RealtimeChannels;
import com.sfaas3.team3.common.realtime.RealtimePublisher;
import com.sfaas3.team3.masterdata.dto.MasterDataChangedMessage;
import com.sfaas3.team3.masterdata.mqtt.MasterDataChangedPublisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 기준정보가 바뀌면 알린다 (master-data-admin.md 5장).
 * <ul>
 *   <li>화면: WebSocket /topic/master-data {version, applied_at}. 받으면 기준정보를 다시 조회하고 3D를 다시 그린다</li>
 *   <li>FMS·시뮬레이터: MQTT ontrack/v1/master-data/changed {msg_id, ts, version} retained (B안).
 *       DB 모드에서만 보낸다(MasterDataChangedPublisher가 없으면 보내지 않는다. 메모리 모드는 재시작하면 버전이 1로 돌아간다)</li>
 * </ul>
 *
 * <p>커밋 후(AFTER_COMMIT)에만 보낸다. MasterDataImportService.apply는 @Transactional이라 DB 모드에서는 버전 행이
 * 커밋된 뒤에, 롤백되면 보내지 않는다. fallbackExecution은 트랜잭션 없이 이벤트를 낸 경우(단위 시험 등) 바로 보내기 위한 것이다.
 * MQTT는 기다리지 않는다: 발행 스레드에 맡기고, 보내는 버전은 그때의 최신 커밋 버전이다.
 */
@Component
public class MasterDataChangeNotifier {

    private static final Logger log = LoggerFactory.getLogger(MasterDataChangeNotifier.class);

    private final RealtimePublisher realtime;
    private final ObjectProvider<MasterDataChangedPublisher> mqtt;

    public MasterDataChangeNotifier(RealtimePublisher realtime, ObjectProvider<MasterDataChangedPublisher> mqtt) {
        this.realtime = realtime;
        this.mqtt = mqtt;
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onApplied(MasterDataAppliedEvent event) {
        try {
            realtime.publish(RealtimeChannels.MASTER_DATA, MasterDataChangedMessage.from(event));
        } catch (RuntimeException e) { // 화면 알림이 실패해도 MQTT 알림은 보낸다(반영은 이미 커밋됐다)
            log.warn("기준정보 변경 화면 알림 실패 version={}", event.version(), e);
        }
        mqtt.ifAvailable(MasterDataChangedPublisher::requestPublish);
    }
}
