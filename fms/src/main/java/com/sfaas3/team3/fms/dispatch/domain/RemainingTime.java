package com.sfaas3.team3.fms.dispatch.domain;

import com.sfaas3.team3.fms.dispatch.domain.Dispatcher.Assignment;
import com.sfaas3.team3.fms.task.domain.TaskStatus;
import java.util.List;
import java.util.OptionalInt;

/**
 * task 의 남은 작업 시간(초). 배정 때의 경로를 기억해 두고, AGV 가 마지막으로 지난 노드와 task 상태로 다시 계산한다.
 * 순수 Java.
 *
 * <p>빈 차로 가는 구간은 무적재 속도, 출발지 → 도착지는 적재 속도로 나눈다(올림).
 * 상태별: ASSIGNED·TO_PICKUP 은 출발지까지 남은 거리 + 전체 운반 구간, LOADING 은 운반 구간 전체,
 * TO_DROPOFF 는 도착지까지 남은 거리, UNLOADING 은 0. 그 밖의 상태(BLOCKED 등)와 경로에 없는 노드는 "모름".
 */
public final class RemainingTime {
    private final List<String> path;
    private final List<Double> offsets;
    private final int pickupIndex;
    private final double emptyMps;
    private final double loadedMps;

    public RemainingTime(Assignment a, double emptyMps, double loadedMps) {
        this.path = a.nodePath();
        this.offsets = a.offsetsM();
        this.pickupIndex = a.pickupIndex();
        this.emptyMps = emptyMps;
        this.loadedMps = loadedMps;
    }

    /** 배정 직후(AGV 는 경로의 첫 노드에 있음)의 남은 시간. */
    public int atAssignment() {
        return seconds(totalToPickup() , carryM());
    }

    /**
     * @param lastNodeId AGV 가 마지막으로 지난 노드(없으면 null)
     * @return 모르면 empty
     */
    public OptionalInt at(TaskStatus status, String lastNodeId) {
        if (offsets.isEmpty()) {
            return OptionalInt.empty();
        }
        switch (status) {
            case UNLOADING:
            case COMPLETED:
                return OptionalInt.of(0);
            case LOADING:
                return OptionalInt.of(seconds(0, carryM()));
            case ASSIGNED:
            case TO_PICKUP: {
                int i = beforePickup(lastNodeId);
                if (i < 0) {
                    return OptionalInt.empty();
                }
                return OptionalInt.of(seconds(offsets.get(pickupIndex) - offsets.get(i), carryM()));
            }
            case TO_DROPOFF: {
                int i = fromPickup(lastNodeId);
                if (i < 0) {
                    return OptionalInt.empty();
                }
                return OptionalInt.of(seconds(0, end() - offsets.get(i)));
            }
            default:
                return OptionalInt.empty();
        }
    }

    /**
     * 차체를 싣고 TO_DROPOFF 로 바뀔 때까지 남은 초(ASSIGNED·TO_PICKUP 만). 출발지까지 남은 거리 ÷ 무적재 속도(올림) + 적재 시간.
     * LOADING 은 적재 경과가 필요해 호출하는 쪽이 계산한다. 모르면 empty.
     */
    public OptionalInt pickupAt(TaskStatus status, String lastNodeId) {
        if (offsets.isEmpty() || (status != TaskStatus.ASSIGNED && status != TaskStatus.TO_PICKUP)) {
            return OptionalInt.empty();
        }
        int i = beforePickup(lastNodeId);
        if (i < 0) {
            return OptionalInt.empty();
        }
        return OptionalInt.of(seconds(offsets.get(pickupIndex) - offsets.get(i), 0) + LOADING_S);
    }

    /** 배정 직후(AGV 는 경로의 첫 노드에 있음)의 픽업까지 남은 초. AGV 위치를 아직 모를 때 쓴다. */
    public int pickupAtAssignment() {
        return seconds(totalToPickup(), 0) + LOADING_S;
    }

    /** 임시, 기준정보 상·하차 30초와 다름. 시뮬레이터 --dwell-sec 기본 5. */
    public static final int LOADING_S = 5;

    /** 출발지까지 가는 구간(0..pickupIndex)에서의 위치. 같은 노드를 돌아서 다시 지나도 앞 구간만 본다. */
    private int beforePickup(String node) {
        int i = node == null ? -1 : path.subList(0, pickupIndex + 1).lastIndexOf(node);
        return i;
    }

    /** 출발지 이후 구간(pickupIndex..끝)에서의 위치. 출발지 앞에서 지난 같은 노드와 헷갈리지 않게 한다. */
    private int fromPickup(String node) {
        if (node == null) {
            return -1;
        }
        int i = path.subList(pickupIndex, path.size()).indexOf(node);
        return i < 0 ? -1 : i + pickupIndex;
    }

    private double end() {
        return offsets.get(offsets.size() - 1);
    }

    private double totalToPickup() {
        return offsets.get(pickupIndex);
    }

    private double carryM() {
        return end() - offsets.get(pickupIndex);
    }

    private int seconds(double emptyM, double loadedM) {
        return (int) Math.ceil(emptyM / emptyMps + loadedM / loadedMps - 1e-9);
    }
}
