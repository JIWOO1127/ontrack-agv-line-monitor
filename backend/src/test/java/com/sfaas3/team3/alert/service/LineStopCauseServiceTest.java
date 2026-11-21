package com.sfaas3.team3.alert.service;

import static com.sfaas3.team3.alert.support.AlertFixtures.T0;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sfaas3.team3.alert.domain.Alert;
import com.sfaas3.team3.alert.domain.AlertEventType;
import com.sfaas3.team3.alert.domain.AlertLevel;
import com.sfaas3.team3.alert.domain.AlertNote;
import com.sfaas3.team3.alert.domain.AlertType;
import com.sfaas3.team3.alert.domain.LineStopCause;
import com.sfaas3.team3.alert.domain.MarginCalc;
import com.sfaas3.team3.alert.domain.TargetKind;
import com.sfaas3.team3.alert.domain.WorstMoment;
import com.sfaas3.team3.alert.dto.LineStopCauseSummaryResponse;
import com.sfaas3.team3.alert.dto.LineStopCauseSummaryResponse.CauseStat;
import com.sfaas3.team3.alert.support.InMemoryAlertRepository;
import com.sfaas3.team3.common.exception.BusinessException;
import com.sfaas3.team3.common.exception.ErrorCode;
import com.sfaas3.team3.tracking.support.MutableClock;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * GET /api/line-stop-causes의 집계 (T3-100 §4). opened_at이 기간 안인 LINE_STOP_RISK를 calc.worst.primary_cause로 묶고,
 * 정지 위험(worst 여유 < 0 또는 비움 불가)에 닿은 것과 주의만 있었던 것을 나눈다.
 * 기간: 2026-11-16 18:00 ~ 19:00 (KST) = T0 ~ T0+1시간. 지금 = T0+2시간.
 */
class LineStopCauseServiceTest {

    private static final String FROM = "2026-11-16T18:00:00+09:00";
    private static final String TO = "2026-11-16T19:00:00+09:00";

    private final InMemoryAlertRepository repository = new InMemoryAlertRepository();
    private final MutableClock clock = new MutableClock(T0.plusSeconds(7200));
    private final LineStopCauseService service = new LineStopCauseService(repository, clock);
    private int targets;

    /**
     * 정지 위험 경보 1건을 저장한다.
     * @param worstMargin worst 여유. null이면 비움 불가
     * @param cause       worst 결정 원인. null이면 worst 자체가 없다(판단 불가만 있었음, T3-100 전 행)
     * @param durationS   열린 시간(초). null이면 아직 열려 있다
     */
    private void risk(long openedAfterS, Integer worstMargin, LineStopCause cause, Long durationS) {
        Instant opened = T0.plusSeconds(openedAfterS);
        WorstMoment worst = cause == null ? null
                : new WorstMoment(worstMargin, cause, List.of(new AlertNote("X", "x")), opened.plusSeconds(1));
        MarginCalc calc = new MarginCalc(1, 2, 124, 52, 176, 120, 18, 120, false, false, cause, worst);
        // 대상을 바꿔 열린 경보가 여러 개 있어도 되게 한다(시험에서만. 운영은 BF 하나)
        Alert a = Alert.open(new Alert.Key(AlertType.LINE_STOP_RISK, TargetKind.ZONE, "BF" + targets++),
                AlertLevel.WARNING, worstMargin, calc, List.of(), List.of(), opened);
        Alert saved = repository.save(a, AlertEventType.OPENED, null);
        if (durationS != null) {
            repository.save(saved.clear(opened.plusSeconds(durationS)), AlertEventType.CLEARED, null);
        }
    }

    @Test
    void 원인별로_횟수_총_지속_초_가장_낮은_여유를_정지_위험과_주의만으로_나눈다() {
        risk(0, -10, LineStopCause.CELL_FAULT, 100L);
        risk(600, null, LineStopCause.CELL_FAULT, 300L); // 비움 불가: 가장 낮다
        risk(900, -1, LineStopCause.AGV_STALLED, 50L);
        risk(1200, 12, LineStopCause.AGV_SHORTAGE, 40L);
        risk(1300, 0, LineStopCause.AGV_SHORTAGE, 20L); // 0은 정지 위험이 아니다(여유 < 0이어야)
        risk(1400, 30, LineStopCause.CELL_FULL, null); // 아직 열림: 지금(T0+2시간)까지

        LineStopCauseSummaryResponse r = service.summarize(FROM, TO);

        assertThat(r.stopRisk()).containsExactly(
                new CauseStat("CELL_FAULT", 2, 400, null, "CANNOT_CLEAR"),
                new CauseStat("AGV_STALLED", 1, 50, -1, "NUMBER"));
        assertThat(r.warningOnly()).containsExactly(
                new CauseStat("AGV_SHORTAGE", 2, 60, 0, "NUMBER"),
                new CauseStat("CELL_FULL", 1, 7200 - 1400, 30, "NUMBER"));
        assertThat(r.from().toString()).isEqualTo("2026-11-16T18:00+09:00");
    }

    @Test
    void worst가_없는_경보는_UNKNOWN으로_묶어_주의만에_넣는다() {
        risk(0, null, null, 10L);

        LineStopCauseSummaryResponse r = service.summarize(FROM, TO);

        assertThat(r.stopRisk()).isEmpty();
        assertThat(r.warningOnly()).containsExactly(new CauseStat("UNKNOWN", 1, 10, null, "UNKNOWN"));
    }

    @Test
    void 기간_밖과_다른_종류의_경보는_세지_않는다() {
        risk(-1, -5, LineStopCause.CELL_FAULT, 10L); // from 직전
        risk(3600, -5, LineStopCause.CELL_FAULT, 10L); // to와 같은 시각: 제외
        repository.save(Alert.open(new Alert.Key(AlertType.EQUIP_FAULT, TargetKind.EQUIPMENT, "S2-EQ1"),
                AlertLevel.CRITICAL, null, null, List.of(), List.of(), T0.plusSeconds(10)), AlertEventType.OPENED, null);
        risk(10, -5, LineStopCause.CELL_FAULT, 10L);

        LineStopCauseSummaryResponse r = service.summarize(FROM, TO);

        assertThat(r.stopRisk()).containsExactly(new CauseStat("CELL_FAULT", 1, 10, -5, "NUMBER"));
        assertThat(r.warningOnly()).isEmpty();
    }

    @Test
    void 횟수가_같으면_원인_이름순() {
        risk(0, -1, LineStopCause.KIT_SHORTAGE, 10L);
        risk(10, -1, LineStopCause.AGV_COMM_LOST, 10L);

        assertThat(service.summarize(FROM, TO).stopRisk()).extracting(CauseStat::primaryCause)
                .containsExactly("AGV_COMM_LOST", "KIT_SHORTAGE");
    }

    @Test
    void 빈_기간이면_두_목록_모두_비고_같은_요청_두_번은_같은_결과() {
        LineStopCauseSummaryResponse first = service.summarize(FROM, TO);

        assertThat(first.stopRisk()).isEmpty();
        assertThat(first.warningOnly()).isEmpty();
        assertThat(service.summarize(FROM, TO)).isEqualTo(first);
    }

    @Test
    void 기간이_딱_31일이면_되고_넘으면_400() {
        assertThat(service.summarize(FROM, "2026-12-17T18:00:00+09:00").stopRisk()).isEmpty();

        assertThatThrownBy(() -> service.summarize(FROM, "2026-12-17T18:00:01+09:00"))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.errorCode()).isEqualTo(ErrorCode.VALIDATION_ERROR);
                    assertThat(e.getMessage()).contains("31일");
                });
    }
}
