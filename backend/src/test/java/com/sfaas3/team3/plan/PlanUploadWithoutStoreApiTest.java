package com.sfaas3.team3.plan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import com.sfaas3.team3.plan.repository.PlanRepository;
import com.sfaas3.team3.support.ApiTestSupport;
import com.sfaas3.team3.support.ApiTestSupport.Client;
import com.sfaas3.team3.support.FakeUserRepositoryConfig;
import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.repository.InMemoryUserRepository;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.context.WebApplicationContext;

/**
 * V4 적용 전에도 기준정보의 활성 사양을 검사한다.
 * 실제로 저장할 수 없는 요청에는 501을 보낸다.
 */
@SpringBootTest
@Import(FakeUserRepositoryConfig.class)
class PlanUploadWithoutStoreApiTest {

    @Autowired
    WebApplicationContext context;

    @MockitoBean
    PlanRepository planRepository;

    @Autowired
    InMemoryUserRepository repository;

    @Autowired
    PasswordEncoder passwordEncoder;

    @Test
    void V4_적용_전에도_활성_사양인_PASSENGER와_WAV는_검증을_통과한다() throws Exception {
        repository.clear();
        repository.seed("12345678", passwordEncoder.encode("user1234"), "홍길동", Role.OPERATOR, true);
        Client operator = new Client(ApiTestSupport.mockMvc(context));
        assertThat(operator.login("12345678", "user1234").getResponse().getStatus()).isEqualTo(200);

        // PASSENGER·WAV도 저장소 기준정보 사양 시트에 있으므로 통과한다
        String csv = "plan_id,seq,spec,qty,planned_start,priority,note\r\n"
                + "PLAN-1,1,PASSENGER,2,09:12:00,보통,\r\n"
                + "PLAN-1,2,WAV,1,09:24:00,긴급,\r\n";
        MockHttpServletResponse res = operator.perform(multipart("/api/plans")
                .file(new MockMultipartFile("file", "plan.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8))))
                .getResponse();

        PlanUploadApiTest.assertErrorShape(res, 501, "NOT_IMPLEMENTED");
    }
}
