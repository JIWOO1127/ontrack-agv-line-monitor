package com.sfaas3.team3.masterdata.service;

import com.sfaas3.team3.masterdata.domain.MasterDataVersion;
import com.sfaas3.team3.masterdata.repository.MasterDataVersionStore;
import org.springframework.stereotype.Service;

/**
 * 소비자(FMS·시뮬레이터)용 기준정보 스냅샷: 버전 하나와 그 버전의 16개 시트 (GET /api/master-data/snapshot).
 *
 * <p>버전과 시트를 같은 객체(MasterDataVersion) 하나에서 꺼낸다. 메모리 모드는 volatile 참조 하나,
 * DB 모드는 버전 머리를 읽은 뒤 그 버전 번호의 행(바뀌지 않는다)을 읽으므로 둘이 어긋나지 않는다.
 * @Transactional을 두지 않는다: 위 이유로 필요 없고, 메모리 모드에서 DB 연결을 잡지 않게 한다(MasterDataQueryService와 같음).
 */
@Service
public class MasterDataSnapshotService {

    private final MasterDataVersionStore store;

    public MasterDataSnapshotService(MasterDataVersionStore store) {
        this.store = store;
    }

    /** 지금 버전. version 0이면 기준정보가 없다(data null) */
    public MasterDataVersion current() {
        return store.current();
    }
}
