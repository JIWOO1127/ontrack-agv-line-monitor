package com.sfaas3.team3.tracking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.LineState;
import com.sfaas3.team3.tracking.domain.Vehicle;
import com.sfaas3.team3.tracking.domain.WorkOrderEvent;
import com.sfaas3.team3.tracking.repository.TrackingRepository;
import com.sfaas3.team3.tracking.repository.TrackingSnapshot;
import com.sfaas3.team3.tracking.service.HandleResult.Status;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.Messages.Msg;
import com.sfaas3.team3.tracking.support.MutableClock;
import com.sfaas3.team3.tracking.support.TestMasterData;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * #6 PR4-b: 상태 지연(수신 시각 − ts)을 handle 이 반영한 상태 메시지에서만 기록한다(D20).
 * 실제 시간을 기다리지 않고 MutableClock 을 앞으로 돌려 지연을 만든다.
 */
class StateLatencyTrackingTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-07T01:00:00Z"));
    private final Messages msg = new Messages(clock);
    private final FailingRepository repository = new FailingRepository();
    private final TrackingService service =
            new TrackingService(TestMasterData.basic(), clock, repository, List.of());

    /** 정상은 아무것도 안 하고, failure 를 넣으면 설비 상태 저장(SQL 자리)에서 그 예외를 던진다 */
    static final class FailingRepository implements TrackingRepository {
        RuntimeException failure;

        @Override
        public void saveVehicle(Vehicle vehicle, WorkOrderEvent event) {
        }

        @Override
        public void saveEquipment(EquipmentState state, EquipmentEvent event) {
            if (failure != null) {
                throw failure;
            }
        }

        @Override
        public void saveLine(LineState state) {
        }

        @Override
        public void saveAgv(AgvStatus status) {
        }

        @Override
        public TrackingSnapshot loadAll() {
            return TrackingSnapshot.empty();
        }
    }

    @Test
    void equipStatusLineStatusAndAgvStateAreRecorded() {
        assertThat(sendAfter(msg.equipStatus("Q-CV1", "RUN"), Duration.ofMillis(300))).isEqualTo(Status.ACCEPTED);
        assertThat(sendAfter(msg.lineStatus("BF", "RUN", 1, 2), Duration.ofMillis(300))).isEqualTo(Status.ACCEPTED);
        assertThat(sendAfter(msg.agvState("AGV-B01", 1), Duration.ofMillis(300))).isEqualTo(Status.ACCEPTED);

        LatencyHistogram.Snapshot s = latency();
        assertThat(s.total()).isEqualTo(3);
        assertThat(s.count(LatencyHistogram.boundLabels().indexOf("0.3"))).isEqualTo(3); // (0.2, 0.3]
        assertThat(s.negative()).isZero();
    }

    @Test
    void sameStatusTwiceIsRecordedOnce() {
        Msg status = msg.equipStatus("Q-CV1", "RUN");
        assertThat(sendAfter(status, Duration.ofMillis(100))).isEqualTo(Status.ACCEPTED);
        assertThat(sendAfter(status, Duration.ofMillis(100))).isEqualTo(Status.DUPLICATE);

        assertThat(latency().total()).isEqualTo(1);
    }

    /** D22: 5초까지 미래인 ts 는 받는다. 지연은 음수이고 첫 칸 + lat_neg 에 들어간다 */
    @Test
    void tsUpToFiveSecondsInFutureIsRecordedAsNegative() {
        Msg future = msg.equipStatus("Q-CV1", "RUN").with("ts", Messages.kst(clock.instant(), Duration.ofSeconds(3)));
        assertThat(sendAfter(future, Duration.ZERO)).isEqualTo(Status.ACCEPTED);

        LatencyHistogram.Snapshot s = latency();
        assertThat(s.total()).isEqualTo(1);
        assertThat(s.negative()).isEqualTo(1);
        assertThat(s.count(0)).isEqualTo(1);
    }

    @Test
    void tsMoreThanFiveSecondsInFutureIsRejectedAndNotRecorded() {
        Msg future = msg.equipStatus("Q-CV1", "RUN").with("ts", Messages.kst(clock.instant(), Duration.ofSeconds(6)));
        assertThat(sendAfter(future, Duration.ZERO)).isEqualTo(Status.REJECTED);

        assertThat(latency().total()).isZero();
    }

    /** D20: 설비 data(DB에 안 씀)와 사건은 넣지 않는다. 거부도 넣지 않는다 */
    @Test
    void dataEventsAndRejectedAreNotRecorded() {
        assertThat(sendAfter(msg.equipData("Q-CV1"), Duration.ofMillis(100))).isEqualTo(Status.ACCEPTED);
        assertThat(sendAfter(msg.equipEvent("S2-EQ1", "judgment"), Duration.ofMillis(100))).isEqualTo(Status.ACCEPTED);
        assertThat(sendAfter(msg.register("PV5-261116-0001", "CARGO"), Duration.ofMillis(100))).isEqualTo(Status.ACCEPTED);
        assertThat(sendAfter(msg.fmsTask("PLAN-261116-01-1-1-L1", "ASSIGNED", 1), Duration.ofMillis(100)))
                .isEqualTo(Status.ACCEPTED);
        assertThat(sendAfter(msg.equipStatus("NO-SUCH-EQ", "RUN"), Duration.ofMillis(100))).isEqualTo(Status.REJECTED);

        assertThat(latency().total()).isZero();
    }

    /** 저장 SQL 이 apply 안에서 실패하면 기록 줄에 닿기 전에 예외로 나간다. 커밋 단계 실패만 기록된다(문서의 한계) */
    @Test
    void saveSqlFailureIsNotRecorded() {
        repository.failure = new DataIntegrityViolationException("value too long");
        Msg status = msg.equipStatus("Q-CV1", "RUN");

        assertThatThrownBy(() -> service.handle(status.topic(), status.json()))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(latency().total()).isZero();
    }

    private Status sendAfter(Msg m, Duration delay) {
        clock.advance(delay);
        return service.handle(m.topic(), m.json()).status();
    }

    private LatencyHistogram.Snapshot latency() {
        return service.stateLatency().snapshot();
    }
}
