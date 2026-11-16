package com.sfaas3.team3.plan.domain;

import java.time.LocalTime;

/**
 * 검증을 통과한 계획 행 하나 (CSV 데이터 행 1개).
 *
 * @param row          CSV 행 번호. 헤더 = 1행, 첫 데이터 = 2행 (docs/api/plans.md §2.3)
 * @param plannedStart CSV의 HH:mm:ss(KST 벽시계 시각). 빈 값이면 null. 날짜는 발행할 때 최초 업로드 KST 날짜를 붙인다
 * @param note         저장만 한다. 발행 메시지에는 넣지 않는다
 */
public record PlanLine(int row, int seq, String spec, int qty, LocalTime plannedStart, Priority priority, String note) {
}
