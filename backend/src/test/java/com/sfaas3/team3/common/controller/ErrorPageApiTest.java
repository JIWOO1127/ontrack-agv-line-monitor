package com.sfaas3.team3.common.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.jayway.jsonpath.JsonPath;
import com.sfaas3.team3.support.ApiTestSupport;
import com.sfaas3.team3.support.FakeUserRepositoryConfig;
import jakarta.servlet.RequestDispatcher;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.context.WebApplicationContext;

/**
 * 서블릿 컨테이너가 넘기는 오류(필터 예외, 잘못된 요청 등)는 /error로 간다.
 * 여기도 계약(interface.md §6) 형식 {status, code, message, errors, ts}여야 한다.
 * (Spring Boot 기본 /error는 {"timestamp","status","error","path"} 형식이다.)
 */
@SpringBootTest
@Import(FakeUserRepositoryConfig.class)
class ErrorPageApiTest {

    @Autowired
    WebApplicationContext context;

    MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = ApiTestSupport.mockMvc(context);
    }

    @Test
    void 컨테이너가_넘긴_오류_상태를_계약_형식과_코드로_바꾼다() throws Exception {
        Map<Integer, String> cases = Map.of(400, "VALIDATION_ERROR", 401, "UNAUTHENTICATED", 403, "FORBIDDEN",
                404, "NOT_FOUND", 405, "METHOD_NOT_ALLOWED", 500, "INTERNAL_ERROR", 503, "INTERNAL_ERROR");

        for (Map.Entry<Integer, String> c : cases.entrySet()) {
            MockHttpServletResponse response = mvc.perform(get("/error")
                    .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, c.getKey())).andReturn().getResponse();
            assertError(response, c.getKey(), c.getValue());
        }
    }

    @Test
    void 오류_없이_error를_직접_부르면_404_NOT_FOUND() throws Exception {
        assertError(mvc.perform(get("/error")).andReturn().getResponse(), 404, "NOT_FOUND");
    }

    @Test
    void 오류_원인_메시지와_예외는_응답에_넣지_않는다() throws Exception {
        MockHttpServletResponse response = mvc.perform(get("/error")
                .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 500)
                .requestAttr(RequestDispatcher.ERROR_MESSAGE, "secret-detail")
                .requestAttr(RequestDispatcher.ERROR_EXCEPTION, new IllegalStateException("secret-exception")))
                .andReturn().getResponse();

        assertError(response, 500, "INTERNAL_ERROR");
        assertThat(response.getContentAsString()).doesNotContain("secret");
    }

    static void assertError(MockHttpServletResponse response, int status, String code) throws Exception {
        assertThat(response.getStatus()).as("status %d", status).isEqualTo(status);
        assertThat(response.getContentType()).startsWith(MediaType.APPLICATION_JSON_VALUE);
        Map<String, Object> body = JsonPath.read(response.getContentAsString(), "$");
        assertThat(body).as("status %d", status).containsOnlyKeys("status", "code", "message", "errors", "ts");
        assertThat(body.get("status")).isEqualTo(status);
        assertThat(body.get("code")).as("status %d", status).isEqualTo(code);
        assertThat((String) body.get("ts")).endsWith("+09:00");
    }
}
