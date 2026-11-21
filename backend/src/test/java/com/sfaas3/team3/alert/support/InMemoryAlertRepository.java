package com.sfaas3.team3.alert.support;

import com.sfaas3.team3.alert.domain.Alert;
import com.sfaas3.team3.alert.domain.AlertEventType;
import com.sfaas3.team3.alert.domain.AlertStatus;
import com.sfaas3.team3.alert.repository.AlertRepository;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 경보 저장소의 메모리 가짜(DB 없이 서비스·API를 시험). JdbcAlertRepository와 같은 규칙:
 * 자연키(type, target_kind, target, opened_at)가 같으면 같은 행을 갱신한다(ON CONFLICT).
 */
public class InMemoryAlertRepository implements AlertRepository {

    public record Event(long alertId, AlertEventType type, String actor) {
    }

    private final Map<Long, Alert> rows = new ConcurrentHashMap<>();
    private final List<Event> events = new CopyOnWriteArrayList<>();
    private final AtomicLong ids = new AtomicLong();

    @Override
    public Alert save(Alert alert, AlertEventType eventType, String actor) {
        long id = alert.id() != null ? alert.id() : rows.values().stream()
                .filter(r -> r.key().equals(alert.key()) && r.openedAt().equals(alert.openedAt()))
                .map(Alert::id).findFirst().orElseGet(ids::incrementAndGet);
        Alert saved = alert.withId(id);
        rows.put(id, saved);
        if (eventType != null) {
            events.add(new Event(id, eventType, actor));
        }
        return saved;
    }

    @Override
    public Optional<Alert> findById(long id) {
        return Optional.ofNullable(rows.get(id));
    }

    @Override
    public List<Alert> findActive() {
        return rows.values().stream().filter(Alert::active).toList();
    }

    @Override
    public List<Alert> findRecent(AlertStatus status) {
        List<Alert> result = new ArrayList<>(rows.values().stream()
                .filter(a -> status == null || a.status() == status).toList());
        result.sort(Comparator.comparing(Alert::updatedAt).reversed());
        return result;
    }

    @Override
    public List<Alert> findLineStopRisksOpenedBetween(java.time.Instant from, java.time.Instant to) {
        return rows.values().stream()
                .filter(a -> a.type() == com.sfaas3.team3.alert.domain.AlertType.LINE_STOP_RISK)
                .filter(a -> !a.openedAt().isBefore(from) && a.openedAt().isBefore(to)) // from 포함, to 제외
                .sorted(Comparator.comparing(Alert::openedAt).thenComparing(Alert::id))
                .toList();
    }

    public List<Alert> rows() {
        return List.copyOf(rows.values());
    }

    public List<Event> events() {
        return List.copyOf(events);
    }

    public void clear() {
        rows.clear();
        events.clear();
    }
}
