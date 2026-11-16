package com.sfaas3.team3.fms.masterdata.domain;

import java.util.Objects;

/**
 * 방향 있는 간선. network 가 null 이면 모든 통로망에서 쓸 수 있다.
 * (기준정보 `edges` 시트의 실제 컬럼은 아직 받지 못했다 — 로더가 생기면 이 모델로 변환한다.)
 */
public record Edge(String from, String to, double lengthM, String network) {
    public Edge {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        if (!(lengthM >= 0) || Double.isInfinite(lengthM)) {
            throw new IllegalArgumentException("lengthM >= 0 이어야 한다: " + lengthM);
        }
    }
}
