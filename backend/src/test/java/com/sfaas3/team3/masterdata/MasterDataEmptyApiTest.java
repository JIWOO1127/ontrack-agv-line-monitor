package com.sfaas3.team3.masterdata;

import static com.sfaas3.team3.masterdata.MasterDataApiTest.assertError;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.jayway.jsonpath.JsonPath;
import com.sfaas3.team3.support.ApiTestSupport;
import com.sfaas3.team3.support.ApiTestSupport.Client;
import com.sfaas3.team3.support.FakeUserRepositoryConfig;
import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.repository.InMemoryUserRepository;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.context.WebApplicationContext;

/**
 * 기준정보가 적재되지 않은 상태(ontrack.master-data.enabled=false)의 조회.
 * 화면 설계서 3.1 "빈 상태: 기준정보가 없으면 빈 바닥" → 허용한 시트는 200 + 빈 rows, 모르는 시트는 그대로 404.
 */
@SpringBootTest(properties = "ontrack.master-data.enabled=false")
@Import(FakeUserRepositoryConfig.class)
class MasterDataEmptyApiTest {

    @Autowired
    WebApplicationContext context;

    @Autowired
    InMemoryUserRepository repository;

    @Autowired
    PasswordEncoder passwordEncoder;

    Client operator;

    @BeforeEach
    void setUp() throws Exception {
        repository.clear();
        repository.seed("12345678", passwordEncoder.encode("user1234"), "홍길동", Role.OPERATOR, true);
        operator = new Client(ApiTestSupport.mockMvc(context));
        assertThat(operator.login("12345678", "user1234").getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void 허용한_시트는_200과_빈_rows() throws Exception {
        MockHttpServletResponse res = operator.perform(get("/api/master-data/zones")).getResponse();

        assertThat(res.getStatus()).isEqualTo(200);
        assertThat(JsonPath.<String>read(res.getContentAsString(), "$.sheet")).isEqualTo("zones");
        assertThat(JsonPath.<String>read(res.getContentAsString(), "$.sheet_name")).isEqualTo("구역");
        assertThat(JsonPath.<List<Object>>read(res.getContentAsString(), "$.rows")).isEmpty();
    }

    @Test
    void 모르는_시트는_비어_있어도_404() throws Exception {
        assertError(operator.perform(get("/api/master-data/no-such-sheet")).getResponse(), 404, "NOT_FOUND");
    }
}
