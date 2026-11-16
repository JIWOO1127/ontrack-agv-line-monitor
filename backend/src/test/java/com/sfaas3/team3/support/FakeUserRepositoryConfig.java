package com.sfaas3.team3.support;

import com.sfaas3.team3.user.repository.InMemoryUserRepository;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * @SpringBootTest에서 DB 없이 돌도록 UserRepository를 메모리 구현으로 바꾼다.
 * (시작 시 AdminBootstrapRunner가 UserRepository를 부르므로, 컨텍스트를 띄우는 테스트는 모두 이것을 @Import 한다.)
 * Service의 @Transactional이 DB 커넥션을 열지 않도록 아무것도 하지 않는 트랜잭션 매니저도 넣는다.
 */
@TestConfiguration
public class FakeUserRepositoryConfig {

    @Bean
    @Primary
    InMemoryUserRepository inMemoryUserRepository() {
        return new InMemoryUserRepository();
    }

    @Bean
    @Primary
    PlatformTransactionManager noOpTransactionManager() {
        return new AbstractPlatformTransactionManager() {
            @Override
            protected Object doGetTransaction() {
                return new Object();
            }

            // 실제 트랜잭션 매니저처럼 바깥 트랜잭션이 있으면 안쪽 @Transactional이 거기에 합류한다
            // (바깥이 롤백되면 안쪽 커밋 뒤 처리(AFTER_COMMIT)도 일어나지 않는다).
            @Override
            protected boolean isExistingTransaction(Object transaction) {
                return TransactionSynchronizationManager.isActualTransactionActive();
            }

            @Override
            protected void doBegin(Object transaction, TransactionDefinition definition) {
            }

            @Override
            protected void doCommit(DefaultTransactionStatus status) {
            }

            @Override
            protected void doRollback(DefaultTransactionStatus status) {
            }
        };
    }
}
