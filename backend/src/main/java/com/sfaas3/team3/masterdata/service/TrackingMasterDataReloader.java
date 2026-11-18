package com.sfaas3.team3.masterdata.service;

import com.sfaas3.team3.tracking.domain.MasterData;
import com.sfaas3.team3.tracking.service.MasterDataProvider;
import com.sfaas3.team3.tracking.service.TrackingService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 기준정보 반영(커밋 후) → M8(TrackingService)이 같은 저장소의 최신 버전을 다시 읽는다 (master-data-admin.md 5장).
 * MasterDataChangeNotifier와 같은 이벤트를 받는다. 다른 서버를 거치지 않고 로컬 저장소(MasterDataTrackingProvider)에서 읽는다.
 *
 * <ul>
 *   <li>읽는 버전은 그때의 최신이다. 반영이 연달아 와 이벤트가 늦게 도착해도 옛 버전으로 돌아가지 않는다</li>
 *   <li>M8 매핑에 실패하면(라우팅에 BF가 없음 등) 옛 기준정보를 그대로 쓰고 오류 로그만 남긴다. 반영 응답에는 영향이 없다
 *       (커밋 후 리스너의 예외는 요청 스레드로 번진다)</li>
 *   <li>M8을 끈 설정(ontrack.tracking.enabled=false)에는 TrackingService가 없어 아무것도 하지 않는다</li>
 * </ul>
 */
@Component
public class TrackingMasterDataReloader {

    private static final Logger log = LoggerFactory.getLogger(TrackingMasterDataReloader.class);

    private final MasterDataProvider provider;
    private final ObjectProvider<TrackingService> tracking;

    public TrackingMasterDataReloader(MasterDataProvider provider, ObjectProvider<TrackingService> tracking) {
        this.provider = provider;
        this.tracking = tracking;
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onApplied(MasterDataAppliedEvent event) {
        TrackingService service = tracking.getIfAvailable();
        if (service == null) {
            return;
        }
        try {
            MasterData next = provider.load();
            service.reloadMasterData(next);
            log.info("M8 기준정보 재적재: 버전 {} 반영 뒤 (설비 {}, AGV {}, 사양 {})", event.version(),
                    next.equipIds().size(), next.agvIds().size(), next.specCodes().size());
        } catch (RuntimeException e) {
            log.error("M8 기준정보 재적재 실패: 버전 {} 반영 뒤에도 옛 기준정보를 쓴다", event.version(), e);
        }
    }
}
