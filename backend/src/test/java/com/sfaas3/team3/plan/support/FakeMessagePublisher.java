package com.sfaas3.team3.plan.support;

import com.sfaas3.team3.plan.mqtt.MessagePublisher;
import com.sfaas3.team3.plan.mqtt.PublishException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;

/**
 * 자동 테스트용 가짜 발행기. 받은 메시지를 기록하고, 다음 호출을 실패시키거나 잠깐 붙잡을 수 있다.
 * - NOT_SENT: 브로커로 보내기 전에 실패(기록하지 않음)
 * - UNCONFIRMED: 보냈지만 PUBACK을 못 받음(기록은 한다 — 브로커에 갔을 수도 있다)
 */
public class FakeMessagePublisher implements MessagePublisher {

    public record Sent(String topic, String payload, int qos, boolean retained) {
    }

    /** 브로커에 실제로 갔을 수 있는 메시지 전부(성공 + UNCONFIRMED) */
    public final List<Sent> sent = new CopyOnWriteArrayList<>();
    /** 성공(PUBACK 받음)한 메시지만 */
    public final List<Sent> acked = new CopyOnWriteArrayList<>();

    private final Deque<PublishException.Kind> failures = new ArrayDeque<>();
    private volatile CountDownLatch entered;
    private volatile CountDownLatch release;

    public synchronized void failNext(PublishException.Kind kind) {
        failures.add(kind);
    }

    /** 다음 publish가 들어오면 entered를 내리고 release가 열릴 때까지 기다린다 */
    public void holdNext(CountDownLatch entered, CountDownLatch release) {
        this.entered = entered;
        this.release = release;
    }

    @Override
    public void publish(String topic, byte[] payload, int qos, boolean retained) {
        CountDownLatch in = entered;
        if (in != null) {
            entered = null;
            in.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        Sent s = new Sent(topic, new String(payload, StandardCharsets.UTF_8), qos, retained);
        PublishException.Kind failure;
        synchronized (this) {
            failure = failures.poll();
        }
        if (failure == PublishException.Kind.NOT_SENT) {
            throw new PublishException(failure, "가짜: 연결 없음");
        }
        sent.add(s);
        if (failure == PublishException.Kind.UNCONFIRMED) {
            throw new PublishException(failure, "가짜: PUBACK 시간 초과");
        }
        acked.add(s);
    }
}
