package com.sfaas3.team3.fms.mqtt;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class InMemoryMessageBusTest {

    @Test
    void wildcardMatching() {
        assertTrue(TopicMatcher.matches("a/+/c", "a/b/c"));
        assertFalse(TopicMatcher.matches("a/+/c", "a/b/d"));
        assertFalse(TopicMatcher.matches("a/+/c", "a/b/c/d"));
        assertTrue(TopicMatcher.matches("a/#", "a/b/c/d"));
        assertTrue(TopicMatcher.matches("a/b", "a/b"));
        assertFalse(TopicMatcher.matches("a/b/c", "a/b"));
        assertTrue(TopicMatcher.matches(Topics.AGV_STATE_FILTER, Topics.agvState("AGV-B01")));
        assertFalse(TopicMatcher.matches(Topics.AGV_STATE_FILTER, Topics.agvOrder("AGV-B01")));
    }

    @Test
    void nestedPublishIsQueuedNotReentrant() {
        InMemoryMessageBus bus = new InMemoryMessageBus();
        List<String> order = new ArrayList<>();
        bus.subscribe("x", (t, p) -> {
            order.add("x-start");
            bus.publish("y", "from-x");
            order.add("x-end"); // y 는 x 핸들러가 끝난 뒤 전달된다
        });
        bus.subscribe("y", (t, p) -> order.add("y:" + p));
        bus.publish("x", "1");
        assertEquals(List.of("x-start", "x-end", "y:from-x"), order);
    }
}
