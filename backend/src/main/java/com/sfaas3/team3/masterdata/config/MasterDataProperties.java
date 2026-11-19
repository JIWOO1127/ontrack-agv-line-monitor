package com.sfaas3.team3.masterdata.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 기준정보 시작 처리 설정 (application.yml ontrack.master-data). 위치·값 설명: docs/design/master-data-load.md 5장.
 *
 * @param enabled  시작할 때 기준정보를 검사하는가. 끄면 검사·적재를 모두 건너뛴다(경고 로그)
 * @param dir      기준정보 JSON 폴더. 상대 경로는 프로세스 작업 폴더 기준이다
 * @param loadToDb 기준정보를 DB(master_data_version)에 버전으로 두는가. 기본 false(메모리). 표는 마이그레이션 V7
 * @param startEmpty JSON 폴더를 읽지 않고 빈 기준정보(버전 0)로 시작하는가(T3-24 시연). DB 모드에 버전이 이미 있으면 그것을 쓴다
 */
@ConfigurationProperties(prefix = "ontrack.master-data")
public record MasterDataProperties(boolean enabled, String dir, boolean loadToDb, boolean startEmpty) {
}
