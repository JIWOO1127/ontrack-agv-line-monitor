package com.sfaas3.team3.alert.dto;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.alert.domain.MarginCalc;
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
    void 무한대면_null() {
        CalcResponse c = CalcResponse.from(new MarginCalc(1, 2, 124, Double.POSITIVE_INFINITY,
                Double.POSITIVE_INFINITY, 40, 40, 0));

        assertThat(c.tBfFullS()).isNull();
        assertThat(c.tFullS()).isNull();
    }
}
