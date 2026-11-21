package com.sfaas3.team3.fms.journal.adapter;

import com.sfaas3.team3.fms.journal.domain.FmsJournal;
import com.sfaas3.team3.fms.mqtt.MessageBus;
import com.sfaas3.team3.fms.mqtt.Topics;
import java.time.Clock;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * MessageBus 데코레이터(T3-73): fms/task·fms/assignment 는 journal 에 먼저 남기고 안쪽 bus 로 보낸다.
 * 다른 토픽(AGV order 등)은 남기지 않는다. journal 이 실패해도(Redis 끊김) 경고 + 실패 수만 세고 발행은 계속한다.
 * 배차 코드(FmsMqttHandler)는 바꾸지 않고, 조립(FmsRuntime)에서 감싸기만 한다.
 */
public final class JournalingMessageBus implements MessageBus {
    private static final Logger LOG = LoggerFactory.getLogger(JournalingMessageBus.class);
    static final Set<String> JOURNALED = Set.of(Topics.FMS_TASK, Topics.FMS_ASSIGNMENT);

    private final MessageBus inner;
    private final FmsJournal journal;
    private final Clock clock;
    private final AtomicLong appendFailures = new AtomicLong();

    public JournalingMessageBus(MessageBus inner, FmsJournal journal, Clock clock) {
        this.inner = inner;
        this.journal = journal;
        this.clock = clock;
    }

    @Override
    public void publish(String topic, String payload) {
        if (JOURNALED.contains(topic)) {
            try {
                journal.append(topic, payload, clock.instant());
            } catch (RuntimeException e) { // 보관 실패로 발행을 막지 않는다
                long n = appendFailures.incrementAndGet();
                LOG.warn("journal append failed ({} times): {}", n, e.toString());
            }
        }
        inner.publish(topic, payload);
    }

    @Override
    public void subscribe(String filter, Handler handler) {
        inner.subscribe(filter, handler);
    }

    /** journal 에 남기지 못한 수. */
    public long appendFailures() {
        return appendFailures.get();
    }
}
