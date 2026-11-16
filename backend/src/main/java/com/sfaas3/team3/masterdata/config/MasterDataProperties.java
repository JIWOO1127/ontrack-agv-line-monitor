package com.sfaas3.team3.masterdata.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 기준정보 시작 처리 설정 (application.yml ontrack.master-data). 위치·값 설명: docs/design/master-data-load.md 5장.
 *
 * @param enabled  시작할 때 기준정보를 검사하는가. 끄면 검사·적재를 모두 건너뛴다(경고 로그)
 * @param dir      기준정보 JSON 폴더. 상대 경로는 프로세스 작업 폴더 기준이다
 * @param loadToDb 검사를 통과하면 DB(master_data_row)에 넣는가. 테이블 마이그레이션이 반영되기 전에는 false
 */
@ConfigurationProperties(prefix = "ontrack.master-data")
public record MasterDataProperties(boolean enabled, String dir, boolean loadToDb) {
}
