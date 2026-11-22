package com.sfaas3.team3.alert.service;

import static com.sfaas3.team3.alert.support.AlertFixtures.T0;
import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.alert.domain.AlertMasterData;
import com.sfaas3.team3.alert.support.AlertFixtures;
import com.sfaas3.team3.alert.support.InMemoryAlertRepository;
import com.sfaas3.team3.tracking.repository.InMemoryCurrentStateStore;
import com.sfaas3.team3.tracking.support.MutableClock;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * 기준정보 미등록(빈 기준정보, T3-VVV) 동안 1초 판정(진행 없음·정지 권고·검사 라인)을 돌리지 않는다.
 * 판정을 돌면 결과가 없어도 여유 이력 기록기(LineMarginRecorder)를 매번 부르므로, 부른 횟수로 판정이 돌았는지 본다.
 */
class AlertServiceEmptyMasterTest {

    private final MutableClock clock = new MutableClock(T0.plusSeconds(600));
    private final InMemoryCurrentStateStore store = new InMemoryCurrentStateStore();
    private final AtomicInteger judged = new AtomicInteger();
    private final LineMarginRecorder recorder = (now, calc, level) -> judged.incrementAndGet();

    @Test
    void 미등록이면_evaluate해도_판정하지_않는다() {
        AlertService service = create(AlertMasterData.empty(Set.of()));

        service.evaluate();
        clock.advance(Duration.ofSeconds(1));
        service.evaluate();

        assertThat(judged).hasValue(0);
    }

    @Test
    void 기준정보가_있으면_지금처럼_매번_판정한다() {
        AlertService service = create(AlertFixtures.master());

        service.evaluate();
        clock.advance(Duration.ofSeconds(1));
        service.evaluate();

        assertThat(judged).hasValue(2);
    }

    @Test
    void 미등록에서_reload로_등록되면_다음_판정부터_돈다() {
        AlertService service = create(AlertMasterData.empty(Set.of()));
        service.evaluate();

        service.reload(AlertFixtures.settings(), AlertFixtures.master());
        clock.advance(Duration.ofSeconds(1));
        service.evaluate();

        assertThat(judged).hasValue(1);
    }

    private AlertService create(AlertMasterData master) {
        return AlertService.create(new InMemoryAlertRepository(), (channel, message) -> { }, store,
                AlertFixtures.settings(), master, clock, (zone, kit) -> Optional.empty(), recorder);
    }
}
