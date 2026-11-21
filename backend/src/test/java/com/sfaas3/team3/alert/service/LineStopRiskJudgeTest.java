package com.sfaas3.team3.alert.service;

import static com.sfaas3.team3.alert.support.AlertFixtures.T0;
import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.alert.domain.Alert;
import com.sfaas3.team3.alert.domain.AlertLevel;
import com.sfaas3.team3.alert.domain.AlertNote;
import com.sfaas3.team3.alert.domain.AlertStatus;
import com.sfaas3.team3.alert.domain.LineStopCause;
import com.sfaas3.team3.alert.domain.MarginCalc;
import com.sfaas3.team3.alert.domain.MarginState;
import com.sfaas3.team3.alert.domain.WorstMoment;
import com.sfaas3.team3.alert.support.AlertFixtures;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * 정지 권고 단계·해제 (계약 §4, decision D-057). 기준: 주의 124, 정지 권고 0, 해제 154, 해제 유지 10초.
 * AlertBook으로 "지금 열린 권고"를 들고 있으면서 1초마다 판정하는 것을 흉내 낸다.
 */
class LineStopRiskJudgeTest {

    private final LineStopRiskJudge judge = new LineStopRiskJudge(AlertFixtures.settings(), "BF");
    private final AlertBook book = new AlertBook();
    private long nextId = 1;

    /** 여유가 margin초가 되는 계산 결과 */
    private static MarginResult margin(double margin) {
        return new MarginResult(new MarginCalc(1, 2, 124, margin, margin, 0, 0, 0), List.of(), List.of());
    }

    /** 1초 판정 한 번: 바뀐 것이 있으면 저장한 것처럼 id를 붙여 book에 넣고 저장된 값을 돌려준다 */
    private Optional<Alert> tick(long second, double marginS) {
        return tick(second, margin(marginS), false);
    }

    private Optional<Alert> tick(long second, MarginResult result, boolean blocked) {
        Alert current = book.active(judge.key()).orElse(null);
        Optional<Alert> saved = judge.judge(current, result, blocked, T0.plusSeconds(second))
                .map(a -> a.id() == null ? a.withId(nextId++) : a);
        saved.ifPresent(book::put);
        return saved;
    }

    @Test
    void 여유_125초는_정상_123초는_WARNING_마이너스_1초는_CRITICAL() {
        assertThat(tick(0, 125)).isEmpty();

        Alert warning = tick(1, 123).orElseThrow();
        assertThat(warning.level()).isEqualTo(AlertLevel.WARNING);
        assertThat(warning.status()).isEqualTo(AlertStatus.OPEN);
        assertThat(warning.marginS()).isEqualTo(123);

        Alert critical = tick(2, -1).orElseThrow();
        assertThat(critical.level()).isEqualTo(AlertLevel.CRITICAL);
        assertThat(critical.id()).isEqualTo(warning.id()); // 새로 만들지 않고 같은 권고를 갱신
    }

    @Test
    void 해제_기준_이상이_9초면_유지_10초면_해제() {
        tick(0, 100);

        for (int s = 1; s <= 10; s++) { // 1~10초: 154초 이상 (여유 초 갱신은 나가도 해제는 아니다)
            assertThat(tick(s, 154).filter(a -> a.status() == AlertStatus.CLEARED)).as("%d초", s).isEmpty();
        }
        // 1초부터 셌으므로 10초째(=1+9)까지는 유지, 11초(=1+10)에 해제
        Alert cleared = tick(11, 160).orElseThrow();
        assertThat(cleared.status()).isEqualTo(AlertStatus.CLEARED);
        assertThat(cleared.clearedAt()).isEqualTo(T0.plusSeconds(11));
        assertThat(book.active(judge.key())).isEmpty();
    }

    @Test
    void 해제를_기다리다_153초로_떨어지면_처음부터_다시_센다() {
        tick(0, 100);
        for (int s = 1; s <= 8; s++) {
            tick(s, 154);
        }
        tick(9, 153); // 떨어짐: 다시 셈
        for (int s = 10; s <= 19; s++) {
            assertThat(tick(s, 154).filter(a -> a.status() == AlertStatus.CLEARED)).as("%d초", s).isEmpty();
        }
        assertThat(tick(20, 154).orElseThrow().status()).isEqualTo(AlertStatus.CLEARED); // 10초부터 10초
    }

    @Test
    void 주의_기준과_해제_기준_사이에서는_단계를_그대로_둔다() {
        tick(0, -5); // CRITICAL
        Optional<Alert> between = tick(1, 140);

        assertThat(book.active(judge.key()).orElseThrow().level()).isEqualTo(AlertLevel.CRITICAL);
        assertThat(between.orElseThrow().marginS()).isEqualTo(140); // 여유 초는 갱신
    }

