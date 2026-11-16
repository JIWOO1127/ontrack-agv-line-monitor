package com.sfaas3.team3.fms.mqtt;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * 단일 스레드 결정적 in-memory 버스. 핸들러 안에서 publish 해도 재진입하지 않고 FIFO 큐로
 * 전달한다(발행 순서 = 전달 순서). 스레드 안전하지 않다 — 호출 측이 직렬화한다.
 */
public class InMemoryMessageBus implements MessageBus {
    private record Sub(String filter, Handler handler) {}

    private final List<Sub> subs = new ArrayList<>();
    private final ArrayDeque<String[]> queue = new ArrayDeque<>();
    private final List<String[]> log = new ArrayList<>();
    private boolean draining = false;

    @Override
    public void subscribe(String filter, Handler handler) {
        subs.add(new Sub(filter, handler));
    }

    @Override
    public void publish(String topic, String payload) {
        queue.add(new String[] {topic, payload});
        log.add(new String[] {topic, payload});
        if (draining) {
            return;
        }
        draining = true;
        try {
            while (!queue.isEmpty()) {
                String[] m = queue.poll();
                for (Sub s : List.copyOf(subs)) {
                    if (TopicMatcher.matches(s.filter(), m[0])) {
                        s.handler().onMessage(m[0], m[1]);
                    }
                }
            }
        } finally {
            draining = false;
        }
    }

    /** 지금까지 발행된 모든 (topic, payload). 테스트 검증용. */
    public List<String[]> published() {
        return List.copyOf(log);
    }

    public List<String> publishedTo(String filter) {
        return log.stream().filter(m -> TopicMatcher.matches(filter, m[0])).map(m -> m[1]).toList();
    }
}
