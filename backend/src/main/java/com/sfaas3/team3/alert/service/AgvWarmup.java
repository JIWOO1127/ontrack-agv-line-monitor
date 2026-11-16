package com.sfaas3.team3.alert.service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 재시작 직후 잘못된 정지 권고를 막는다 (decision D-065).
 *
 * 복구한 AGV는 남은 노드 수를 모른다(DB에 저장하지 않음, D-064). 그대로 판정하면 "쉬는 AGV 없음"으로 권고가 잘못 열린다.
 * 그래서 서버 시작(복구) 뒤 차체 AGV마다 실시간 state를 한 번 받을 때까지 정지 권고 판정을 하지 않는다.
 * 통신 끊김 판정 시간이 지나도 안 온 AGV는 기다리지 않는다(영원히 막히지 않게). 그 AGV는 M8이 곧 통신 끊김으로 바꾼다.
 * start()를 부르지 않으면 처음부터 준비된 상태다(복구 없이 만든 서비스, 단위 테스트).
 */
public class AgvWarmup {

    private final Set<String> bodyAgvIds;
    private final Duration maxWait;
    private final Set<String> waiting = ConcurrentHashMap.newKeySet(); // 싱글톤 빈의 공유 상태 (AGENTS.md §5)
    private volatile Instant deadline; // null = 기다리지 않음

    AgvWarmup(Set<String> bodyAgvIds, Duration maxWait) {
        this.bodyAgvIds = Set.copyOf(bodyAgvIds);
        this.maxWait = maxWait;
    }

    /** 서버 시작(복구) 때 부른다 */
    void start(Instant now) {
        waiting.addAll(bodyAgvIds);
        deadline = now.plus(maxWait);
    }

    /** M8이 이 AGV의 실시간 state를 받았다 (통신 끊김 알림은 여기로 오지 않는다) */
    void received(String agvId) {
        waiting.remove(agvId);
    }

    /** 모든 차체 AGV를 받았거나, 기다릴 수 있는 시간이 지났다 */
    boolean ready(Instant now) {
        Instant until = deadline;
        return until == null || waiting.isEmpty() || !now.isBefore(until);
    }

    /** 아직 한 번도 받지 못한 차체 AGV (로그용) */
    List<String> waiting() {
        return waiting.stream().sorted().toList();
    }

    Duration maxWait() {
        return maxWait;
    }

    boolean started() {
        return deadline != null;
    }

    /** 다 끝나면 다시 기다리지 않는다 */
    void finish() {
        deadline = null;
        waiting.clear();
    }
}
