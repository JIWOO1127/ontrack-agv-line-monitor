package com.sfaas3.team3.plan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import com.sfaas3.team3.plan.repository.PlanRepository;
import com.sfaas3.team3.support.ApiTestSupport;
import com.sfaas3.team3.support.ApiTestSupport.Client;
import com.sfaas3.team3.support.FakeUserRepositoryConfig;
import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.repository.InMemoryUserRepository;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.context.WebApplicationContext;

/**
 * 계획 표(Flyway V4)가 없는 DB(Flyway를 끈 경우 등)의 구성: 저장 단계가 없으므로 검증을 통과해도 201을 돌려주지 않는다.
 * 검증 실패는 그대로 400 PLAN_INVALID다.
 */
@SpringBootTest
@Import(FakeUserRepositoryConfig.class)
class PlanStoreNotReadyApiTest {

    @Autowired
    WebApplicationContext context;

    @Autowired
    InMemoryUserRepository repository;

    @Autowired
    PasswordEncoder passwordEncoder;

    @MockitoBean
    PlanRepository planRepository;

    Client operator;

    @BeforeEach
    void setUp() throws Exception {
        repository.clear();
        repository.seed("12345678", passwordEncoder.encode("user1234"), "홍길동", Role.OPERATOR, true);
        operator = new Client(ApiTestSupport.mockMvc(context));
        assertThat(operator.login("12345678", "user1234").getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void 검증을_통과해도_저장소가_없으면_201이_아니라_501_NOT_IMPLEMENTED다() throws Exception {
        MockHttpServletResponse res = operator.perform(PlanUploadApiTest.upload(PlanUploadApiTest.VALID_CSV))
                .getResponse();

        PlanUploadApiTest.assertErrorShape(res, 501, "NOT_IMPLEMENTED");
        assertThat(JsonPath.<String>read(res.getContentAsString(StandardCharsets.UTF_8), "$.message"))
                .contains("저장");
    }

    @Test
    void 검증_실패는_저장소와_상관없이_400_PLAN_INVALID다() throws Exception {
        String csv = PlanUploadApiTest.HEADER + "\nPLAN-1,1,CARGO,0,,보통,\n";

        PlanUploadApiTest.assertErrorShape(operator.perform(PlanUploadApiTest.upload(csv)).getResponse(),
                400, "PLAN_INVALID");
        verifyNoInteractions(planRepository);
    }

    @Test
    void V4_적용_전에는_목록과_발행도_501이다() throws Exception {
        PlanUploadApiTest.assertErrorShape(operator.perform(get("/api/plans")).getResponse(),
                501, "NOT_IMPLEMENTED");
        PlanUploadApiTest.assertErrorShape(operator.perform(post("/api/plans/PLAN-1/releases")).getResponse(),
                501, "NOT_IMPLEMENTED");
    }
}
