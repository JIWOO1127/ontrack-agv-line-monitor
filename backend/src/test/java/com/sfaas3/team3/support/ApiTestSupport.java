package com.sfaas3.team3.support;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.Filter;
import jakarta.servlet.http.Cookie;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/** API 테스트 공용 도구. spring-security-test 없이 실제 보안 필터·CSRF·세션 흐름을 그대로 탄다. */
public final class ApiTestSupport {

    public static final String CSRF_COOKIE = "XSRF-TOKEN";
    public static final String CSRF_HEADER = "X-XSRF-TOKEN";

    private ApiTestSupport() {
    }

    public static MockMvc mockMvc(WebApplicationContext context) {
        Filter securityFilter = context.getBean("springSecurityFilterChain", Filter.class);
        return MockMvcBuilders.webAppContextSetup(context).addFilters(securityFilter).build();
    }

    /** 브라우저 한 개를 흉내 낸다: 세션과 CSRF 쿠키를 들고 다닌다. */
    public static final class Client {

        private final MockMvc mvc;
        private MockHttpSession session = new MockHttpSession();
        private String csrfToken;

        public Client(MockMvc mvc) {
            this.mvc = mvc;
        }

        public MockHttpSession session() {
            return session;
        }

        /** GET /api/auth/csrf 로 토큰을 받는다(응답 본문 토큰 = 쿠키 값). */
        public String fetchCsrf() throws Exception {
            MvcResult result = mvc.perform(get("/api/auth/csrf").session(session)).andReturn();
            csrfToken = JsonPath.read(result.getResponse().getContentAsString(), "$.token");
            return csrfToken;
        }

        public MvcResult login(String employeeNo, String password) throws Exception {
            if (csrfToken == null) {
                fetchCsrf();
            }
            return perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"employee_no\":\"" + employeeNo + "\",\"password\":\"" + password + "\"}"));
        }

        /** 세션 + CSRF 쿠키·헤더를 붙여 보낸다. 응답에 새 CSRF 쿠키나 새 세션이 오면 갈아 끼운다. */
        public MvcResult perform(AbstractMockHttpServletRequestBuilder<?> request) throws Exception {
            if (csrfToken != null) {
                request.cookie(new Cookie(CSRF_COOKIE, csrfToken)).header(CSRF_HEADER, csrfToken);
            }
            MvcResult result = mvc.perform(withSession(request)).andReturn();
            Cookie newCsrf = lastCookie(result, CSRF_COOKIE);
            if (newCsrf != null) {
                csrfToken = newCsrf.getMaxAge() == 0 ? null : newCsrf.getValue();
            }
            if (result.getRequest().getSession(false) instanceof MockHttpSession current) {
                session = current;
            }
            return result;
        }

        /** CSRF 없이 보낸다(거부 확인용). */
        public MvcResult performWithoutCsrf(AbstractMockHttpServletRequestBuilder<?> request) throws Exception {
            return mvc.perform(withSession(request)).andReturn();
        }

        /**
         * 브라우저처럼 세션 ID(JSESSIONID)를 같이 보낸다. MockMvc의 .session()만 쓰면 "요청한 세션 ID"가 없어서
         * isRequestedSessionIdValid()가 false가 되고, Spring Security가 세션 ID 변경을 건너뛴다.
         */
        private AbstractMockHttpServletRequestBuilder<?> withSession(AbstractMockHttpServletRequestBuilder<?> request) {
            String sessionId = session.getId();
            return request.session(session).with(r -> {
                r.setRequestedSessionId(sessionId);
                r.setRequestedSessionIdFromCookie(true);
                return r;
            });
        }

        public String csrfToken() {
            return csrfToken;
        }
    }

    /** 같은 이름 쿠키가 여러 개(지우기 + 새로 발급)면 마지막 것이 브라우저에 남는다. */
    public static Cookie lastCookie(MvcResult result, String name) {
        Cookie last = null;
        for (Cookie cookie : result.getResponse().getCookies()) {
            if (cookie.getName().equals(name)) {
                last = cookie;
            }
        }
        return last;
    }
}