    @Test
    void 같은_계산이_두_번_오면_두_번째는_보낼_것이_없다() {
        tick(0, 100);

        assertThat(tick(1, 100)).isEmpty();
        assertThat(book.all()).hasSize(1);
    }

    @Test
    void 무한대_여유는_CRITICAL이고_margin_s는_null() {
        MarginResult noAgv = new MarginResult(
                new MarginCalc(1, 2, 124, 52, 176, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, 0),
                List.of(), List.of());

        Alert alert = tick(0, noAgv, false).orElseThrow();

        assertThat(alert.level()).isEqualTo(AlertLevel.CRITICAL);
        assertThat(alert.marginS()).isNull();
    }

    @Test
    void 확인한_WARNING이_CRITICAL로_오르면_다시_OPEN이고_확인_기록을_비운다() {
        Alert warning = tick(0, 100).orElseThrow();
        book.put(warning.acknowledge("12345678", T0.plusSeconds(1)));

        Alert critical = tick(2, -1).orElseThrow();

        assertThat(critical.status()).isEqualTo(AlertStatus.OPEN);
        assertThat(critical.ackedBy()).isNull();
    }

    @Test
    void 라인이_막히면_권고를_해제한다() {
        tick(0, -1);

        Alert cleared = tick(1, margin(-1), true).orElseThrow();

        assertThat(cleared.status()).isEqualTo(AlertStatus.CLEARED);
        assertThat(tick(2, margin(-1), true)).isEmpty(); // 막힌 동안 다시 열지 않는다
    }

    @Test
    void 계산할_수_없으면_아무것도_바꾸지_않는다() {
        tick(0, 100);

        assertThat(tick(1, null, false)).isEmpty();
        assertThat(book.active(judge.key())).isPresent();
    }

    @Test
    void 처음_열_때_정상_범위면_열지_않는다() {
        assertThat(tick(0, 124)).isEmpty(); // 124는 "124 미만"이 아니다
        assertThat(judge.judge(null, margin(500), false, Instant.now())).isEmpty();
    }

    // ---- 판단 불가 UNKNOWN (T3-87 4번). 자료가 빠졌다는 이유만으로 낮추거나 해제하지 않는다 ----

    private static final double INF = Double.POSITIVE_INFINITY;

    /** AGV 쪽을 몰라 BF 비움 시간을 계산하지 못함 (t_full 52초) */
    private static MarginResult unknown() {
        return new MarginResult(new MarginCalc(2, 2, 124, 52, 52, INF, INF, 0, true), List.of(), List.of());
    }

    /** BF를 비울 수 없음이 확정 (AGV 모두 작업 중) */
    private static MarginResult cannotClear() {
        return new MarginResult(new MarginCalc(2, 2, 124, 52, 52, INF, INF, 0, false), List.of(), List.of());
    }

    @Test
    void 처음부터_UNKNOWN이면_WARNING으로_열고_여유는_null() {
        Alert opened = tick(0, unknown(), false).orElseThrow();

        assertThat(opened.level()).isEqualTo(AlertLevel.WARNING); // 근거 없이 정지를 권하지 않는다
        assertThat(opened.marginS()).isNull();
        assertThat(opened.calc().state()).isEqualTo(MarginState.UNKNOWN);
    }

    @Test
    void CRITICAL이었으면_UNKNOWN이_돼도_CRITICAL을_유지한다() {
        assertThat(tick(0, cannotClear(), false).orElseThrow().level()).isEqualTo(AlertLevel.CRITICAL);

        Alert held = tick(1, unknown(), false).orElseThrow(); // 여유 상태가 바뀌어 다시 보낸다

        assertThat(held.level()).isEqualTo(AlertLevel.CRITICAL);
        assertThat(held.calc().state()).isEqualTo(MarginState.UNKNOWN);
        assertThat(held.status()).isEqualTo(AlertStatus.OPEN);
    }

    @Test
    void 숫자로_CRITICAL이었어도_UNKNOWN이면_유지한다() {
        tick(0, -10);

        assertThat(tick(1, unknown(), false).orElseThrow().level()).isEqualTo(AlertLevel.CRITICAL);
    }

    @Test
    void WARNING에서_UNKNOWN이면_WARNING_그다음_비울_수_없음이_확정되면_CRITICAL() {
        tick(0, 100);
        assertThat(tick(1, unknown(), false).orElseThrow().level()).isEqualTo(AlertLevel.WARNING);

        assertThat(tick(2, cannotClear(), false).orElseThrow().level()).isEqualTo(AlertLevel.CRITICAL);
    }

    @Test
    void UNKNOWN인_동안은_해제하지_않고_해제_대기도_처음부터_다시_센다() {
        tick(0, 100);
        for (int s = 1; s <= 9; s++) {
            tick(s, 200); // 해제 기준 이상 9초
        }
        tick(10, unknown(), false); // 모름: 해제 대기를 끊는다
        for (int s = 11; s <= 20; s++) {
            tick(s, 200);
            assertThat(book.active(judge.key())).as("%d초", s).isPresent();
        }
        Alert cleared = tick(21, 200).orElseThrow(); // 모름 뒤 유효 데이터로 해제 기준 10초를 다시 채움

        assertThat(cleared.status()).isEqualTo(AlertStatus.CLEARED);
    }

