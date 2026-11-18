package com.sfaas3.team3.masterdata.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.masterdata.domain.MasterDataChange;
import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import com.sfaas3.team3.masterdata.domain.MasterDataSource;
import com.sfaas3.team3.masterdata.support.MasterDataTestDb;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * JDBC 저장소(master_data_version)가 메모리 저장소와 같은 버전 적용 계약을 지키는지. 사람 리뷰 전 변경안
 * docs/design/master-data-version-schema.sql을 일회용 PostgreSQL schema에 직접 실행해 쓴다(AGENTS.md §10).
 * T3_IT_DB_URL이 있을 때만 실행한다. 동시성·재시작·커밋 후 알림은 MasterDataVersionPostgresIntegrationTest.
 */
@EnabledIfEnvironmentVariable(named = "T3_IT_DB_URL", matches = ".+")
class JdbcMasterDataVersionStoreContractTest extends MasterDataVersionStoreContract {

    static MasterDataTestDb db;
    static JdbcTemplate jdbc;
    static TransactionTemplate tx;

    @BeforeAll
    static void createSchema() throws Exception {
        db = MasterDataTestDb.create("it_mc");
        jdbc = new JdbcTemplate(db.dataSource());
        tx = new TransactionTemplate(new DataSourceTransactionManager(db.dataSource()));
    }

    @AfterAll
    static void dropSchema() throws Exception {
        db.close();
    }

    @Override
    MasterDataVersionStore newStore(MasterDataSet initial) {
        jdbc.update("TRUNCATE master_data_version CASCADE");
        JdbcMasterDataVersionStore store = new JdbcMasterDataVersionStore(jdbc);
        if (initial != null) {
            store.initialize(initial, STARTED);
        }
        return store;
    }

    /** JDBC 저장소는 부르는 쪽 트랜잭션 안에서만 apply할 수 있다(MasterDataImportService.apply의 @Transactional) */
    @Override
    <T> T inTx(Supplier<T> work) {
        return tx.execute(status -> work.get());
    }

    @Test
    void 트랜잭션_밖에서_apply하면_오류이고_아무것도_쓰지_않는다() {
        assertThatThrownBy(() -> store.apply(new MasterDataChange(1, withComm("밖"), NOW, MasterDataSource.EDIT,
                null, null)))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThat(jdbc.queryForList("SELECT version FROM master_data_version", Long.class)).containsExactly(1L);
    }

    @Test
    void 롤백되면_새_버전이_남지_않는다() {
        tx.executeWithoutResult(status -> {
            store.apply(new MasterDataChange(1, withComm("롤백"), NOW, MasterDataSource.EDIT, null, null));
            status.setRollbackOnly();
        });

        assertThat(store.current().version()).isEqualTo(1);
        assertThat(firstComm(store.current())).isEqualTo(REAL_COMM);
    }
}
