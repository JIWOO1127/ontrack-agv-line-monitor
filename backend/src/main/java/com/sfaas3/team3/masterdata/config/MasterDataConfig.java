package com.sfaas3.team3.masterdata.config;

import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import com.sfaas3.team3.masterdata.repository.CheckedMasterDataReader;
import com.sfaas3.team3.masterdata.repository.MasterDataFileReader;
import com.sfaas3.team3.masterdata.repository.MasterDataReader;
import com.sfaas3.team3.masterdata.service.MasterDataStartupService;
import com.sfaas3.team3.masterdata.service.MasterDataValidator;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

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
     * 시작할 때 기준정보를 검사하고 (설정하면) DB에 넣은 뒤, 조회에 쓸 저장소를 돌려준다. 예외가 나면 앱 시작이 멈춘다.
     *
     * <p>예전에는 ApplicationRunner(MasterDataStartupRunner)였다. 빈을 만들 때 하도록 옮긴 이유: 기준정보를 읽는 빈
     * (조회 서비스, M8의 MasterDataProvider를 부르는 TrackingConfig)은 이 빈에 의존하므로 항상 검사·적재가 끝난 뒤
     * 만들어진다. ApplicationRunner는 모든 빈을 만든 뒤에 돌아 M8이 적재 전 기준정보를 읽을 수 있었다.
     * 최초 ADMIN 등록(ApplicationRunner)보다도 먼저다.
     *
     * <ul>
     *   <li>enabled=false: 폴더를 보지 않고 빈 기준정보(조회 API는 빈 rows, M8은 시작 실패). 확정 필요(master-data-load.md 9.4 Q6)</li>
     *   <li>load-to-db=true: 검사 → DB 적재(한 트랜잭션) → DB(master_data_row)에서 읽는다</li>
     *   <li>load-to-db=false(기본): 검사만 → 검사를 통과한 JSON을 메모리에서 읽는다</li>
     * </ul>
     */
    @Bean
    @Primary
    MasterDataReader masterDataReader(MasterDataProperties properties, MasterDataStartupService startupService,
                                      @Qualifier("jdbcMasterDataStore") MasterDataReader dbReader) {
        if (!properties.enabled()) {
            log.warn("기준정보 시작 검사가 꺼져 있다(ontrack.master-data.enabled=false). 기준정보 없이 시작한다");
            return CheckedMasterDataReader.empty();
        }
        if (properties.dir() == null || properties.dir().isBlank()) {
            throw new IllegalStateException("기준정보 폴더 설정이 없다: ontrack.master-data.dir (환경 변수 MASTER_DATA_DIR)");
        }
        MasterDataSet checked = startupService.run(Path.of(properties.dir()), properties.loadToDb());
        return properties.loadToDb() ? dbReader : new CheckedMasterDataReader(checked);
    }
}