    // ---- 가장 위험했던 순간 calc.worst (T3-100) ----

    private static WorstMoment worst(Optional<Alert> saved) {
        return saved.orElseThrow().calc().worst();
    }

    /** 결정 원인과 원인 줄이 있는 여유 margin초 */
    private static MarginResult margin(double margin, LineStopCause cause) {
        AlertNote note = new AlertNote(cause == LineStopCause.CELL_FULL ? AlertNote.CELL_FULL
                : AlertNote.BODY_AGV_SHORTAGE, cause.name());
        return new MarginResult(new MarginCalc(1, 2, 124, margin, margin, 0, 0, 0, false, false, cause),
                List.of(note), List.of());
    }

    @Test
    void 열면_가장_위험했던_순간을_그때_값으로_시작한다() {
        WorstMoment w = worst(tick(0, margin(100, LineStopCause.CELL_FULL), false));

        assertThat(w.marginS()).isEqualTo(100);
        assertThat(w.primaryCause()).isEqualTo(LineStopCause.CELL_FULL);
        assertThat(w.causes()).extracting(AlertNote::code).containsExactly(AlertNote.CELL_FULL);
        assertThat(w.at()).isEqualTo(T0);
    }

    @Test
    void 여유가_더_낮아질_때만_바꾸고_다시_올라가도_남는다() {
        tick(0, margin(100, LineStopCause.CELL_FULL), false);
        tick(1, margin(-20, LineStopCause.AGV_SHORTAGE), false);

        WorstMoment w = worst(tick(2, margin(60, LineStopCause.CELL_FULL), false));

        assertThat(w.marginS()).isEqualTo(-20);
        assertThat(w.primaryCause()).isEqualTo(LineStopCause.AGV_SHORTAGE);
        assertThat(w.at()).isEqualTo(T0.plusSeconds(1));
    }

    @Test
    void 비움_불가는_어떤_숫자보다_낮다() {
        tick(0, margin(-500, LineStopCause.CELL_FULL), false);
        tick(1, cannotClear(), false);

        WorstMoment w = worst(tick(2, margin(-9000, LineStopCause.CELL_FULL), false));

        assertThat(w.marginS()).isNull(); // null = 비움 불가
        assertThat(w.at()).isEqualTo(T0.plusSeconds(1));
    }

    @Test
    void 판단_불가는_worst를_바꾸지_않고_판단_불가로_열면_worst가_없다() {
        tick(0, margin(30, LineStopCause.CELL_FULL), false);
        assertThat(worst(tick(1, unknown(), false)).marginS()).isEqualTo(30);

        LineStopRiskJudge other = new LineStopRiskJudge(AlertFixtures.settings(), "BF");
        assertThat(other.judge(null, unknown(), false, T0).orElseThrow().calc().worst()).isNull();
    }

    @Test
    void 해제된_경보에도_worst가_남는다() {
        tick(0, margin(10, LineStopCause.CELL_FULL), false);
        Alert cleared = null;
        for (int s = 1; s <= 11; s++) {
            cleared = tick(s, 200).orElse(cleared);
        }

        assertThat(cleared.status()).isEqualTo(AlertStatus.CLEARED);
        assertThat(cleared.calc().worst().marginS()).isEqualTo(10);
        assertThat(cleared.calc().worst().at()).isEqualTo(T0);
    }

    @Test
    void 여유와_원인_줄이_같아도_결정_원인이_바뀌면_갱신한다() {
        AlertNote same = new AlertNote(AlertNote.BODY_AGV_SHORTAGE, "같은 문구");
        tick(0, new MarginResult(new MarginCalc(1, 2, 124, 50, 50, 0, 0, 0, false, false,
                LineStopCause.AGV_SHORTAGE), List.of(same), List.of()), false);

        Optional<Alert> next = tick(1, new MarginResult(new MarginCalc(1, 2, 124, 50, 50, 0, 0, 0, false, false,
                LineStopCause.AGV_STALLED), List.of(same), List.of()), false);

        assertThat(next).isPresent(); // 안 바뀐 것으로 보면 저장·전송이 빠진다
        assertThat(next.get().calc().primaryCause()).isEqualTo(LineStopCause.AGV_STALLED);
    }

    @Test
    void UNKNOWN이_오래_이어져도_해제하지_않는다() {
        tick(0, unknown(), false);
        for (int s = 1; s <= 60; s++) {
            tick(s, unknown(), false);
        }

        assertThat(book.active(judge.key())).isPresent();
    }
}
