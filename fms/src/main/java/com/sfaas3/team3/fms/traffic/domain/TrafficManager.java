package com.sfaas3.team3.fms.traffic.domain;

import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * 점유 도메인의 외부 입구. "이 AGV 가 이 경로로 가려 한다"를 받아, 지금 움직여도 되는 앞부분을 돌려준다.
 * task 종류(차체 운반·키트 공급·충전)를 가리지 않는다. 순수 Java.
 *
 * <p>쓰는 쪽(2단계에서 FMS 가 붙인다)이 지켜야 할 흐름
 * <ol>
 *   <li>AGV state 를 받을 때마다 {@link #onReport}(AGV 의 위치 사실을 알린다).</li>
 *   <li>order 를 내보내기 전에 {@link #request}. 돌려받은 {@link Grant#grantedCount()}개의 노드까지만 확정(released)으로
 *       보내고 나머지는 미확정(horizon)으로 둔다. 0 이면 order 를 내보내지 않는다.</li>
 *   <li>{@link #onReport}·{@link #release}·{@link #tick}이 돌려주는 {@link Grant}는 새로 더 확정해도 되는 AGV 들이다.</li>
 *   <li>일이 끝나거나 취소되면 {@link #release}(AGV 가 서 있는 노드의 점유는 남는다).</li>
 * </ol>
 *
 * <p>같은 요청·같은 보고·같은 해제를 두 번 넣어도 결과가 같다.
 */
public interface TrafficManager {

    /**
     * @param grantedCount 경로 앞에서부터 확정해도 되는 노드 수. 0 이면 아무것도 보낼 수 없다(시작 위치를 믿을 수 없음).
     * @param complete     경로 끝까지 모두 허가되었는가
     */
    record Grant(String agvId, String orderKey, int grantedCount, boolean complete) {}

    /**
     * 기다리는 이유(도메인 안의 이름). fms/task 로 나가는 사유 값은 아직 계약에 없으며 이 이름이 곧 그 값이 아니다.
     */
    enum WaitReason {
        /** 가려는 노드를 다른 AGV 가 쥐고 있다(서 있거나 허가받았다). */
        NODE_HELD,
        /** 가려는 구간에 반대 방향 AGV 가 있다. */
        CORRIDOR_OPPOSITE,
        /** 가려는 통제 구역을 다른 AGV 가 쥐고 있다. */
        ZONE_HELD,
        /** 서로 기다리는 순환에 들었다. 자동으로 풀지 않고 알리기만 한다. */
        DEADLOCK_SUSPECTED,
        /** 경로에 모르는 노드가 있거나 이어져 있지 않다. 알 수 없는 것을 정상으로 보지 않는다. */
        UNKNOWN_ROUTE,
        /** 경로의 시작과 AGV 가 보고한 위치가 다르다. */
        POSITION_MISMATCH
    }

    /**
     * @param atNode    AGV 가 서 있는(기다리는) 노드
     * @param blockedBy 막고 있는 AGV 들(모르면 빈 집합)
     * @param since     기다리기 시작한 시각
     */
    record Waiting(String agvId, String orderKey, WaitReason reason, String atNode, Set<String> blockedBy,
            Instant since) {
        public Waiting {
            blockedBy = blockedBy == null ? Set.of() : Set.copyOf(blockedBy);
        }
    }

    /** 이 AGV 가 path 로 가려 한다. path[0] 은 지금 AGV 가 있는 노드여야 한다. 같은 요청을 다시 넣으면 같은 허가를 돌려준다. */
    Grant request(String agvId, String orderKey, List<String> path);

    /** AGV 가 lastNodeId 에 있다고 보고했다. 뒤에 남긴 자원을 놓고, 기다리던 AGV 중 더 갈 수 있게 된 것을 돌려준다. */
    List<Grant> onReport(String agvId, String lastNodeId);

    /**
     * 위치와 함께 state 의 orderId·lastNodeSequenceId 를 알린다. 같은 노드를 두 번 지나는 경로(교차로 재방문)에서 노드 이름만으로는
     * 어느 쪽인지 알 수 없으므로, order 의 sequenceId(노드 i 는 2i)가 맞으면 그것으로 진행 위치를 정한다. 모르면 null.
     * 구현이 따로 쓰지 않으면 이름만으로 판단하는 {@link #onReport(String, String)}와 같다.
     */
    default List<Grant> onReport(String agvId, String lastNodeId, String orderId, Integer lastNodeSequenceId) {
        return onReport(agvId, lastNodeId);
    }

    /** 이 AGV 의 일(order)이 끝났거나 취소되었다. 서 있는 노드의 점유는 남는다. */
    List<Grant> release(String agvId);

    /** 시간이 흘렀다. 기다리는 AGV 를 다시 평가한다. */
    List<Grant> tick();

    /** 지금 기다리는 AGV 전체(짧은 대기 포함). */
    List<Waiting> waiting();

    /** 설정한 임계 시간 이상 기다렸거나 교착 의심인 것만. 밖(OnTrack)에 알릴 후보. */
    List<Waiting> reportableWaiting();

    /** 아무것도 막지 않는 구현: 요청한 경로 전체를 바로 허가한다(기존 동작과 같다). */
    TrafficManager NONE = new TrafficManager() {
        @Override
        public Grant request(String agvId, String orderKey, List<String> path) {
            if (agvId == null || agvId.isBlank() || orderKey == null || orderKey.isBlank()) {
                throw new IllegalArgumentException("agvId·orderKey 가 비었다");
            }
            if (path == null || path.isEmpty() || path.stream().anyMatch(n -> n == null || n.isBlank())) {
                throw new IllegalArgumentException("경로가 비었거나 빈 노드가 있다");
            }
            return new Grant(agvId, orderKey, path.size(), true);
        }

        @Override
        public List<Grant> onReport(String agvId, String lastNodeId) {
            return List.of();
        }

        @Override
        public List<Grant> release(String agvId) {
            return List.of();
        }

        @Override
        public List<Grant> tick() {
            return List.of();
        }

        @Override
        public List<Waiting> waiting() {
            return List.of();
        }

        @Override
        public List<Waiting> reportableWaiting() {
            return List.of();
        }
    };
}
