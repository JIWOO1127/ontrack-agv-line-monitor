package com.sfaas3.team3;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.support.FakeUserRepositoryConfig;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * 공개된 API 목록을 고정한다. 회원가입·비밀번호 재설정·관리자 추가·역할 변경 경로가 없음을 확인한다.
 * 새 API를 추가하면 이 목록도 함께 고친다(리뷰에서 보이게).
 * POST /api/auth/logout은 Controller가 아니라 Security LogoutFilter가 처리하므로 이 목록에 없다.
 */
@SpringBootTest
@Import(FakeUserRepositoryConfig.class)
class ApiRoutesTest {

    @Autowired
    RequestMappingHandlerMapping requestMappingHandlerMapping;

    @Test
    void api_경로는_정해진_것만_있다() {
        Set<String> routes = new TreeSet<>();
        requestMappingHandlerMapping.getHandlerMethods().keySet().forEach(info ->
                info.getPatternValues().stream().filter(path -> path.startsWith("/api/")).forEach(path -> {
                    if (info.getMethodsCondition().getMethods().isEmpty()) {
                        routes.add("ANY " + path);
                    }
                    info.getMethodsCondition().getMethods().forEach(method -> routes.add(method + " " + path));
                }));

        assertThat(routes).containsExactlyInAnyOrder(
                "GET /api/health",
                "GET /api/audit-logs",
                "GET /api/auth/csrf",
                "POST /api/auth/login",
                "GET /api/auth/me",
                "GET /api/auth/events",
                "GET /api/plans",
                "POST /api/plans",
                "POST /api/plans/{plan_id}/releases",
                "POST /api/reports/interpretations", // T3-74 보고서 AI 해석
                "GET /api/ui-translations/{language}", // T3-70 화면 번역 묶음
                "GET /api/users",
                "POST /api/users",
                "PATCH /api/users/{employeeNo}",
                "GET /api/master-data/export",
                "GET /api/master-data/snapshot",
                "POST /api/master-data/imports",
                "DELETE /api/master-data/{sheet}/rows/{id}",
                "GET /api/master-data/{sheet}");
    }

    @Test
    void ADMIN_생성_역할_변경_회원가입_비밀번호_재설정_경로가_없다() {
        Set<String> paths = new TreeSet<>();
        requestMappingHandlerMapping.getHandlerMethods().keySet()
                .forEach(info -> paths.addAll(info.getPatternValues()));

        assertThat(paths).noneMatch(p -> p.matches("(?i).*(role|admins|signup|sign-up|register|password|reset).*"));
    }
}
