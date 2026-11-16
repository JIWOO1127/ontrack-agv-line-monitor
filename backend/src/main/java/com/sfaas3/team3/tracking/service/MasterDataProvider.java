package com.sfaas3.team3.tracking.service;

import com.sfaas3.team3.tracking.domain.MasterData;

/**
 * M8이 실행 중에 쓰는 기준정보를 가져온다.
 * 지금은 기준정보 JSON 파일을 읽는 임시 구현(JsonMasterDataProvider)을 쓴다.
 * M7(기준정보 DB·API)이 생기면 그 구현으로 바꾼다 (decision D-042).
 */
public interface MasterDataProvider {

    MasterData load();
}
