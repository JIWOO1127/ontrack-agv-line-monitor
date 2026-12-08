package com.sfaas3.team3.tracking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.sfaas3.team3.tracking.mqtt.MessageSubscriber;
import java.util.List;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/**
 * #7 PR4-c: 브로커 dropped 감시. 가짜 구독자가 handler 를 잡아 두고 $SYS 값을 직접 넣는다(실제 시간 없음).
 * 값은 브로커 전체 누적이다. 앱 시작 뒤 처음 받은 값만 시작점이고, 다시 연결한 뒤에는 직전 값과 비교한다(D25).
 */
class BrokerDropWatcherTest {

    private static final String TOPIC = "$SYS/broker/publish/messages/dropped";

    /** 구독을 잡아 두는 가짜. failOnSubscribe 면 구독 호출이 예외를 던진다(연결 실패 흉내) */
    static final class FakeSubscriber implements MessageSubscriber {
        BiConsumer<String, String> handler;
        SubscriptionListener listener;
        List<String> filters;
        boolean failOnSubscribe;
        boolean closed;

        @Override
        public void subscribe(List<String> topicFilters, BiConsumer<String, String> h) {
            subscribe(topicFilters, h, reconnect -> { });
        }

        @Override
        public void subscribe(List<String> topicFilters, BiConsumer<String, String> h, SubscriptionListener l) {
            if (failOnSubscribe) {
                throw new IllegalStateException("MQTT 클라이언트를 만들 수 없다: bad-url");
            }
            filters = topicFilters;
            handler = h;
            listener = l;
        }

        @Override
        public void close() {
            closed = true;
        }

        void send(String payload) {
            handler.accept(TOPIC, payload);
        }
    }

    private final FakeSubscriber subscriber = new FakeSubscriber();
    private final BrokerDropWatcher watcher = new BrokerDropWatcher(subscriber);

    private final Logger watcherLog = (Logger) LoggerFactory.getLogger(BrokerDropWatcher.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

    @BeforeEach
    void setUp() {
        logs.start();
        watcherLog.addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        watcherLog.detachAppender(logs);
    }

    private List<String> lines(Level level) {
        return logs.list.stream().filter(e -> e.getLevel() == level).map(ILoggingEvent::getFormattedMessage).toList();
    }

    @Test
    void subscribesOnlyTheDroppedTopic() {
        watcher.start();

        assertThat(subscriber.filters).containsExactly(TOPIC);
    }

    @Test
    void beforeAnyValueLastIsDashAndIncreaseIsZero() {
        watcher.start();

        assertThat(watcher.reading()).isEqualTo(new BrokerDropWatcher.Reading("-", 0));
    }

    @Test
    void firstValueIsOnlyTheStartingPoint() {
        watcher.start();
        subscriber.send("5"); // retain 값 = OnTrack 이 켜지기 전의 누적

        assertThat(watcher.reading()).isEqualTo(new BrokerDropWatcher.Reading("5", 0));
        assertThat(lines(Level.WARN)).isEmpty();
    }

    @Test
    void increaseIsWarnedAndAccumulated() {
        watcher.start();
        subscriber.send("0");
        subscriber.send("5");

        assertThat(watcher.reading()).isEqualTo(new BrokerDropWatcher.Reading("5", 5));
        assertThat(lines(Level.WARN)).singleElement().asString()
                .contains("broker_dropped=5").contains("inc=5").contains("broker_dropped_inc=5");
    }

    @Test
    void sameValueTwiceDoesNothing() {
        watcher.start();
        subscriber.send("5");
        subscriber.send("5");

        assertThat(watcher.reading()).isEqualTo(new BrokerDropWatcher.Reading("5", 0));
        assertThat(lines(Level.WARN)).isEmpty();
    }

    @Test
    void notANumberIsIgnoredWithWarn() {
        watcher.start();
        subscriber.send("3");
        subscriber.send("abc");
        subscriber.send("");
        subscriber.send("-3"); // 누적 값이라 음수는 범위 밖

        assertThat(watcher.reading()).isEqualTo(new BrokerDropWatcher.Reading("3", 0));
        assertThat(lines(Level.WARN)).hasSize(3);
    }

    @Test
    void decreaseIsTreatedAsBrokerRestartAndBecomesNewStartingPoint() {
        watcher.start();
        subscriber.send("0");
        subscriber.send("5");  // +5
        subscriber.send("0");  // 줄었다 → 초기화(새 기준 0)
        subscriber.send("3");  // +3

        assertThat(watcher.reading()).isEqualTo(new BrokerDropWatcher.Reading("3", 8));
        assertThat(logs.list.stream().map(ILoggingEvent::getFormattedMessage).filter(m -> m.contains("초기화")))
                .hasSize(1);
    }

    /** D25: 다시 연결한 뒤 받은 값은 시작점이 아니다. 끊긴 동안 생긴 버림도 센다 */
    @Test
    void valueAfterReconnectIsComparedWithLastValue() {
        watcher.start();
        subscriber.listener.subscribed(false);
        subscriber.send("0");
        subscriber.listener.connectionLost();
        subscriber.listener.subscribed(true);
        subscriber.send("4"); // 다시 구독하면 retain 값이 다시 온다

        assertThat(watcher.reading()).isEqualTo(new BrokerDropWatcher.Reading("4", 4));
    }

    @Test
    void subscribeFailureDoesNotThrowAndLeavesDash() {
        subscriber.failOnSubscribe = true;

        assertThatCode(watcher::start).doesNotThrowAnyException();
        assertThat(watcher.reading()).isEqualTo(new BrokerDropWatcher.Reading("-", 0));
        assertThat(lines(Level.WARN)).anySatisfy(m -> assertThat(m).contains("브로커 감시 시작 실패"));
    }

    @Test
    void stopClosesTheConnection() {
        watcher.start();
        watcher.stop();

        assertThat(subscriber.closed).isTrue();
    }

    @Test
    void disabledWatcherNeverSubscribes() {
        BrokerDropWatcher disabled = BrokerDropWatcher.disabled();

        assertThatCode(disabled::start).doesNotThrowAnyException();
        assertThatCode(disabled::stop).doesNotThrowAnyException();
        assertThat(disabled.reading()).isEqualTo(new BrokerDropWatcher.Reading("-", 0));
    }
}
