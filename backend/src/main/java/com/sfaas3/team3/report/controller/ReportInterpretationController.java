package com.sfaas3.team3.report.controller;

import com.sfaas3.team3.report.dto.ReportInterpretationRequest;
import com.sfaas3.team3.report.dto.ReportInterpretationResponse;
import com.sfaas3.team3.report.service.ReportInterpretationService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 운영 보고서 AI 해석 (T3-74). 로그인한 모든 역할 (SecurityConfig anyRequest().authenticated()) */
@RestController
public class ReportInterpretationController {

    private final ReportInterpretationService service;

    public ReportInterpretationController(ReportInterpretationService service) {
        this.service = service;
    }

    @PostMapping("/api/reports/interpretations")
    public ReportInterpretationResponse interpret(@RequestBody ReportInterpretationRequest request) {
        return ReportInterpretationResponse.from(service.interpret(request.summary()));
    }
}
