package com.sfaas3.team3.alert.domain;

import static com.sfaas3.team3.alert.support.AlertFixtures.T0;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 경보 1건의 가장 위험했던 순간 calc.worst (T3-100, docs/plan/T3-100.md §2).
 * 여유가 더 낮아질 때만 바꾼다. 비움 불가(−∞)가 가장 낮다. 판단 불가·만차 위험 없음은 바꾸지 않는다.
 */
class WorstMomentTest {

    private static final double INF = Double.POSITIVE_INFINITY;
    private static final List<AlertNote> CELL = List.of(new AlertNote(AlertNote.CELL_FULL, "S2 작업 중"));
    private static final List<AlertNote> AGV = List.of(new AlertNote(AlertNote.BODY_AGV_SHORTAGE, "쉬는 AGV 없음"));

    /** 여유가 margin초인 계산 (tFull = margin, tClear = 0) */
    private static MarginCalc number(double margin, LineStopCause cause) {
        return new MarginCalc(1, 2, 124, margin, margin, 0, 0, 0, false, false, cause);
    }

    /** 비움 불가: 올 AGV가 확정적으로 없다 */
    private static MarginCalc cannotClear() {
        return new MarginCalc(2, 2, 124, 52, 52, INF, INF, 0, false, false, LineStopCause.AGV_SHORTAGE);
    }

    /** 판단 불가: 올 AGV가 없는데 모르는 AGV가 섞였다 */
    private static MarginCalc unknown() {
        return new MarginCalc(2, 2, 124, 52, 52, INF, INF, 0, true, false, LineStopCause.UNKNOWN);
    }

    /** 만차 위험 없음: 라인에 차가 없다 */
    private static MarginCalc noRisk() {
        return new MarginCalc(0, 2, 124, INF, INF, 18, 18, 0, false, false, LineStopCause.AGV_SHORTAGE);
    }

    @Test
    void 처음이면_이번_값으로_시작한다_여유는_정수로_내림() {
        WorstMoment w = WorstMoment.next(null, number(-3.4, LineStopCause.CELL_FULL), CELL, T0);

        assertThat(w).isEqualTo(new WorstMoment(-4, LineStopCause.CELL_FULL, CELL, T0));
    }

    @Test
    void 더_낮으면_바꾸고_높거나_같으면_처음_순간을_그대로_둔다() {
        WorstMoment first = WorstMoment.next(null, number(50, LineStopCause.CELL_FULL), CELL, T0);

        WorstMoment lower = WorstMoment.next(first, number(20, LineStopCause.AGV_SHORTAGE), AGV, T0.plusSeconds(1));
        WorstMoment higher = WorstMoment.next(lower, number(80, LineStopCause.CELL_FULL), CELL, T0.plusSeconds(2));
        WorstMoment same = WorstMoment.next(higher, number(20.9, LineStopCause.CELL_FULL), CELL, T0.plusSeconds(3));

        assertThat(lower).isEqualTo(new WorstMoment(20, LineStopCause.AGV_SHORTAGE, AGV, T0.plusSeconds(1)));
        assertThat(higher).isSameAs(lower);
        assertThat(same).isSameAs(lower); // 내림하면 20으로 같다: 먼저 닿은 순간을 남긴다
    }

    @Test
    void 비움_불가가_가장_낮고_한번_닿으면_숫자로_바뀌지_않는다() {
        WorstMoment number = WorstMoment.next(null, number(-500, LineStopCause.CELL_FULL), CELL, T0);

        WorstMoment inf = WorstMoment.next(number, cannotClear(), AGV, T0.plusSeconds(1));
        WorstMoment again = WorstMoment.next(inf, cannotClear(), AGV, T0.plusSeconds(2));
        WorstMoment lowerNumber = WorstMoment.next(again, number(-9999, LineStopCause.CELL_FULL), CELL,
                T0.plusSeconds(3));

        assertThat(inf).isEqualTo(new WorstMoment(null, LineStopCause.AGV_SHORTAGE, AGV, T0.plusSeconds(1)));
        assertThat(again).isSameAs(inf);
        assertThat(lowerNumber).isSameAs(inf);
    }

    @Test
    void 판단_불가와_만차_위험_없음은_바꾸지_않는다() {
        WorstMoment first = WorstMoment.next(null, number(30, LineStopCause.CELL_FULL), CELL, T0);

        assertThat(WorstMoment.next(first, unknown(), AGV, T0.plusSeconds(1))).isSameAs(first);
        assertThat(WorstMoment.next(first, noRisk(), AGV, T0.plusSeconds(2))).isSameAs(first);
        assertThat(WorstMoment.next(null, unknown(), AGV, T0)).isNull(); // 판단 불가로 시작하면 아직 없다
    }

    @Test
    void 같은_입력을_두_번_넣으면_같은_결과() {
        WorstMoment first = WorstMoment.next(null, number(10, LineStopCause.CELL_FULL), CELL, T0);

        assertThat(WorstMoment.next(first, number(5, LineStopCause.CELL_FULL), CELL, T0.plusSeconds(1)))
                .isEqualTo(WorstMoment.next(first, number(5, LineStopCause.CELL_FULL), CELL, T0.plusSeconds(1)));
    }
}
