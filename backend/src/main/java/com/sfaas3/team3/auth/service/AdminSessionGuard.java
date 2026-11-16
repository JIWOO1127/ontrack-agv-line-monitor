package com.sfaas3.team3.auth.service;

import com.sfaas3.team3.auth.domain.LoginUser;
import com.sfaas3.team3.common.exception.BusinessException;
import com.sfaas3.team3.common.exception.ErrorCode;
import com.sfaas3.team3.user.domain.Role;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.security.core.session.SessionInformation;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.stereotype.Service;

/**
 * ADMIN 계정 하나에 활성 HTTP 세션을 최대 1개만 허용한다. USER는 제한하지 않는다.
 *
 * <p>ADMIN이면 사용자 id별 락 안에서 "다른 활성 세션이 있는지 확인 → 없으면 세션 만들기(등록)"를 한 번에 한다.
 * 두 브라우저가 동시에 로그인해도 정확히 한쪽만 성공한다. 지금 요청의 세션(같은 브라우저의 재로그인)은 세지 않는다.
 *
 * <p>SessionRegistry와 락은 이 서버 메모리에 있다. 백엔드를 여러 대로 늘리면 공유 저장소에서 원자적으로 확인·등록해야 한다.
 */
@Service
public class AdminSessionGuard {

    private final SessionRegistry sessionRegistry;
    private final ConcurrentHashMap<Long, Object> locks = new ConcurrentHashMap<>();

    public AdminSessionGuard(SessionRegistry sessionRegistry) {
        this.sessionRegistry = sessionRegistry;
    }

    /**
     * 세션을 만들어도 되면 {@code createSession}(세션 ID 변경·등록·CSRF 재발급·인증 저장)을 실행한다.
     * ADMIN에게 다른 활성 세션이 있으면 아무것도 실행하지 않고 ADMIN_ALREADY_LOGGED_IN을 던진다.
     */
    public void openSession(LoginUser user, HttpServletRequest request, Runnable createSession) {
        if (user.role() != Role.ADMIN) {
            createAndForgetReplaced(request, createSession);
            return;
        }
        synchronized (locks.computeIfAbsent(user.id(), id -> new Object())) {
            if (hasOtherActiveSession(user.id(), currentSessionId(request))) {
                throw new BusinessException(ErrorCode.ADMIN_ALREADY_LOGGED_IN);
            }
            createAndForgetReplaced(request, createSession);
        }
    }

    /** 끝난 세션(로그아웃, 로그인 직후 버린 세션)을 목록에서 바로 뺀다. 컨테이너의 세션 종료 이벤트를 기다리지 않는다. */
    public void release(HttpSession session) {
        if (session != null) {
            sessionRegistry.removeSessionInformation(session.getId());
        }
    }

    private boolean hasOtherActiveSession(long userId, String currentSessionId) {
        for (Object principal : sessionRegistry.getAllPrincipals()) {
            if (principal instanceof LoginUser registered && registered.id() == userId) {
                for (SessionInformation session : sessionRegistry.getAllSessions(principal, false)) {
                    if (!session.getSessionId().equals(currentSessionId)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * 로그인하면 세션 ID가 바뀐다. 바뀌기 전 ID가 목록에 남아 있으면(이미 로그인된 세션의 재로그인) 지운다.
     * 서블릿 컨테이너는 ID 변경 이벤트로 목록을 고치지만, 남은 ID가 활성 세션으로 세지지 않게 직접도 지운다.
     */
    private void createAndForgetReplaced(HttpServletRequest request, Runnable createSession) {
        String before = currentSessionId(request);
        createSession.run();
        String after = currentSessionId(request);
        if (before != null && !Objects.equals(before, after)) {
            sessionRegistry.removeSessionInformation(before);
        }
    }

    private static String currentSessionId(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        return session == null ? null : session.getId();
    }
}
