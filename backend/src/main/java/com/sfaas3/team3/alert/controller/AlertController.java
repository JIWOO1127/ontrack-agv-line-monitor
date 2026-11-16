package com.sfaas3.team3.alert.controller;

import com.sfaas3.team3.alert.dto.AlertResponse;
import com.sfaas3.team3.alert.service.AlertService;
import com.sfaas3.team3.auth.domain.LoginUser;
import com.sfaas3.team3.tracking.dto.ListResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 경보·정지 권고 조회와 확인 (interface.md §4, docs/api/alerts.md). 권한은 로그인(OPERATOR 이상):
 * SecurityConfig의 "그 밖의 API는 로그인" 규칙을 그대로 쓴다. 확인(POST)은 CSRF 헤더가 필요하다.
 */
@RestController
@RequestMapping("/api/recommendations")
@ConditionalOnExpression("${ontrack.tracking.enabled:true} and ${ontrack.alert.enabled:true}")
public class AlertController {

    private final AlertService alertService;

    public AlertController(AlertService alertService) {
        this.alertService = alertService;
    }

    @GetMapping
    public ListResponse<AlertResponse> list(@RequestParam(required = false) String status) {
        return ListResponse.of(alertService.list(status));
    }

    @GetMapping("/{id}")
    public AlertResponse get(@PathVariable long id) {
        return alertService.get(id);
    }

    /** 누가 확인했는지는 로그인 세션의 사번으로 남긴다 */
    @PostMapping("/{id}/acknowledgements")
    public AlertResponse acknowledge(@PathVariable long id, @AuthenticationPrincipal LoginUser loginUser) {
        return alertService.acknowledge(id, loginUser.employeeNo());
    }
}
