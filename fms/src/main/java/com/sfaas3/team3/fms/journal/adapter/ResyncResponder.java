package com.sfaas3.team3.fms.journal.adapter;

import com.sfaas3.team3.fms.common.JsonSupport;
import com.sfaas3.team3.fms.journal.domain.FmsJournal;
import com.sfaas3.team3.fms.journal.domain.FmsJournal.Entry;
import com.sfaas3.team3.fms.mqtt.MessageBus;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

/**
 * `ontrack/v1/ontrack/resync-request` {msg_id, ts, since} 를 받아, journal 에서 since 이후(같은 시각 포함) 기록을
 * 원래 토픽·원래 payload 그대로 오래된 순으로 다시 보낸다(T3-73). OnTrack 은 msg_id 중복 제거와 revision 규칙으로
 * 두 번 받아도 결과가 같다(D-068).
 *
 * <p>다시 보낼 때는 journal 로 감싸지 않은 원래 bus 를 쓴다(같은 기록이 journal 에 또 쌓이지 않게).
 * 같은 msg_id 는 한 번만 처리한다. 단 journal 읽기가 실패한 요청은 기억하지 않아, 브로커가 다시 주면 다시 해 본다.
 */
public final class ResyncResponder {
    private static final Logger LOG = LoggerFactory.getLogger(ResyncResponder.class);
    public static final String TOPIC = "ontrack/v1/ontrack/resync-request";
    private static final int SEEN_LIMIT = 1_000;

    private final MessageBus raw;
    private final FmsJournal journal;
    private final Set<String> seen = new LinkedHashSet<>();
    private long replayed;
    private long duplicates;
    private long malformed;
    private long failures;

    /** @param raw journal 로 감싸지 않은 bus(다시 보낸 것을 또 남기지 않게) */
    public ResyncResponder(MessageBus raw, FmsJournal journal) {
        this.raw = raw;
        this.journal = journal;
    }

    /** 구독을 등록한다. 브로커 연결 전에 불러도 된다. */
    public void start() {
        raw.subscribe(TOPIC, (t, p) -> onRequest(p));
    }

    synchronized void onRequest(String payload) {
        String msgId;
        Instant since;
        try {
            JsonNode n = JsonSupport.readObject(payload);
            msgId = JsonSupport.text(n, "msg_id");
            OffsetDateTime.parse(JsonSupport.text(n, "ts")); // 형식만 검사한다
            String s = JsonSupport.textOrNull(n, "since");
            since = s == null ? null : OffsetDateTime.parse(s).toInstant();
        } catch (RuntimeException e) { // JSON 아님, 필수 값 없음, 시각 형식 틀림
            malformed++;
            LOG.warn("resync-request malformed: {}", e.getMessage());
            return;
        }
        if (seen.contains(msgId)) {
            duplicates++;
            return;
        }
        List<Entry> entries;
        try {
            entries = journal.since(since);
        } catch (RuntimeException e) { // Redis 끊김 등: 기억하지 않고 넘긴다
            failures++;
            LOG.warn("resync-request {}: journal read failed: {}", msgId, e.toString());
            return;
        }
        remember(msgId);
        for (Entry e : entries) {
            raw.publish(e.topic(), e.payload());
        }
        replayed += entries.size();
        LOG.info("resync-request {} since={}: replayed {}", msgId, since, entries.size());
    }

    private void remember(String msgId) {
        seen.add(msgId);
        if (seen.size() > SEEN_LIMIT) {
            Iterator<String> it = seen.iterator();
            it.next();
            it.remove();
        }
    }

    public synchronized long replayed() {
        return replayed;
    }

    public synchronized long duplicates() {
        return duplicates;
    }

    public synchronized long malformed() {
        return malformed;
    }

    public synchronized long failures() {
        return failures;
    }
}
