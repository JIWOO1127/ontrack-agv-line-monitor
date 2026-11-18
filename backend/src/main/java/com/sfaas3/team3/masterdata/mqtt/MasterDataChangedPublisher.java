package com.sfaas3.team3.masterdata.mqtt;

import com.sfaas3.team3.masterdata.dto.MasterDataChangedMqttMessage;
import com.sfaas3.team3.plan.mqtt.MessagePublisher;
import com.sfaas3.team3.plan.mqtt.PublishException;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

/**
 * 기준정보 버전을 MQTT ontrack/v1/master-data/changed(QoS 1, retained)로 알린다 (master-data-admin.md 5장 B안).
 * FMS·시뮬레이터는 이것을 받고 GET /api/master-data/snapshot으로 내용을 가져간다.
 *
 * <p>규칙
 * <ul>
 *   <li><b>보내는 버전은 늘 "지금 커밋된 최신 버전"이다.</b> 이벤트의 버전을 그대로 쓰지 않는다. 그래서 재시도·이벤트 순서가
 *       뒤집혀도 옛 버전을 보내지 않는다. 최신 버전은 committedVersion(버전 저장소의 current)으로 읽는다.</li>
 *   <li>보내기는 스레드 하나(mqtt-master-data)에서만 한다. 마지막으로 브로커가 받은(PUBACK) 버전보다 낮은 버전은 보내지 않는다
 *       → retained 메시지가 뒤로 가지 않는다.</li>
 *   <li>요청({@link #requestPublish})은 HTTP 스레드(커밋 후 리스너)에서 오지만 기다리지 않는다. PUBACK 대기(최대 5초)를
 *       반영 응답에 얹지 않기 위해서다.</li>
 *   <li>복구: checkEvery마다 확인한다. 연결이 끊겼다가 다시 붙으면(브로커 재시작으로 retained가 사라졌을 수 있다) 같은 버전도
 *       다시 보낸다. 실패(연결 없음·PUBACK 시간 초과)하면 다음 확인 때 그때의 최신 버전으로 다시 보낸다.
 *       앱이 시작할 때도 처음 연결되면 한 번 보낸다(DB 모드: 재시작 전 마지막 반영 버전).</li>
 *   <li>메모리 모드(load-to-db=false)에서는 이 객체를 만들지 않는다(MasterDataConfig). 재시작하면 버전이 1로 돌아가
 *       retained의 높은 버전과 뜻이 달라지기 때문이다.</li>
 * </ul>
 * 서버를 여러 대 띄우면 서로의 발행 순서는 맞추지 않는다(지금은 한 대, tracking D-049와 같은 가정).
 */
public class MasterDataChangedPublisher implements AutoCloseable {

    public static final String TOPIC = "ontrack/v1/master-data/changed";
    public static final int QOS = 1;

    private static final Logger log = LoggerFactory.getLogger(MasterDataChangedPublisher.class);

    private final MessagePublisher publisher;
    private final LongSupplier committedVersion;
    private final Clock clock;
    private final Duration checkEvery;
    private final JsonMapper json = JsonMapper.builder().build();
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "mqtt-master-data");
        thread.setDaemon(true);
        return thread;
    });

    // 아래 두 값은 발행 스레드에서만 쓴다(시험의 syncNow도 동시에 부르지 않는다). sentVersion은 진단용으로 다른 스레드가 읽는다
    /** 브로커가 받았다고 확인한(PUBACK) 마지막 버전. 0 = 아직 없음 */
    private volatile long sentVersion;
    /** 지난 확인 때 연결되어 있었고, 그 연결에서 지금 버전을 보냈는가. false면 같은 버전도 다시 보낸다 */
    private boolean sentOnThisConnection;

    /**
     * @param committedVersion 지금 커밋된 최신 버전(0 = 기준정보 없음, 보내지 않는다)
     * @param checkEvery       복구 확인 주기
     */
    public MasterDataChangedPublisher(MessagePublisher publisher, LongSupplier committedVersion, Clock clock,
                                      Duration checkEvery) {
        this.publisher = publisher;
        this.committedVersion = committedVersion;
        this.clock = clock;
        this.checkEvery = checkEvery;
    }

    /** 주기 확인을 시작한다(첫 확인은 바로). */
    public void start() {
        long millis = checkEvery.toMillis();
        executor.scheduleWithFixedDelay(this::syncSafely, 0, millis, TimeUnit.MILLISECONDS);
    }

    /** 새 버전이 커밋됐다. 기다리지 않는다: 보내기는 발행 스레드가 한다. */
    public void requestPublish() {
        try {
            executor.execute(this::syncSafely);
        } catch (java.util.concurrent.RejectedExecutionException e) {
            log.debug("기준정보 변경 알림: 종료 중이라 보내지 않는다");
        }
    }

    private void syncSafely() {
        try {
            syncNow();
        } catch (RuntimeException e) { // 주기 작업은 예외가 나가면 멈추므로 잡는다
            log.warn("기준정보 변경 알림 확인 실패, 다음 주기에 다시 한다: {}", e.toString());
        }
    }

    /**
     * 한 번 확인하고 필요하면 보낸다. 발행 스레드(또는 시험)에서만 부른다.
     *
     * @return 이번에 브로커가 받은 버전. 보내지 않았거나 실패하면 0
     */
    long syncNow() {
        if (!publisher.isConnected()) {
            sentOnThisConnection = false; // 다시 붙으면 같은 버전도 다시 보낸다
            return 0;
        }
        long latest = committedVersion.getAsLong();
        if (latest <= 0) {
            return 0;
        }
        if (latest < sentVersion) {
            log.warn("기준정보 변경 알림: 지금 버전 {}이 이미 보낸 버전 {}보다 낮아 보내지 않는다(버전 저장소가 되돌아갔는지 확인)",
                    latest, sentVersion);
            return 0;
        }
        if (latest == sentVersion && sentOnThisConnection) {
            return 0;
        }
        byte[] payload = json.writeValueAsBytes(MasterDataChangedMqttMessage.of(latest, clock.instant()));
        try {
            publisher.publish(TOPIC, payload, QOS, true);
        } catch (PublishException e) {
            sentOnThisConnection = false;
            log.warn("기준정보 변경 알림 발행 실패({}), {}초 안에 최신 버전으로 다시 보낸다: 버전 {}",
                    e.kind(), checkEvery.toSeconds(), latest);
            return 0;
        }
        sentVersion = latest;
        sentOnThisConnection = true;
        log.info("기준정보 변경 알림 발행: {} version={} (retained)", TOPIC, latest);
        return latest;
    }

    /** 브로커가 받았다고 확인한 마지막 버전(시험·진단용) */
    long sentVersion() {
        return sentVersion;
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
