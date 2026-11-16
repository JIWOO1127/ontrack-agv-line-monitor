package com.sfaas3.team3.alert.service;

import static com.sfaas3.team3.alert.support.AlertFixtures.T0;
import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.alert.domain.AlertType;
import com.sfaas3.team3.alert.support.AlertFixtures;
import com.sfaas3.team3.alert.support.InMemoryAlertRepository;
import com.sfaas3.team3.tracking.domain.AgvStatus;
import com.sfaas3.team3.tracking.domain.EquipState;
import com.sfaas3.team3.tracking.domain.EquipmentEvent;
import com.sfaas3.team3.tracking.domain.EquipmentState;
import com.sfaas3.team3.tracking.domain.LineState;
import com.sfaas3.team3.tracking.domain.Vehicle;
import com.sfaas3.team3.tracking.domain.WorkOrderEvent;
import com.sfaas3.team3.tracking.repository.InMemoryCurrentStateStore;
import com.sfaas3.team3.tracking.repository.InMemoryDuplicateFilter;
import com.sfaas3.team3.tracking.repository.TrackingRepository;
import com.sfaas3.team3.tracking.repository.TrackingSnapshot;
import com.sfaas3.team3.tracking.service.TrackingService;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.MutableClock;
import com.sfaas3.team3.tracking.support.TestMasterData;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * M8 알림 통로(TrackingListener, D-044) → 경보. 실제 TrackingService와 같은 현재 상태 저장소를 쓴다.
 * 판정 스레드 대신 바로 실행(Runnable::run)으로 넣어 순서를 고정한다.
 */
class AlertTrackingListenerTest {

    private final MutableClock clock = new MutableClock(T0);
    private final InMemoryCurrentStateStore store = new InMemoryCurrentStateStore();
    private final InMemoryAlertRepository repository = new InMemoryAlertRepository();
    private final List<Object> published = new ArrayList<>();
    private final AlertService alerts = AlertService.create(repository, (c, m) -> published.add(m), store,
            AlertFixtures.settings(), AlertFixtures.master(), clock);
    private final AlertTrackingListener listener = new AlertTrackingListener(Runnable::run, alerts);

    private TrackingService tracking(TrackingRepository repo) {
        return new TrackingService(TestMasterData.basic(), clock, repo, List.of(listener), store,
                new InMemoryDuplicateFilter(clock));
    }

    @Test
    void M8이_받은_FAULT가_알림_통로로_와서_경보가_된다() {
        TrackingService tracking = tracking(TrackingRepository.NONE);
        Messages.Msg fault = new Messages(clock).equipStatus("S2-EQ2", "FAULT").with("alarm_code", "CELL_FAULT");

        tracking.handle(fault.topic(), fault.json());

        assertThat(repository.rows()).singleElement().satisfies(a -> {
            assertThat(a.type()).isEqualTo(AlertType.EQUIP_FAULT);
            assertThat(a.target()).isEqualTo("S2-EQ2");
        });
    }

    @Test
    void M8_재시작_복구_중에는_경보를_만들지_않는다() {
        EquipmentState faulted = EquipmentState.first("S2-EQ2", EquipState.FAULT, null, "CELL_FAULT", T0, T0);
        TrackingService tracking = tracking(new SnapshotRepository(
                new TrackingSnapshot(List.of(faulted), List.of(), List.of(), List.of(), List.of())));

        tracking.restore();

        assertThat(tracking.equipment("S2-EQ2")).isPresent(); // 복구는 됐다
        assertThat(repository.rows()).isEmpty();
        assertThat(published).isEmpty();
    }

    /** 복구할 스냅샷만 돌려주는 저장소 */
    private record SnapshotRepository(TrackingSnapshot snapshot) implements TrackingRepository {
        @Override
        public void saveVehicle(Vehicle vehicle, WorkOrderEvent event) {
        }

        @Override
        public void saveEquipment(EquipmentState state, EquipmentEvent event) {
        }

        @Override
        public void saveLine(LineState state) {
        }

        @Override
        public void saveAgv(AgvStatus status) {
        }

        @Override
        public TrackingSnapshot loadAll() {
            return snapshot;
        }
    }
}
