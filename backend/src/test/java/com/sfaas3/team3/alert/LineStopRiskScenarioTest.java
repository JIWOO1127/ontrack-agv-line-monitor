package com.sfaas3.team3.alert;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.alert.dto.AlertResponse;
import com.sfaas3.team3.alert.repository.MasterDataAlertProvider;
import com.sfaas3.team3.alert.service.AlertService;
import com.sfaas3.team3.alert.service.AlertTrackingListener;
import com.sfaas3.team3.alert.support.InMemoryAlertRepository;
import com.sfaas3.team3.common.realtime.RealtimeChannels;
import com.sfaas3.team3.masterdata.service.MasterDataQueryService;
import com.sfaas3.team3.masterdata.support.FakeMasterDataReader;
import com.sfaas3.team3.tracking.repository.InMemoryCurrentStateStore;
import com.sfaas3.team3.tracking.repository.InMemoryDuplicateFilter;
import com.sfaas3.team3.tracking.repository.TrackingRepository;
import com.sfaas3.team3.tracking.service.TrackingService;
import com.sfaas3.team3.tracking.support.MutableClock;
import com.sfaas3.team3.tracking.support.ScenarioPlayer;
import com.sfaas3.team3.tracking.support.TestMasterData;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * 재생기 장면 파일(docs/design/fixtures/line-stop-risk.jsonl)을 가짜 시계로 재생한다.
 * 실제 M8(TrackingService) → 알림 통로 → M9(AlertService) → /topic/alerts 채널로 보낸 것을 모은다.
 * 기준값·기준정보는 실제 JSON(M7). 브로커·STOMP 전달은 AlertRealtimeTest가 따로 본다.
 * 매초: 그 초의 메시지 → 통신 끊김 확인 → 1초 판정. 기대 시각은 장면 파일 머리말의 표와 같다.
 */
class LineStopRiskScenarioTest {

    static final Path SCENE = Path.of("..", "docs", "design", "fixtures", "line-stop-risk.jsonl");

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-16T01:00:00Z"));
    private final InMemoryCurrentStateStore store = new InMemoryCurrentStateStore();
    private final List<Seen> seen = new ArrayList<>();
    private int now; // 장면 시작 후 몇 초

    /** /topic/alerts로 보낸 정지 권고 하나 */
    private record Seen(int t, String status, String level, Integer marginS, String marginState, String firstCause) {
    }

    private record Change(int t, String status, String level) {
    }

    @Test
    void 장면1_BF가_차고_AGV가_멀면_WARNING_다음_CRITICAL_장면2_회복_10초_유지면_CLEARED() {
        MasterDataAlertProvider provider = new MasterDataAlertProvider(
                new MasterDataQueryService(FakeMasterDataReader.real()), Duration.ofSeconds(10), Set.of("Q-CV1"));
        AlertService alerts = AlertService.create(new InMemoryAlertRepository(), (channel, message) -> {
            if (RealtimeChannels.ALERTS.equals(channel) && message instanceof AlertResponse a
                    && "LINE_STOP_RISK".equals(a.type())) {
                String cause = a.causes().isEmpty() ? null : a.causes().getFirst().code();
                seen.add(new Seen(now, a.status(), a.level(), a.marginS(), a.marginState(), cause));
            }
        }, store, provider.settings(), provider.master(), clock);
        TrackingService tracking = new TrackingService(TestMasterData.basic(), clock, TrackingRepository.NONE,
                List.of(new AlertTrackingListener(Runnable::run, alerts)), store, new InMemoryDuplicateFilter(clock));
        ScenarioPlayer player = ScenarioPlayer.load(SCENE, clock, tracking::handle);

        for (now = 0; now <= player.lastAt(); now++) {
            if (now > 0) {
                clock.advance(Duration.ofSeconds(1));
            }
            player.playSecond(now);
            tracking.checkCommLost();
            alerts.evaluate();
        }

        assertThat(tracking.rejectedCount()).as("M8이 거부한 메시지 없음").isZero();
        assertThat(changes()).containsExactly(
                new Change(10, "OPEN", "WARNING"),   // BF 2/2, 쉬는 AGV는 S1(94초)뿐: 여유 30 − 6 = 24
                new Change(35, "OPEN", "CRITICAL"),  // 여유 30 − 31 = −1
                new Change(40, "OPEN", "WARNING"),   // B03이 대기 장소(18초)로: 여유 88 − 18 = 70
                new Change(62, "CLEARED", "WARNING")); // 52초부터 다시 154 이상 10초 (45초에 세기 시작했지만 50초에 떨어짐)
        assertThat(at(10)).satisfies(s -> {
            assertThat(s.marginS()).isEqualTo(24);
            assertThat(s.firstCause()).isEqualTo("BODY_AGV_SHORTAGE");
        });
        assertThat(at(35).marginS()).isEqualTo(-1);
        assertThat(at(40).marginS()).isEqualTo(70);
        assertThat(seen).filteredOn(s -> s.t() > 62).as("해제 뒤 다시 열리지 않음").isEmpty();
        assertThat(seen).as("이 장면의 여유는 늘 숫자").allSatisfy(s -> assertThat(s.marginState()).isEqualTo("NUMBER"));
    }

    /** 단계나 상태가 바뀐 순간만 (여유 초만 바뀐 것은 뺀다) */
    private List<Change> changes() {
        List<Change> result = new ArrayList<>();
        for (Seen s : seen) {
            Change c = new Change(s.t(), s.status(), s.level());
            if (result.isEmpty() || !result.getLast().status().equals(c.status())
                    || !result.getLast().level().equals(c.level())) {
                result.add(c);
            }
        }
        return result;
    }

    private Seen at(int t) {
        return seen.stream().filter(s -> s.t() == t).reduce((a, b) -> b).orElseThrow();
    }
}
