package com.sfaas3.team3.masterdata.service;

import com.sfaas3.team3.masterdata.domain.MasterDataError;
import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 앱 시작 때 기준정보 JSON 폴더를 검사한다: 필수 파일 16개를 모두 읽고 검사 → 오류가 하나라도 있으면 시작을 멈춘다.
 * 부르는 곳: MasterDataConfig의 읽기 저장소 빈. 메모리 모드는 매번, DB 모드는 master_data_version이 비었을 때만 부른다
 * (그 결과를 FILE 버전 1로 넣는다. 예전 master_data_row 적재는 T3-24에서 없앴다, master-data-load.md 10장).
 */
@Service
public class MasterDataStartupService {

    private static final Logger log = LoggerFactory.getLogger(MasterDataStartupService.class);

    private final MasterDataValidator validator;

    public MasterDataStartupService(MasterDataValidator validator) {
        this.validator = validator;
    }

    /** @return 검사를 통과한 기준정보 */
    public MasterDataSet run(Path dir) {
        Path abs = dir.toAbsolutePath().normalize();
        MasterDataCheck check = validator.check(dir);
        if (!check.ok()) {
            for (MasterDataError e : check.errors()) {
                log.error("기준정보 오류: {}", e.describe());
            }
            throw new MasterDataInvalidException(dir, check.errors());
        }
        log.info("기준정보 검사 통과: {} ({}개 파일)", abs, check.data().files().size());
        return check.data();
    }
}
