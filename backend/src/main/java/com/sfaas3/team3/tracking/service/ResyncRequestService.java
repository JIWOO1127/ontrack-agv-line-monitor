package com.sfaas3.team3.tracking.service;

import com.sfaas3.team3.plan.mqtt.MessagePublisher;
import com.sfaas3.team3.tracking.repository.TrackingRepository;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * OnTrack 이 켜질 때 FMS 에 꺼져 있던 동안의 fms/task·fms/assignment 를 다시 달라고 한다(T3-73, interface.md §3.11 제안).
 * {msg_id, ts, since}, since = DB fms_task 의 마지막 ts(없으면 null = FMS 보관분 전부). QoS 1, retained 아님.
 *
 * <p>요청 하나({@link Request}) = msg_id 하나 + since 하나. {@link #prepare()} 때 정하고, {@link #send(Request)} 를 다시 시도해도
 * 바꾸지 않는다. PUBACK 시간 초과면 브로커가 받았을 수도 있어서 같은 msg_id 를 써야 FMS 가 한 번만 처리한다.
 * 다시 받은 메시지는 기존 msg_id 중복 제거와 revision 규칙이 거른다(D-068).
 * <p>since 를 보낼 때가 아니라 준비할 때 읽는 이유(11/20 측정): 구독 뒤에 보내면 그 사이 실시간 메시지가 먼저 저장돼 max(ts) 가
 * 앞으로 밀리고, 꺼져 있던 동안 빠진 기록을 FMS 가 다시 보내지 않는다. 그래서 구독 전·연결이 끊긴 때 준비한다(TrackingRunner).
 * <p>@Transactional 은 붙이지 않는다: 읽기는 SELECT 1건이고, 트랜잭션 안에서 PUBACK(최대 수 초)을 기다리지 않게 한다.
 */
public class ResyncRequestService {
    private static final Logger log = LoggerFactory.getLogger(ResyncRequestService.class);
    public static final String TOPIC = "ontrack/v1/ontrack/resync-request";
    private static final DateTimeFormatter KST = DateTimeFormatter.ISO_OFFSET_DATE_TIME
            .withZone(ZoneId.of("Asia/Seoul"));

    private final TrackingRepository repository;
    private final MessagePublisher publisher;
    private final Clock clock;
    private final JsonMapper mapper = JsonMapper.builder().build();

    /** 보낼 요청 하나. @param since null 이면 FMS 보관분 전부 */
    public record Request(String msgId, Instant since) {
    }

    public ResyncRequestService(TrackingRepository repository, MessagePublisher publisher, Clock clock) {
        this.repository = repository;
        this.publisher = publisher;
        this.clock = clock;
    }

    /** 새 요청을 만든다: 새 msg_id, since = 지금 DB fms_task 의 마지막 ts. */
    public Request prepare() {
        Instant since = repository.lastTaskTs().orElse(null); // SELECT max(ts) FROM fms_task
        return new Request(UUID.randomUUID().toString(), since);
    }

    /** 한 번 보내 본다. @return 브로커가 받았으면 true. 연결 전이거나 실패하면 false(부르는 쪽이 같은 요청으로 다시 시도) */
    public boolean send(Request request) {
        if (!publisher.isConnected()) {
            return false;
        }
        String msgId = request.msgId();
        Instant since = request.since();
        ObjectNode n = mapper.createObjectNode();
        n.put("msg_id", msgId);
        n.put("ts", KST.format(clock.instant()));
        n.put("since", since == null ? null : KST.format(since));
        try {
            publisher.publish(TOPIC, mapper.writeValueAsString(n).getBytes(StandardCharsets.UTF_8), 1, false);
        } catch (RuntimeException e) { // PublishException(NOT_SENT·UNCONFIRMED) 등
            log.warn("resync-request 발행 실패, 다시 시도한다: {}", e.toString());
            return false;
        }
        log.info("resync-request 보냄 msg_id={} since={}", msgId, since);
        return true;
    }
}
