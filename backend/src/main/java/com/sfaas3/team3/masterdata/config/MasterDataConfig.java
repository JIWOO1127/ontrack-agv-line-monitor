package com.sfaas3.team3.masterdata.config;

import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import com.sfaas3.team3.masterdata.domain.MasterDataVersion;
import com.sfaas3.team3.masterdata.repository.InMemoryMasterDataVersionStore;
import com.sfaas3.team3.masterdata.repository.MasterDataFileReader;
import com.sfaas3.team3.masterdata.repository.MasterDataReader;
import com.sfaas3.team3.masterdata.repository.MasterDataVersionStore;
import com.sfaas3.team3.masterdata.repository.JdbcMasterDataVersionStore;
import com.sfaas3.team3.masterdata.service.AgvWorkLookup;
import com.sfaas3.team3.masterdata.service.MasterDataDeletionGuard;
import com.sfaas3.team3.masterdata.service.MasterDataImportService;
import com.sfaas3.team3.masterdata.service.MasterDataRowService;
import com.sfaas3.team3.masterdata.service.MasterDataStartupService;
import com.sfaas3.team3.masterdata.service.MasterDataValidator;
import com.sfaas3.team3.masterdata.service.MasterDataWorkbookParser;
import com.sfaas3.team3.masterdata.service.TrackingAgvWorkLookup;
import com.sfaas3.team3.tracking.service.TrackingService;
import com.sfaas3.team3.masterdata.mqtt.MasterDataChangedPublisher;
import com.sfaas3.team3.plan.mqtt.MessagePublisher;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 기준정보 빈 조립. 스프링에 의존하지 않는 검사기·파일 읽기를 빈으로 등록하고(단위 시험에서는 직접 만든다),
 * 시작 검사·적재를 끝낸 읽기 저장소(MasterDataReader)를 만든다.
 */
@Configuration
@EnableConfigurationProperties(MasterDataProperties.class)
public class MasterDataConfig {

    private static final Logger log = LoggerFactory.getLogger(MasterDataConfig.class);

    @Bean
    MasterDataFileReader masterDataFileReader() {
        return new MasterDataFileReader();
    }

    @Bean
    MasterDataValidator masterDataValidator(MasterDataFileReader reader) {
        return new MasterDataValidator(reader);
    }

    /**
     * 시작할 때 기준정보를 준비하고 조회·반영에 쓸 버전 저장소를 돌려준다. 예외가 나면 앱 시작이 멈춘다.
     *
     * <p>예전에는 ApplicationRunner(MasterDataStartupRunner)였다. 빈을 만들 때 하도록 옮긴 이유: 기준정보를 읽는 빈
     * (조회 서비스, M8의 MasterDataProvider를 부르는 TrackingConfig)은 이 빈에 의존하므로 항상 준비가 끝난 뒤
     * 만들어진다. 최초 ADMIN 등록(ApplicationRunner)보다도 먼저다.
     *
     * <ul>
     *   <li>enabled=false: 폴더·DB를 보지 않고 빈 기준정보(버전 0). 확정 필요(master-data-load.md 9.4 Q6)</li>
     *   <li>load-to-db=true: master_data_version이 비었을 때만 JSON 폴더를 검사해 FILE 버전 1로 넣는다.
     *       이미 버전이 있으면 JSON 폴더는 읽지 않고 DB 최신 버전을 쓴다(재시작해도 마지막 반영 유지).
     *       master_data_row는 쓰지 않는다(전환 정책: master-data-load.md 10장)</li>
     *   <li>load-to-db=false(기본): JSON 폴더 검사 → 메모리(InMemoryMasterDataVersionStore, 버전 1). 재시작하면 JSON으로 돌아간다</li>
     *   <li>start-empty=true(T3-24 시연): 메모리 모드와 DB 표가 빈 경우 JSON 폴더를 읽지 않고 빈 기준정보(버전 0)로 시작한다.
     *       DB에 버전이 이미 있으면 그 최신 버전을 쓴다(재시작해도 적용한 기준정보가 남는다)</li>
     * </ul>
     */
    @Bean
    @Primary
    MasterDataReader masterDataReader(MasterDataProperties properties, MasterDataStartupService startupService,
                                      JdbcTemplate jdbcTemplate) {
        if (!properties.enabled()) {
            log.warn("기준정보 시작 검사가 꺼져 있다(ontrack.master-data.enabled=false). 기준정보 없이 시작한다");
            return new InMemoryMasterDataVersionStore(null, Instant.now());
        }
        if (properties.loadToDb()) {
            return startFromDb(new JdbcMasterDataVersionStore(jdbcTemplate), properties, startupService);
        }
        if (properties.startEmpty()) {
            log.info("기준정보를 비운 채 시작한다(ontrack.master-data.start-empty=true, 메모리). 업로드·적용하면 버전 1이 된다");
            return new InMemoryMasterDataVersionStore(null, Instant.now());
        }
        MasterDataSet checked = startupService.run(dir(properties));
        return new InMemoryMasterDataVersionStore(checked, Instant.now());
    }

