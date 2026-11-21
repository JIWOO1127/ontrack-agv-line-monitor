package com.sfaas3.team3.alert.dto;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.alert.domain.AlertNote;
import com.sfaas3.team3.alert.domain.LineStopCause;
import com.sfaas3.team3.alert.domain.MarginCalc;
import com.sfaas3.team3.alert.domain.WorstMoment;
import java.time.Instant;
import java.util.List;
import com.sfaas3.team3.alert.dto.AlertResponse.CalcResponse;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** 정지 권고 calc 응답 (docs/api/alerts.md). t_bf_full_s는 T3-87 3번에서 추가 */
class CalcResponseTest {

    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void BF_꽉_참_시점과_입고_차단_시점을_따로_보낸다() {
        CalcResponse c = CalcResponse.from(new MarginCalc(1, 2, 124, 52, 176, 40, 40, 0));

        assertThat(c.tBfFullS()).isEqualTo(52);
        assertThat(c.tFullS()).isEqualTo(176);
        assertThat(json.writeValueAsString(c)).contains("\"t_bf_full_s\":52", "\"t_full_s\":176");
    }

    @Test
    void 결정_원인을_primary_cause로_보내고_없으면_null() { // T3-100
        CalcResponse withCause = CalcResponse.from(new MarginCalc(1, 2, 124, 52, 176, 120, 18, 120, false, false,
                LineStopCause.CELL_FULL));
        CalcResponse none = CalcResponse.from(new MarginCalc(1, 2, 124, 52, 176, 0, 0, 0));

        assertThat(json.writeValueAsString(withCause)).contains("\"primary_cause\":\"CELL_FULL\"");
        assertThat(json.writeValueAsString(none)).contains("\"primary_cause\":null");
    }

    @Test
    void 가장_위험했던_순간을_worst로_보내고_시각은_KST() { // T3-100
        WorstMoment w = new WorstMoment(null, LineStopCause.AGV_STALLED,
                List.of(new AlertNote(AlertNote.BODY_AGV_SHORTAGE, "쉬는 차체 AGV 없음")),
                Instant.parse("2026-11-21T01:02:03Z"));
        CalcResponse c = CalcResponse.from(new MarginCalc(2, 2, 124, 52, 52, Double.POSITIVE_INFINITY,
                Double.POSITIVE_INFINITY, 0, false, false, LineStopCause.AGV_STALLED, w));

        assertThat(json.writeValueAsString(c)).contains("\"worst\":{\"margin_s\":null,\"primary_cause\":\"AGV_STALLED\","
                + "\"causes\":[{\"code\":\"BODY_AGV_SHORTAGE\",\"message\":\"쉬는 차체 AGV 없음\"}],"
                + "\"at\":\"2026-11-21T10:02:03+09:00\"}");
        assertThat(json.writeValueAsString(CalcResponse.from(new MarginCalc(1, 2, 124, 52, 176, 0, 0, 0))))
                .contains("\"worst\":null");
    }

    @Test
    void 무한대면_null() {
        CalcResponse c = CalcResponse.from(new MarginCalc(1, 2, 124, Double.POSITIVE_INFINITY,
                Double.POSITIVE_INFINITY, 40, 40, 0));

        assertThat(c.tBfFullS()).isNull();
        assertThat(c.tFullS()).isNull();
    }
}
