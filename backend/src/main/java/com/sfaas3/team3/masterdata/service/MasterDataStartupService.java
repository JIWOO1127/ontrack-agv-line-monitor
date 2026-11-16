package com.sfaas3.team3.masterdata.service;

import com.sfaas3.team3.masterdata.domain.MasterDataError;
import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 앱 시작 때 기준정보를 처리한다: 필수 파일 16개를 모두 읽고 검사 → 오류가 하나라도 있으면 적재하지 않고 멈춤
 * → 통과하면 (설정에 따라) 한 트랜잭션에서 DB에 넣는다. 부르는 곳: MasterDataConfig의 읽기 저장소 빈.
 * DB 적재는 별도 빈 MasterDataLoadService를 불러 @Transactional 프록시를 거친다(같은 빈 안에서 부르면 롤백되지 않는다).
 */
@Service
public class MasterDataStartupService {

    private static final Logger log = LoggerFactory.getLogger(MasterDataStartupService.class);

    private final MasterDataValidator validator;
    private final MasterDataLoadService loadService;

    public MasterDataStartupService(MasterDataValidator validator, MasterDataLoadService loadService) {
        this.validator = validator;
        this.loadService = loadService;
    }

    /** @return 검사를 통과한 기준정보(적재 여부와 관계없이) */
    public MasterDataSet run(Path dir, boolean loadToDb) {
        Path abs = dir.toAbsolutePath().normalize();
        MasterDataCheck check = validator.check(dir);
        if (!check.ok()) {
            for (MasterDataError e : check.errors()) {
                log.error("기준정보 오류: {}", e.describe());
            }
            throw new MasterDataInvalidException(dir, check.errors());
        }
        log.info("기준정보 검사 통과: {} ({}개 파일)", abs, check.data().files().size());
        if (!loadToDb) {
            log.info("기준정보 DB 적재 꺼짐(ontrack.master-data.load-to-db=false). 검사만 했다");
            return check.data();
        }
        LoadResult result = loadService.load(check.data());
        log.info("기준정보 DB 적재 완료: 새로 넣음 {}행, 이미 같음 {}행", result.inserted(), result.unchanged());
        return check.data();
    }
}
