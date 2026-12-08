package com.sfaas3.team3.tracking.service;

import com.sfaas3.team3.tracking.mqtt.MessageSubscriber;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 브로커가 버린 메시지 수 감시 (#7 PR4-c, D23·D25). 형식·한계: docs/measure/ingest-stats-log.md 2.3.
 *
 * <ul>
 *   <li>처리용과 다른 MQTT 연결·client id 로 $SYS 주제 하나만 구독한다. 이 연결이 실패하거나 끊겨도 메시지 처리와 상관없다.</li>
 *   <li>$SYS 는 MQTT 표준이 아니다. 주제 이름은 Mosquitto 2.0.22 기준이다. 값이 바뀔 때만 발행된다(측정).</li>
 *   <li><b>값은 브로커 전체 누적이다.</b> OnTrack 몫인지 다른 클라이언트 몫인지 모른다.</li>
 *   <li>앱 시작 뒤 처음 받은 값은 시작점으로만 쓴다(retain 값 = 켜지기 전 누적). 다시 연결한 뒤 받은 값은 직전 값과 비교한다(D25).</li>
 *   <li><b>값이 줄면 브로커 재시작으로 보고</b> 그 값을 새 기준으로 삼는다. 재시작 뒤 값이 직전보다 커져 있으면 증가로 잘못 센다(한계).</li>
 * </ul>
 * 값은 Paho 콜백 스레드 하나가 쓰고 요약 스레드가 읽는다. 두 값을 같이 바꾸므로 synchronized 로 묶는다.
 */
public final class BrokerDropWatcher {

    private static final Logger log = LoggerFactory.getLogger(BrokerDropWatcher.class);

    /** Mosquitto 2.0.22 의 "버린 PUBLISH 누적 수". 브로커를 바꾸면 이 이름부터 다시 확인한다 */
    public static final String TOPIC = "$SYS/broker/publish/messages/dropped";
    /** 숫자가 아닌 값을 로그에 넣을 때 자르는 길이 */
    private static final int MAX_LOGGED_PAYLOAD = 64;

    private final MessageSubscriber subscriber; // null = 꺼짐
    private Long last;     // 마지막으로 받은 값. 아직 못 받았으면 null. this 로 잠그고 읽고 쓴다
    private long increase; // 앱 시작 뒤 본 누적 증가분. 비우지 않는다(D19)

    /** @param subscriber 처리용과 다른 연결(다른 client id)이어야 한다 */
    public BrokerDropWatcher(MessageSubscriber subscriber) {
        this.subscriber = subscriber;
    }

    /** 감시를 끈 것. 요약 줄은 broker_dropped=- broker_dropped_inc=0 */
    public static BrokerDropWatcher disabled() {
        return new BrokerDropWatcher(null);
    }

    /** 구독을 시작한다. 연결은 뒤에서 한다. 실패해도 예외를 밖으로 내지 않는다(메시지 처리에 영향 없게) */
    public void start() {
        if (subscriber == null) {
            log.info("브로커 dropped 감시 꺼짐");
            return;
        }
        try {
            subscriber.subscribe(List.of(TOPIC), this::accept, new MessageSubscriber.SubscriptionListener() {
                @Override
                public void subscribed(boolean reconnect) {
                    // D25: 다시 붙어도 시작점을 다시 잡지 않는다. 끊긴 동안의 버림도 직전 값과 비교해 센다
                }
            });
        } catch (RuntimeException e) {
            log.warn("브로커 감시 시작 실패, 메시지 처리는 계속한다: {}", e.toString());
        }
    }

    public void stop() {
        if (subscriber == null) {
            return;
        }
        try {
            subscriber.close();
        } catch (RuntimeException e) {
            log.warn("브로커 감시 닫기 실패: {}", e.toString());
        }
    }

    /** $SYS 값 하나. 주제는 TOPIC 하나만 구독하므로 보지 않는다 */
    private synchronized void accept(String topic, String payload) {
        Long value = parse(payload);
        if (value == null) {
            log.warn("브로커 dropped 값이 숫자가 아니라 무시한다 payload={}", shorten(payload));
            return;
        }
        if (last == null) { // 앱 시작 뒤 첫 값: 시작점만
            last = value;
            log.info("브로커 dropped 시작점 broker_dropped={}", value);
            return;
        }
        if (value > last) {
            long inc = value - last;
            increase += inc;
            last = value;
            log.warn("브로커가 메시지를 버렸다(브로커 전체 누적) broker_dropped={} inc={} broker_dropped_inc={}",
                    value, inc, increase);
        } else if (value < last) { // 누적 값이 줄 수 없으므로 브로커 재시작으로 본다
            log.info("브로커 dropped 값이 줄어 초기화한다(브로커 재시작으로 봄) before={} broker_dropped={}", last, value);
            last = value;
        }
        // 같으면 아무것도 하지 않는다
    }

    /** 0 이상의 정수만 받는다. 아니면 null */
    private static Long parse(String payload) {
        if (payload == null) {
            return null;
        }
        try {
            long value = Long.parseLong(payload.trim());
            return value < 0 ? null : value;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String shorten(String payload) {
        if (payload == null) {
            return "null";
        }
        return payload.length() <= MAX_LOGGED_PAYLOAD ? payload : payload.substring(0, MAX_LOGGED_PAYLOAD) + "...";
    }

    /** 요약 줄용. 두 값을 한 번에 읽는다 */
    public synchronized Reading reading() {
        return new Reading(last == null ? "-" : String.valueOf(last), increase);
    }

    /**
     * @param last     마지막으로 받은 값(브로커 전체 누적). 못 받았으면 "-"
     * @param increase OnTrack 이 본 누적 증가분(앱 시작 뒤, 이번 주기 값이 아님)
     */
    public record Reading(String last, long increase) {
    }
}
