package com.sfaas3.team3.tracking.domain;

/**
 * 실적 요약.
 *
 * @param completed 완료 대수 (OUT END까지 온 차량)
 * @param wip       재공 (등록됐지만 아직 완료되지 않은 차량)
 */
public record ProductionSummary(long completed, long wip) {
}
