package com.sfaas3.team3.auth.service;

import com.sfaas3.team3.auth.domain.LoginUser;
import com.sfaas3.team3.user.domain.UserDeactivatedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.session.SessionInformation;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 비활성화된 사용자의 기존 세션을 모두 회수한다.
 *
 * <p>비활성화 트랜잭션이 커밋된 뒤에만 실행한다(AFTER_COMMIT). 롤백·실패면 아무것도 하지 않는다.
 * 같은 스레드에서 커밋 직후 실행되므로, 관리자에게 200 응답이 나가기 전에 회수가 끝난다.
 * 회수된 세션은 SessionRegistry에 만료로 표시되고, 다음 요청에서 ConcurrentSessionFilter가 세션을 없애고 401을 준다.
 * 만료 표시는 재활성화로 풀리지 않는다(기존 쿠키로 접근이 복구되지 않음).
 *
 * <p>SessionRegistry는 이 서버 메모리에 있다. 서버를 여러 대로 늘리면 공유 저장소가 필요하다.
 */
@Service
public class SessionRevocationService {

    private static final Logger log = LoggerFactory.getLogger(SessionRevocationService.class);

    private final SessionRegistry sessionRegistry;
    private final SessionEventService sessionEventService;

    public SessionRevocationService(SessionRegistry sessionRegistry, SessionEventService sessionEventService) {
        this.sessionRegistry = sessionRegistry;
        this.sessionEventService = sessionEventService;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onUserDeactivated(UserDeactivatedEvent event) {
        int revoked = revokeAllSessions(event.userId());
        log.info("비활성화된 사용자 id={}의 세션 {}개를 회수했다", event.userId(), revoked);
    }

    /** 먼저 세션을 만료시키고, 그다음 열린 SSE 연결에 알린다(SessionEventService.subscribe와 순서를 맞춤). */
    public int revokeAllSessions(long userId) {
        int count = 0;
        for (Object principal : sessionRegistry.getAllPrincipals()) {
            if (principal instanceof LoginUser user && user.id() == userId) {
                for (SessionInformation session : sessionRegistry.getAllSessions(principal, false)) {
                    session.expireNow();
                    count++;
                }
            }
        }
        sessionEventService.revokeUser(userId);
        return count;
    }
}
