package com.sfaas3.team3.alert.controller;

import com.sfaas3.team3.alert.dto.LineMarginResponse;
import com.sfaas3.team3.alert.dto.LineStopCauseSummaryResponse;
import com.sfaas3.team3.alert.service.LineMarginService;
import com.sfaas3.team3.alert.service.LineStopCauseService;
import com.sfaas3.team3.tracking.dto.ListResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 정지 위험 여유시간 이력과 원인별 집계 (docs/api/line-margins.md, T3-100). 권한은 로그인(OPERATOR 이상):
 * SecurityConfig의 "그 밖의 API는 로그인" 규칙. from·to 검사(형식·순서·기간 상한)는 Service가 하고 어기면 400.
 */
@RestController
@ConditionalOnExpression("${ontrack.tracking.enabled:true} and ${ontrack.alert.enabled:true}")
public class LineMarginController {

    private final LineMarginService lineMarginService;
    private final LineStopCauseService lineStopCauseService;

    public LineMarginController(LineMarginService lineMarginService, LineStopCauseService lineStopCauseService) {
        this.lineMarginService = lineMarginService;
        this.lineStopCauseService = lineStopCauseService;
    }

    /** 그래프용 이력. 기간 24시간 이하 */
    @GetMapping("/api/line-margins")
    public ListResponse<LineMarginResponse> margins(@RequestParam(required = false) String from,
                                                    @RequestParam(required = false) String to) {
        return ListResponse.of(lineMarginService.findMargins(from, to));
    }

    /** 원인별 집계. 기간 31일 이하 */
    @GetMapping("/api/line-stop-causes")
    public LineStopCauseSummaryResponse causes(@RequestParam(required = false) String from,
                                               @RequestParam(required = false) String to) {
        return lineStopCauseService.summarize(from, to);
    }
}
