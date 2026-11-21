package com.sfaas3.team3.fms.park.domain;

import com.sfaas3.team3.fms.masterdata.domain.MasterData.AgvType;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * T3-92: 일 없는 AGV 를 자기 대기 자리로 보낼 "때"를 정한다. 순수 Java, 시각은 인자로 받는다.
 *
 * <p>"보내도 되는 상태인가"(일·충전·재배정 없음 등)는 핸들러가 판단해 {@link #due}에 알려 준다. 이 클래스는
 * 그 상태가 끊기지 않고 대기 시간 이상 이어졌는지만 본다. 한 번이라도 아니라고 하면 처음부터 다시 잰다.
 */
public final class ParkPolicy {
    private final Duration waitBeforeReturn;
    private final Map<String, String> homeNodeOfAgv;
    private final Map<String, AgvType> typeOfAgv;
    /** AGV → 조건을 만족하기 시작한 시각. 핸들러가 synchronized 지만 공유 상태 규칙(AGENTS.md §5)대로 둔다. */
    private final Map<String, Instant> eligibleSince = new ConcurrentHashMap<>();

    /**
     * @param waitBeforeReturn 일 없이 멈춘 상태가 이만큼 이어지면 복귀(운영 기준 "대기 자리 복귀 대기 시간")
     * @param homeNodeOfAgv    AGV → 대기 자리 노드(agvs.home_station 의 노드). 없는 AGV 는 복귀하지 않는다
     * @param typeOfAgv        AGV → 종류. 복귀 중 AGV 를 새 task 에 쓰려고 취소할 때 같은 종류만 고른다
     */
    public ParkPolicy(Duration waitBeforeReturn, Map<String, String> homeNodeOfAgv, Map<String, AgvType> typeOfAgv) {
        if (waitBeforeReturn == null || waitBeforeReturn.isNegative()) {
            throw new IllegalArgumentException("복귀 대기 시간은 0 이상이어야 한다: " + waitBeforeReturn);
        }
        this.waitBeforeReturn = waitBeforeReturn;
        this.homeNodeOfAgv = Map.copyOf(homeNodeOfAgv);
        this.typeOfAgv = Map.copyOf(typeOfAgv);
    }

    public Optional<String> homeOf(String agvId) {
        return Optional.ofNullable(homeNodeOfAgv.get(agvId));
    }

    public Optional<AgvType> typeOf(String agvId) {
        return Optional.ofNullable(typeOfAgv.get(agvId));
    }

    /**
     * 이번 판단 결과를 알리고, 보낼 때가 됐는지 받는다.
     *
     * @param eligible 지금 보내도 되는 상태인가. false 면 재던 시간을 지운다
     * @return 보내도 되는 상태가 대기 시간 이상 이어졌으면 true
     */
    public boolean due(String agvId, boolean eligible, Instant now) {
        if (!eligible) {
            eligibleSince.remove(agvId);
            return false;
        }
        Instant since = eligibleSince.computeIfAbsent(agvId, k -> now);
        return !now.isBefore(since.plus(waitBeforeReturn));
    }

    /** order 를 보냈다: 재던 시간을 지운다(다음 판단은 처음부터). */
    public void sent(String agvId) {
        eligibleSince.remove(agvId);
    }
}