    static JdbcMasterDataVersionStore startFromDb(JdbcMasterDataVersionStore store, MasterDataProperties properties,
                                                  MasterDataStartupService startupService) {
        boolean empty;
        try {
            empty = store.isEmpty();
        } catch (DataAccessException e) {
            throw new IllegalStateException("기준정보 DB 모드(MASTER_DATA_LOAD_TO_DB=true)인데 master_data_version 표를 읽을 수 없다. "
                    + "Flyway 마이그레이션 V7(spring.flyway.enabled)이 반영됐는지 확인한다", e);
        }
        if (empty && properties.startEmpty()) {
            log.info("기준정보 DB가 비어 있고 start-empty=true라 JSON을 넣지 않고 버전 0으로 시작한다");
        } else if (empty) {
            MasterDataSet checked = startupService.run(dir(properties));
            MasterDataVersion v = store.initialize(checked, Instant.now());
            log.info("기준정보 DB가 비어 있어 시작 JSON을 버전 {}({})로 넣었다", v.version(), v.source());
        } else {
            MasterDataVersion v = store.current();
            log.info("기준정보 DB 최신 버전 {}({}, {})을 쓴다. 시작 JSON 폴더는 읽지 않는다", v.version(), v.source(), v.appliedAt());
        }
        return store;
    }

    private static Path dir(MasterDataProperties properties) {
        if (properties.dir() == null || properties.dir().isBlank()) {
            throw new IllegalStateException("기준정보 폴더 설정이 없다: ontrack.master-data.dir (환경 변수 MASTER_DATA_DIR)");
        }
        return Path.of(properties.dir());
    }

    /** Excel 반영이 쓰는 버전 저장소. 조회 저장소와 같은 객체라 반영하면 조회·내보내기에 바로 보인다 */
    @Bean
    MasterDataVersionStore masterDataVersionStore(MasterDataReader masterDataReader) {
        if (masterDataReader instanceof MasterDataVersionStore store) {
            return store;
        }
        throw new IllegalStateException("기준정보 조회 저장소가 버전 저장소가 아니다: " + masterDataReader.getClass().getName());
    }

    /**
     * MQTT 기준정보 변경 알림(ontrack/v1/master-data/changed, retained). DB 모드에서만 만든다.
     * 메모리 모드는 재시작하면 버전이 1로 돌아가 retained에 남은 높은 버전과 뜻이 어긋나므로 보내지 않는다(받는 쪽은 시작할 때만 읽는다).
     * 발행 연결은 계획 발행과 같은 MessagePublisher(ontrack-pub-N)다. MQTT를 끈 설정이면 연결이 없어 보내지 않는다.
     */
    @Bean(initMethod = "start", destroyMethod = "close")
    @ConditionalOnProperty(prefix = "ontrack.master-data", name = {"enabled", "load-to-db"}, havingValue = "true")
    MasterDataChangedPublisher masterDataChangedPublisher(MessagePublisher messagePublisher,
                                                          MasterDataVersionStore masterDataVersionStore,
                                                          @Value("${ontrack.master-data.notify-check-every:5s}")
                                                          Duration checkEvery) {
        return new MasterDataChangedPublisher(messagePublisher, () -> masterDataVersionStore.current().version(),
                Clock.systemUTC(), checkEvery);
    }

    @Bean
    MasterDataWorkbookParser masterDataWorkbookParser() {
        return new MasterDataWorkbookParser();
    }

    @Bean
    MasterDataImportService masterDataImportService(MasterDataWorkbookParser parser, MasterDataValidator validator,
                                                    MasterDataVersionStore masterDataVersionStore,
                                                    ApplicationEventPublisher events,
                                                    MasterDataDeletionGuard masterDataDeletionGuard) {
        return new MasterDataImportService(parser, validator, masterDataVersionStore, events, Clock.systemUTC(),
                masterDataDeletionGuard);
    }

    /** AGV 작업 여부는 M8 현재 상태로 본다. 수집 기능이 꺼져 TrackingService가 없으면 작업 중인 AGV가 없다 */
    @Bean
    AgvWorkLookup agvWorkLookup(ObjectProvider<TrackingService> trackingService) {
        return new TrackingAgvWorkLookup(trackingService);
    }

    /** 참조 중인 설비·작업 중인 AGV 삭제 보호. 행 삭제와 Excel 반영이 같이 쓴다 */
    @Bean
    MasterDataDeletionGuard masterDataDeletionGuard(AgvWorkLookup agvWorkLookup) {
        return new MasterDataDeletionGuard(agvWorkLookup);
    }

    @Bean
    MasterDataRowService masterDataRowService(MasterDataValidator validator,
                                              MasterDataVersionStore masterDataVersionStore,
                                              MasterDataDeletionGuard masterDataDeletionGuard,
                                              ApplicationEventPublisher events) {
        return new MasterDataRowService(validator, masterDataVersionStore, masterDataDeletionGuard, events,
                Clock.systemUTC());
    }
}
