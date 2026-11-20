package com.sfaas3.team3.alert.service;

import com.sfaas3.team3.alert.domain.Alert;
import com.sfaas3.team3.alert.domain.AlertLevel;
import com.sfaas3.team3.alert.domain.AlertNote;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 열려 있는(OPEN·ACKED) 경보 목록. 같은 종류·대상(Key)은 하나뿐이다 (decision D-058).
 * 바꾸는 메서드는 "바뀐 경보"를 돌려주기만 하고 목록에 넣지 않는다. 저장해서 id를 받은 뒤 put()으로 넣는다.
 * 해제된 경보는 목록에서 빠진다(조회는 DB에서).
 */
public class AlertBook {

    // REST(확인)와 판정 스레드가 같이 읽으므로 ConcurrentHashMap (AGENTS.md §5)
    private final Map<Alert.Key, Alert> active = new ConcurrentHashMap<>();

    public Optional<Alert> active(Alert.Key key) {
        return Optional.ofNullable(active.get(key));
    }

    public Optional<Alert> findById(long id) {
        return active.values().stream().filter(a -> a.id() != null && a.id() == id).findFirst();
    }

    public List<Alert> all() {
        return List.copyOf(active.values());
    }

    /** 열려 있지 않으면 새로 열고, 열려 있으면 단계·원인을 갱신한다. 바뀐 것이 없으면 empty */
    public Optional<Alert> ensureOpen(Alert.Key key, AlertLevel level, List<AlertNote> causes, Instant now) {
        return ensureOpen(key, level, causes, List.of(), now);
    }

    /** 조치 제안도 함께 둔다 (AGV 통신 끊김의 현장 확인 안내, T3-61) */
    public Optional<Alert> ensureOpen(Alert.Key key, AlertLevel level, List<AlertNote> causes,
                                      List<AlertNote> actions, Instant now) {
        return ensureOpen(key, level, causes, actions, null, now);
    }

    /** 시작 시각도 둔다(AGV 진행 없음, T3-75). 이미 열려 있으면 시작 시각은 바꾸지 않는다 */
    public Optional<Alert> ensureOpen(Alert.Key key, AlertLevel level, List<AlertNote> causes,
                                      List<AlertNote> actions, Instant sinceAt, Instant now) {
        Alert current = active.get(key);
        if (current == null) {
            return Optional.of(Alert.open(key, level, causes, actions, sinceAt, now));
        }
        Alert next = current.update(level, null, null, causes, actions, now);
        return next == current ? Optional.empty() : Optional.of(next);
    }

    /** 열려 있으면 해제한다. 없으면 empty */
    public Optional<Alert> ensureCleared(Alert.Key key, Instant now) {
        return Optional.ofNullable(active.get(key)).map(a -> a.clear(now));
    }

    /** 저장한 뒤의 경보를 반영한다. 해제됐으면 목록에서 뺀다 */
    public void put(Alert alert) {
        if (alert.active()) {
            active.put(alert.key(), alert);
        } else {
            active.remove(alert.key());
        }
    }

    /** 재시작 복구: DB의 열린 경보를 넣는다 */
    public void restore(List<Alert> alerts) {
        active.clear();
        alerts.forEach(this::put);
    }
}
