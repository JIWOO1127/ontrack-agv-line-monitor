package com.sfaas3.team3.fms.journal.adapter;

import com.sfaas3.team3.fms.journal.domain.FmsJournal;
import io.lettuce.core.ClientOptions;
import io.lettuce.core.Range;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.StreamMessage;
import io.lettuce.core.XAddArgs;
import io.lettuce.core.XTrimArgs;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Redis Stream 보관소(T3-73). 키 `fms:journal`, 기록마다 필드 topic·payload·ts(FMS 시계, epoch ms).
 * <ul>
 *   <li>append: XADD (MAXLEN ~ 200000 상한).
 *   <li>since: Stream ID 는 Redis 서버 시계로 붙으므로, since − 60초부터 XRANGE 로 읽고 저장한 ts 로 거른다.
 *   <li>trim: XTRIM MINID (before 의 밀리초). FMS 와 Redis 가 같은 PC 에서 돈다고 가정한다(시계 차이 무시).
 * </ul>
 * Redis 가 없거나 끊기면 곧바로 예외를 던진다(명령 1초 제한, 끊긴 동안 명령을 쌓지 않음). 부르는 쪽(JournalingMessageBus)이
 * 잡고 발행은 계속한다. 연결은 처음 쓸 때 만들고, 실패하면 다음 호출 때 다시 해 본다.
 */
public final class RedisStreamJournal implements FmsJournal, AutoCloseable {
    static final String KEY = "fms:journal";
    static final long MAX_LEN = 200_000;
    static final Duration COMMAND_TIMEOUT = Duration.ofSeconds(1);
    static final long ID_SLACK_MS = 60_000; // Redis 시계와 FMS 시계 차이 여유

    private final RedisClient client;
    private StatefulRedisConnection<String, String> connection;

    public RedisStreamJournal(String redisUrl) {
        RedisURI uri = RedisURI.create(redisUrl);
        uri.setTimeout(COMMAND_TIMEOUT); // 기본 60초면 Redis 가 멈췄을 때 배차 스레드가 오래 막힌다
        this.client = RedisClient.create(uri);
        client.setOptions(ClientOptions.builder()
                .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS) // 끊긴 동안 쌓지 말고 바로 실패
                .build());
    }

    private synchronized RedisCommands<String, String> redis() {
        if (connection == null || !connection.isOpen()) {
            connection = client.connect(); // 실패하면 RedisConnectionException(RuntimeException)
        }
        return connection.sync();
    }

    @Override
    public void append(String topic, String payload, Instant ts) {
        redis().xadd(KEY, XAddArgs.Builder.maxlen(MAX_LEN).approximateTrimming(),
                Map.of("topic", topic, "payload", payload, "ts", Long.toString(ts.toEpochMilli())));
    }

    @Override
    public List<Entry> since(Instant since) {
        // 저장한 ts 는 밀리초라, since 를 밀리초로 내려 비교한다(같은 밀리초 기록을 빠뜨리지 않게. 한 번 더 가는 것은 괜찮다)
        Instant from = since == null ? null : since.truncatedTo(ChronoUnit.MILLIS);
        Range<String> range = since == null ? Range.create("-", "+")
                : Range.create(Math.max(0, since.toEpochMilli() - ID_SLACK_MS) + "-0", "+");
        List<Entry> out = new ArrayList<>();
        for (StreamMessage<String, String> m : redis().xrange(KEY, range)) {
            Map<String, String> b = m.getBody();
            Instant ts = Instant.ofEpochMilli(Long.parseLong(b.get("ts")));
            if (from == null || !ts.isBefore(from)) {
                out.add(new Entry(b.get("topic"), b.get("payload"), ts));
            }
        }
        return out;
    }

    @Override
    public void trim(Instant before) {
        redis().xtrim(KEY, XTrimArgs.Builder.minId(before.toEpochMilli() + "-0"));
    }

    @Override
    public synchronized void close() {
        if (connection != null) {
            connection.close();
        }
        client.shutdown();
    }
}
