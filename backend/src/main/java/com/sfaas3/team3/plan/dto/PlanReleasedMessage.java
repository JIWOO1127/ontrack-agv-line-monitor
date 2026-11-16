package com.sfaas3.team3.plan.dto;

import com.sfaas3.team3.plan.domain.PlanLine;
import com.sfaas3.team3.plan.domain.StoredPlan;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * MQTT ontrack/v1/plan/released 본문 (interface.md §3.6). note는 넣지 않는다.
 * 시각은 문자열로 만들어 초(ts는 밀리초까지)를 항상 쓴다. Jackson의 OffsetDateTime 기본 형식은 0초를 빼기 때문이다.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record PlanReleasedMessage(String msgId, String ts, String planId, int version, List<Item> items) {

    private static final ZoneOffset KST = ZoneOffset.ofHours(9);
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX");
    private static final DateTimeFormatter START = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX");

    /**
     * @param plannedStart 최초 업로드 KST 날짜 + CSV 시각, +09:00. 빈 값이면 null
     * @param priority     보통 0, 긴급 1 (JSON 숫자)
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Item(int seq, String spec, int qty, String plannedStart, int priority) {
    }

    /** lines는 어떤 순서든 된다. seq 오름차순으로 넣는다 */
    public static PlanReleasedMessage of(StoredPlan plan, List<PlanLine> lines, Instant ts) {
        LocalDate day = plan.uploadDateKst();
        List<Item> items = lines.stream()
                .sorted(Comparator.comparingInt(PlanLine::seq))
                .map(l -> new Item(l.seq(), l.spec(), l.qty(),
                        l.plannedStart() == null ? null : day.atTime(l.plannedStart()).atOffset(KST).format(START),
                        l.priority().mqttValue()))
                .toList();
        return new PlanReleasedMessage(plan.releaseMsgId().toString(), ts.atOffset(KST).format(TS), plan.planId(),
                plan.version(), items);
    }
}
