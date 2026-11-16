package com.sfaas3.team3.auth.service;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import org.springframework.context.event.EventListener;
import org.springframework.security.core.session.SessionDestroyedEvent;
import org.springframework.security.core.session.SessionIdChangedEvent;
import org.springframework.security.core.session.SessionInformation;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 로그인한 화면에 세션 상태를 실시간으로 알리는 SSE 연결(GET /api/auth/events)을 관리한다.
 *
 * <ul>
 *   <li>{@code session-revoked}: 관리자가 계정을 비활성화해 세션이 회수됐다.</li>
 *   <li>{@code session-ended}: 세션이 끝났다(로그아웃, 유휴 만료). 화면은 /api/auth/me로 다시 확인한다.</li>
 * </ul>
 *
 * <p>유휴 세션 만료를 막지 않기 위해: 연결할 때 한 번만 세션을 확인하고, 연결을 유지하는 heartbeat는
 * 열린 응답에 주석 줄을 쓰는 것뿐이라 새 요청이 아니다(서버 세션의 마지막 접근 시각이 바뀌지 않는다).
 * 연결에 시간 제한을 두지 않고, 세션이 끝나면 서버가 닫는다.
 */
@Service
public class SessionEventService {

    public static final String REVOKED = "session-revoked";
    public static final String ENDED = "session-ended";
    static final String READY = "ready";

    /** 프록시·브라우저가 조용한 연결을 끊지 않게 보내는 주석 간격. */
    private static final long HEARTBEAT_SECONDS = 25;

    private final SessionRegistry sessionRegistry;
    private final Set<Subscription> subscriptions = ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService heartbeat = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "session-events-heartbeat");
        thread.setDaemon(true);
        return thread;
    });

    public SessionEventService(SessionRegistry sessionRegistry) {
        this.sessionRegistry = sessionRegistry;
        heartbeat.scheduleAtFixedRate(this::sendHeartbeat, HEARTBEAT_SECONDS, HEARTBEAT_SECONDS, TimeUnit.SECONDS);
    }

    public SseEmitter subscribe(long userId, String sessionId) {
        SseEmitter emitter = new SseEmitter(0L); // 0 = 시간 제한 없음. 세션이 끝나면 서버가 닫는다.
        Subscription subscription = new Subscription(userId, sessionId, emitter);
        subscriptions.add(subscription);
        emitter.onCompletion(() -> subscriptions.remove(subscription));
        emitter.onTimeout(() -> subscriptions.remove(subscription));
        emitter.onError(e -> subscriptions.remove(subscription));

        // 등록한 뒤에 회수 여부를 본다. 회수가 이 요청의 보안 검사와 등록 사이에 일어났어도 통지를 놓치지 않는다
        // (회수 쪽은 세션을 만료시킨 다음 등록된 연결을 찾는다).
        SessionInformation info = sessionRegistry.getSessionInformation(sessionId);
        if (info != null && info.isExpired()) {
            close(subscription, REVOKED);
        } else {
            send(subscription, SseEmitter.event().name(READY).data("ok"));
        }
        return emitter;
    }

    /** 이 사용자의 모든 연결(모든 세션·탭)에 회수를 알리고 닫는다. */
    public void revokeUser(long userId) {
        closeAll(s -> s.userId == userId, REVOKED);
    }

    @EventListener
    public void onSessionDestroyed(SessionDestroyedEvent event) {
        closeAll(s -> s.sessionId.equals(event.getId()), ENDED);
    }

    @EventListener
    public void onSessionIdChanged(SessionIdChangedEvent event) {
        for (Subscription s : subscriptions) {
            if (s.sessionId.equals(event.getOldSessionId())) {
                s.sessionId = event.getNewSessionId();
            }
        }
    }

    int openCount() {
        return subscriptions.size();
    }

    @PreDestroy
    void shutdown() {
        heartbeat.shutdownNow();
        subscriptions.forEach(s -> s.emitter.complete());
    }

    private void closeAll(Predicate<Subscription> target, String eventName) {
        for (Subscription s : subscriptions) {
            if (target.test(s)) {
                close(s, eventName);
            }
        }
    }

    private void close(Subscription subscription, String eventName) {
        subscriptions.remove(subscription);
        send(subscription, SseEmitter.event().name(eventName).data(eventName));
        subscription.emitter.complete();
    }

    private void sendHeartbeat() {
        for (Subscription s : subscriptions) {
            send(s, SseEmitter.event().comment("hb"));
        }
    }

    private void send(Subscription subscription, SseEmitter.SseEventBuilder event) {
        try {
            subscription.emitter.send(event);
        } catch (IOException | IllegalStateException e) {
            // 브라우저가 이미 닫았거나 연결이 끝났다. 목록에서 빼면 된다.
            subscriptions.remove(subscription);
        }
    }

    private static final class Subscription {
        final long userId;
        volatile String sessionId;
        final SseEmitter emitter;

        Subscription(long userId, String sessionId, SseEmitter emitter) {
            this.userId = userId;
            this.sessionId = sessionId;
            this.emitter = emitter;
        }
    }
}
