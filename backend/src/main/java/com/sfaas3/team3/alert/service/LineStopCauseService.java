package com.sfaas3.team3.alert.service;

import com.sfaas3.team3.alert.domain.Alert;
import com.sfaas3.team3.alert.domain.LineStopCause;
import com.sfaas3.team3.alert.domain.WorstMoment;
import com.sfaas3.team3.alert.dto.LineStopCauseSummaryResponse;
import com.sfaas3.team3.alert.dto.LineStopCauseSummaryResponse.CauseStat;
import com.sfaas3.team3.alert.repository.AlertRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.transaction.annotation.Transactional;

/**
 * 정지 위험 원인별 집계 (GET /api/line-stop-causes, docs/api/line-margins.md, T3-100).
 *
 * <p>opened_at이 기간 안인 LINE_STOP_RISK 경보를 calc.worst.primary_cause로 묶는다(worst가 없으면 UNKNOWN).
 * 정지 위험에 닿은 것(worst 여유 &lt; 0 또는 비움 불가)과 주의만 있었던 것(그 밖)을 나눈다.
 * 지속 초 = (cleared_at, 열려 있으면 지금) − opened_at. 기간 경계로 자르지 않는다.
 */
public class LineStopCauseService {

    /** 원인 집계 기간 상한 (11/21 결정) */
    static final Duration MAX_PERIOD = Duration.ofDays(31);
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final String UNKNOWN = LineStopCause.UNKNOWN.name();

    private final AlertRepository repository;
    private final Clock clock;

    public LineStopCauseService(AlertRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public LineStopCauseSummaryResponse summarize(String from, String to) {
        Period period = Period.parse(from, to, MAX_PERIOD, "31일");
        Instant now = clock.instant();
        Map<String, Group> stopRisk = new LinkedHashMap<>();
        Map<String, Group> warningOnly = new LinkedHashMap<>();
        for (Alert a : repository.findLineStopRisksOpenedBetween(period.from(), period.to())) {
            WorstMoment w = a.calc() == null ? null : a.calc().worst();
            String cause = w == null || w.primaryCause() == null ? UNKNOWN : w.primaryCause().name();
            Map<String, Group> target = reachedStopRisk(w) ? stopRisk : warningOnly;
            target.computeIfAbsent(cause, Group::new).add(a, w, now);
        }
        return new LineStopCauseSummaryResponse(period.from().atZone(KST).toOffsetDateTime(),
                period.to().atZone(KST).toOffsetDateTime(), stats(stopRisk), stats(warningOnly));
    }

    /** 여유 &lt; 0에 닿았는가. worst 여유 null은 비움 불가(−∞)라 닿은 것이다 */
    private static boolean reachedStopRisk(WorstMoment w) {
        return w != null && (w.marginS() == null || w.marginS() < 0);
    }

    /** 횟수 내림차순, 같으면 원인 이름순 */
    private static List<CauseStat> stats(Map<String, Group> groups) {
        List<CauseStat> result = new ArrayList<>(groups.values().stream().map(Group::stat).toList());
        result.sort(Comparator.comparingInt(CauseStat::count).reversed().thenComparing(CauseStat::primaryCause));
        return result;
    }

    /** 원인 하나의 누적. 요청마다 새로 만들어 버리는 지역 객체다(공유 상태 아님) */
    private static final class Group {

        private final String cause;
        private int count;
        private long durationS;
        private boolean anyWorst;   // worst가 있는 경보가 하나라도 있었나 (없으면 최저 여유는 모름)
        private boolean cannotClear; // 비움 불가에 닿은 경보가 있었나 (그러면 그것이 가장 낮다)
        private Integer minMargin;

        Group(String cause) {
            this.cause = cause;
        }

        void add(Alert a, WorstMoment w, Instant now) {
            count++;
            Instant end = a.clearedAt() != null ? a.clearedAt() : now;
            durationS += Math.max(0, Duration.between(a.openedAt(), end).toSeconds());
            if (w == null) {
                return;
            }
            anyWorst = true;
            if (w.marginS() == null) {
                cannotClear = true;
            } else if (minMargin == null || w.marginS() < minMargin) {
                minMargin = w.marginS();
            }
        }

        CauseStat stat() {
            if (cannotClear) {
                return new CauseStat(cause, count, durationS, null, "CANNOT_CLEAR");
            }
            return anyWorst ? new CauseStat(cause, count, durationS, minMargin, "NUMBER")
                    : new CauseStat(cause, count, durationS, null, UNKNOWN);
        }
    }
}
