package com.sfaas3.team3.tracking.service;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.sfaas3.team3.tracking.domain.MasterData;
import com.sfaas3.team3.tracking.dto.RejectReason;
import com.sfaas3.team3.tracking.service.HandleResult.Status;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.Messages.Msg;
import com.sfaas3.team3.tracking.support.MutableClock;
import com.sfaas3.team3.tracking.support.TestMasterData;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/**
 * 기준정보 미등록(빈 기준정보, T3-VVV) 동안 모르는 ID 거부는 메시지마다 WARN을 남기지 않고 요약만 남긴다.
 * 기준정보가 있으면 지금처럼 거부마다 WARN 한 줄이다(설정 꺼짐 = 지금과 같음).
 */
class UnregisteredRejectLogTest {

    private static final MasterData EMPTY =
            new MasterData(Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), List.of(), Duration.ofSeconds(5));

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-22T01:00:00Z"));
    private final Messages msg = new Messages(clock);
    private final Logger logger = (Logger) LoggerFactory.getLogger(TrackingService.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

    @BeforeEach
    void attach() {
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void detach() {
        logger.detachAppender(logs);
    }

    @Test
    void 미등록이면_모르는_ID_100건에_WARN은_처음_한_줄이고_개수는_100이다() {
        TrackingService service = new TrackingService(EMPTY, clock);

        for (int i = 0; i < 100; i++) {
            assertThat(handle(service, msg.equipStatus("S2-EQ1", "RUN")).status()).isEqualTo(Status.REJECTED);
        }

        assertThat(warns()).hasSize(1);
        assertThat(warns().getFirst().getFormattedMessage()).contains("기준정보 미등록");
        assertThat(service.rejectedCount(RejectReason.UNKNOWN_ID)).isEqualTo(100); // 개수 집계는 그대로
    }

    @Test
    void 미등록이면_60초마다_요약_한_줄을_남긴다() {
        TrackingService service = new TrackingService(EMPTY, clock);

        handle(service, msg.equipStatus("S2-EQ1", "RUN")); // 시작 1줄
        for (int i = 0; i < 59; i++) {
            clock.advance(Duration.ofSeconds(1));
            handle(service, msg.equipStatus("S2-EQ1", "RUN"));
        }
        assertThat(warns()).hasSize(1); // 59초: 아직 요약 없음 (0초~60초 메시지 61건이 요약된다)

        clock.advance(Duration.ofSeconds(1));
        handle(service, msg.equipStatus("S2-EQ1", "RUN"));

        assertThat(warns()).hasSize(2);
        assertThat(warns().get(1).getFormattedMessage()).contains("61건").contains("ontrack/v1/equip/S2-EQ1/status");
    }

    @Test
    void 등록되면_남은_건수를_한_줄_남기고_다시_거부마다_WARN이다() {
        TrackingService service = new TrackingService(EMPTY, clock);
        handle(service, msg.equipStatus("S2-EQ1", "RUN"));
        handle(service, msg.equipStatus("S2-EQ1", "RUN"));

        service.reloadMasterData(TestMasterData.basic());
        assertThat(warns()).hasSize(1);
        assertThat(infos()).anyMatch(m -> m.contains("미등록 동안") && m.contains("2건"));

        handle(service, msg.equipStatus("NOPE-EQ", "RUN"));
        handle(service, msg.equipStatus("NOPE-EQ", "RUN"));
        assertThat(warns()).hasSize(3); // 등록 뒤 모르는 ID는 지금처럼 건마다
    }

    @Test
    void 기준정보가_있으면_지금처럼_거부마다_WARN이다() {
        TrackingService service = new TrackingService(TestMasterData.basic(), clock);

        for (int i = 0; i < 3; i++) {
            handle(service, msg.equipStatus("NOPE-EQ", "RUN"));
        }

        assertThat(warns()).hasSize(3);
        assertThat(warns()).allMatch(e -> e.getFormattedMessage().startsWith("메시지 거부"));
    }

    private HandleResult handle(TrackingService service, Msg m) {
        return service.handle(m.topic(), m.json());
    }

    private List<ILoggingEvent> warns() {
        return logs.list.stream().filter(e -> e.getLevel() == Level.WARN).toList();
    }

    private List<String> infos() {
        return logs.list.stream().filter(e -> e.getLevel() == Level.INFO).map(ILoggingEvent::getFormattedMessage).toList();
    }
}
