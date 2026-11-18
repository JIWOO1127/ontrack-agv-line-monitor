package com.sfaas3.team3.masterdata.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import com.sfaas3.team3.masterdata.domain.MasterDataVersion;
import org.junit.jupiter.api.Test;

/** 메모리 저장소가 버전 적용 계약(MasterDataVersionStoreContract)을 지키는지. JDBC는 JdbcMasterDataVersionStoreContractTest */
class InMemoryMasterDataVersionStoreTest extends MasterDataVersionStoreContract {

    @Override
    MasterDataVersionStore newStore(MasterDataSet initial) {
        return new InMemoryMasterDataVersionStore(initial, STARTED);
    }

    @Test
    void 메모리는_같은_내용이면_지금_버전_객체를_그대로_돌려주고_적용하면_그_객체가_지금_버전이_된다() {
        MasterDataVersion before = store.current();

        assertThat(apply(1, withComm(REAL_COMM)).version()).isSameAs(before);
        MasterDataVersionStore.Applied changed = apply(1, withComm("바뀜"));
        assertThat(store.current()).isSameAs(changed.version());
    }
}
