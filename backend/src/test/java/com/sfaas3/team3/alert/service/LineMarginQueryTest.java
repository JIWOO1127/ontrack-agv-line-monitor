package com.sfaas3.team3.alert.service;

import static com.sfaas3.team3.alert.support.AlertFixtures.T0;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.alert.domain.AlertLevel;
import com.sfaas3.team3.alert.domain.LineMarginSample;
import com.sfaas3.team3.alert.domain.LineStopCause;
import com.sfaas3.team3.alert.domain.MarginState;
import com.sfaas3.team3.alert.dto.LineMarginResponse;
import com.sfaas3.team3.alert.support.InMemoryLineMarginRepository;
import com.sfaas3.team3.common.exception.BusinessException;
import com.sfaas3.team3.common.exception.ErrorCode;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** GET /api/line-margins의 서비스 (T3-100 §4). 기간: from 포함·to 제외, 24시간 이하 */
class LineMarginQueryTest {

    private final InMemoryLineMarginRepository repository = new InMemoryLineMarginRepository();
    private final LineMarginService service = new LineMarginService(repository, Runnable::run);

    private static final String FROM = "2026-11-16T18:00:00+09:00"; // = T0
    private static final String TO = "2026-11-16T18:01:00+09:00";

    private void sample(long second, Integer margin, MarginState state) {
        repository.insert(new LineMarginSample(T0.plusSeconds(second), margin, state, AlertLevel.WARNING,
                LineStopCause.CELL_FULL, 176, 120, 18, 120, 1));
    }

    @Test
    void 기간의_이력을_시각순으로_주고_시각은_KST() {
        sample(5, 56, MarginState.NUMBER);
        sample(0, null, MarginState.CANNOT_CLEAR);
        sample(60, 1, MarginState.NUMBER); // to와 같은 시각: 제외

        List<LineMarginResponse> found = service.findMargins(FROM, TO);

        assertThat(found).extracting(LineMarginResponse::marginS).containsExactly(null, 56);
        assertThat(found.getFirst().marginState()).isEqualTo("CANNOT_CLEAR");
        assertThat(found.get(1).at().toString()).isEqualTo("2026-11-16T18:00:05+09:00");
        assertThat(found.get(1).primaryCause()).isEqualTo("CELL_FULL");
        assertThat(found.get(1).level()).isEqualTo("WARNING");
    }

    @Test
    void Z_표기도_받는다() {
        sample(5, 56, MarginState.NUMBER);

        assertThat(service.findMargins("2026-11-16T09:00:00Z", "2026-11-16T09:01:00Z")).hasSize(1);
    }

    @Test
    void 빈_기간이면_빈_목록() {
        assertThat(service.findMargins(FROM, TO)).isEmpty();
    }

    @Test
    void 같은_요청을_두_번_하면_같은_결과() {
        sample(5, 56, MarginState.NUMBER);

        assertThat(service.findMargins(FROM, TO)).isEqualTo(service.findMargins(FROM, TO));
    }

    @Test
    void 기간이_딱_24시간이면_되고_넘으면_400() {
        assertThat(service.findMargins(FROM, "2026-11-17T18:00:00+09:00")).isEmpty();

        assertValidation(() -> service.findMargins(FROM, "2026-11-17T18:00:01+09:00"), "24시간");
    }

    @Test
    void from이_없거나_형식이_틀리거나_to보다_앞이_아니면_400() {
        for (String[] bad : List.of(new String[] {null, TO}, new String[] {FROM, null}, new String[] {"", TO},
                new String[] {"2026-11-16 18:00:00", TO}, new String[] {"2026-11-16T18:00:00", TO},
                new String[] {TO, FROM}, new String[] {FROM, FROM})) {
            assertThatThrownBy(() -> service.findMargins(bad[0], bad[1])).as(Arrays.toString(bad))
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> assertThat(e.errorCode()).isEqualTo(ErrorCode.VALIDATION_ERROR));
        }
    }

    private static void assertValidation(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String text) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class, e -> {
            assertThat(e.errorCode()).isEqualTo(ErrorCode.VALIDATION_ERROR);
            assertThat(e.getMessage()).contains(text);
        });
    }
}
