package com.sfaas3.team3.plan.dto;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.plan.domain.PlanStatus;
import com.sfaas3.team3.plan.domain.StoredPlan;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** 응답 모양 (docs/design/plan-store.md §3, docs/api/plans.md §2.5·§3). snake_case, 시각은 +09:00 밀리초 */
class PlanResponseJsonTest {

    private final JsonMapper mapper = JsonMapper.builder().build();

    static final StoredPlan RELEASED = new StoredPlan(7, "PLAN-261116-01", 1, PlanStatus.RELEASED,
            "a".repeat(64), 5, 14, Instant.parse("2026-11-16T08:20:03.120456Z"),
            Instant.parse("2026-11-16T08:25:40.002Z"));

    @Test
    void 목록_항목은_계획별_qty_합계를_total로_보내고_진행률은_보내지_않는다() {
        String json = mapper.writeValueAsString(PlanResponse.from(RELEASED));

        assertThat(json).isEqualTo("{\"plan_id\":\"PLAN-261116-01\",\"version\":1,\"status\":\"RELEASED\","
                + "\"row_count\":5,\"total\":14,\"created_at\":\"2026-11-16T17:20:03.12+09:00\","
                + "\"released_at\":\"2026-11-16T17:25:40.002+09:00\"}");
    }

    @Test
    void 목록_바깥_total은_계획_건수다() {
        StoredPlan validated = new StoredPlan(8, "PLAN-261116-02", 1, PlanStatus.VALIDATED, "b".repeat(64), 3, 9,
                Instant.parse("2026-11-16T08:40:12.345Z"), null);

        PlanListResponse list = PlanListResponse.of(List.of(validated, RELEASED));
        String json = mapper.writeValueAsString(list);

        assertThat(list.total()).isEqualTo(2);
        assertThat(json).startsWith("{\"items\":[{\"plan_id\":\"PLAN-261116-02\"").endsWith("],\"total\":2}");
        assertThat(json).contains("\"released_at\":null");
    }

    @Test
    void 빈_목록() {
        assertThat(mapper.writeValueAsString(PlanListResponse.of(List.of()))).isEqualTo("{\"items\":[],\"total\":0}");
    }

    @Test
    void 업로드_응답은_목록_항목에_duplicate를_더한다() {
        String json = mapper.writeValueAsString(PlanUploadResponse.from(RELEASED, true));

        assertThat(json).isEqualTo("{\"plan_id\":\"PLAN-261116-01\",\"version\":1,\"status\":\"RELEASED\","
                + "\"row_count\":5,\"total\":14,\"created_at\":\"2026-11-16T17:20:03.12+09:00\","
                + "\"released_at\":\"2026-11-16T17:25:40.002+09:00\",\"duplicate\":true}");
    }
}
