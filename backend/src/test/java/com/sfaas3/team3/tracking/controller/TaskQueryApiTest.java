package com.sfaas3.team3.tracking.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.jayway.jsonpath.JsonPath;
import com.sfaas3.team3.support.ApiTestSupport;
import com.sfaas3.team3.support.ApiTestSupport.Client;
import com.sfaas3.team3.support.FakeUserRepositoryConfig;
import com.sfaas3.team3.tracking.service.TrackingService;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.Messages.Msg;
import com.sfaas3.team3.tracking.support.TrackingWebTestConfig;
import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.repository.InMemoryUserRepository;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.context.WebApplicationContext;

/**
 * FMS task 조회 REST (docs/api/tracking.md "task", T3-26). 실제 보안 필터·세션으로 부른다.
 * M8은 켜되 DB·브로커 없이(TrackingWebTestConfig), 메시지는 TrackingService.handle()로 넣는다.
 * 컨텍스트를 다른 테스트와 같이 쓰므로 테스트마다 다른 task ID를 쓰고, 목록은 "들어 있다"로 확인한다.
 */
@SpringBootTest(properties = "ontrack.tracking.enabled=true")
@Import({FakeUserRepositoryConfig.class, TrackingWebTestConfig.class})
class TaskQueryApiTest {

    @Autowired
    WebApplicationContext context;

    @Autowired
    InMemoryUserRepository users;

    @Autowired
    PasswordEncoder passwordEncoder;

    @Autowired
    TrackingService tracking;

    private final Messages msg = new Messages(Clock.systemUTC());
    private MockMvc mvc;
    private Client operator;

    @BeforeEach
    void setUp() throws Exception {
        mvc = ApiTestSupport.mockMvc(context);
        users.clear();
        users.seed("12345678", passwordEncoder.encode("user1234"), "관제요원", Role.OPERATOR, true);
        operator = new Client(mvc);
        operator.login("12345678", "user1234");
    }

    @Test
    void 로그인_안_하면_task_조회가_401_UNAUTHENTICATED() throws Exception {
        for (String url : List.of("/api/tasks", "/api/tasks/PLAN-API-1-1-L1")) {
            MvcResult result = mvc.perform(get(url)).andReturn();
            assertThat(result.getResponse().getStatus()).as(url).isEqualTo(401);
            assertThat((String) JsonPath.read(body(result), "$.code")).as(url).isEqualTo("UNAUTHENTICATED");
        }
    }

    @Test
    void 상세는_task와_배정을_합친_snake_case_모양() throws Exception {
        String id = "PLAN-API-01-1-1-L1";
        send(msg.fmsAssignment(id, "AGV-B01")); // 배정이 먼저 온다(FMS 순서)
        send(msg.fmsTask(id, "TO_PICKUP", 3));

        String body = okBody("/api/tasks/" + id);
        Map<String, Object> json = JsonPath.read(body, "$");

        assertThat(json).containsOnlyKeys("task_id", "type", "status", "body_no", "plan_id", "plan_seq", "spec",
                "leg", "from_station", "to_station", "agv_id", "eta_s", "block_cause", "revision", "assignment",
                "updated_at");
        assertThat(json.get("status")).isEqualTo("TO_PICKUP");
        assertThat(json.get("revision")).isEqualTo(3);
        assertThat(json.get("leg")).isEqualTo(1);
        assertThat(json.get("to_station")).isEqualTo("ST-S2-N");
        assertThat((String) json.get("updated_at")).endsWith("+09:00");
        Map<String, Object> assignment = JsonPath.read(body, "$.assignment");
        assertThat(assignment).containsOnlyKeys("agv_id", "prev_agv_id", "reason", "detail", "assigned_at");
        assertThat(assignment.get("reason")).isEqualTo("NEAREST");
    }

    @Test
    void 배정을_받지_않은_task는_assignment가_null() throws Exception {
        String id = "PLAN-API-02-1-1-L1";
        send(msg.fmsTask(id, "ASSIGNED", 2));

        assertThat((Object) JsonPath.read(okBody("/api/tasks/" + id), "$.assignment")).isNull();
    }

    @Test
    void 없는_task는_404_NOT_FOUND_오류_형식() throws Exception {
        MvcResult result = operator.perform(get("/api/tasks/PLAN-NONE-1-1-L1"));

        assertThat(result.getResponse().getStatus()).isEqualTo(404);
        Map<String, Object> json = JsonPath.read(body(result), "$");
        assertThat(json).containsOnlyKeys("status", "code", "message", "errors", "ts");
        assertThat(json.get("code")).isEqualTo("NOT_FOUND");
    }

    @Test
    void 목록은_items_total이고_status로_거른다() throws Exception {
        send(msg.fmsTask("PLAN-API-03-1-1-L1", "LOADING", 4));
        send(msg.fmsTask("PLAN-API-03-1-1-L2", "UNLOADING", 4));

        String all = okBody("/api/tasks");
        assertThat((Integer) JsonPath.read(all, "$.total"))
                .isEqualTo(((List<?>) JsonPath.read(all, "$.items")).size());
        assertThat((List<String>) JsonPath.read(all, "$.items[*].task_id"))
                .contains("PLAN-API-03-1-1-L1", "PLAN-API-03-1-1-L2");

        String loading = okBody("/api/tasks?status=LOADING");
        assertThat((List<String>) JsonPath.read(loading, "$.items[*].status")).containsOnly("LOADING");
        assertThat((List<String>) JsonPath.read(loading, "$.items[*].task_id"))
                .contains("PLAN-API-03-1-1-L1").doesNotContain("PLAN-API-03-1-1-L2");
    }

    @Test
    void 목록을_agv_id로_거르고_status와_같이_쓰면_둘_다_맞는_것만() throws Exception {
        send(msg.fmsTask("PLAN-API-04-1-1-L1", "TO_DROPOFF", 5).with("agv_id", "AGV-B03"));
        send(msg.fmsTask("PLAN-API-04-1-2-L1", "TO_PICKUP", 3).with("agv_id", "AGV-B03"));
        send(msg.fmsTask("PLAN-API-04-1-3-L1", "TO_DROPOFF", 5).with("agv_id", "AGV-B04"));

        String b03 = okBody("/api/tasks?agv_id=AGV-B03");
        assertThat((List<String>) JsonPath.read(b03, "$.items[*].agv_id")).containsOnly("AGV-B03");
        assertThat((List<String>) JsonPath.read(b03, "$.items[*].task_id"))
                .contains("PLAN-API-04-1-1-L1", "PLAN-API-04-1-2-L1").doesNotContain("PLAN-API-04-1-3-L1");

        String both = okBody("/api/tasks?agv_id=AGV-B03&status=TO_DROPOFF");
        assertThat((List<String>) JsonPath.read(both, "$.items[*].task_id"))
                .contains("PLAN-API-04-1-1-L1").doesNotContain("PLAN-API-04-1-2-L1", "PLAN-API-04-1-3-L1");

        assertThat((Integer) JsonPath.read(okBody("/api/tasks?agv_id=AGV-X99"), "$.total")).isZero();
    }

    @Test
    void 모르는_status로_거르면_400_VALIDATION_ERROR() throws Exception {
        MvcResult result = operator.perform(get("/api/tasks?status=DRIVING"));

        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        assertThat((String) JsonPath.read(body(result), "$.code")).isEqualTo("VALIDATION_ERROR");
    }

    private void send(Msg m) {
        assertThat(tracking.handle(m.topic(), m.json()).status().name()).as(m.json()).isEqualTo("ACCEPTED");
    }

    private String okBody(String url) throws Exception {
        MvcResult result = operator.perform(get(url));
        assertThat(result.getResponse().getStatus()).as(url).isEqualTo(200);
        return body(result);
    }

    private static String body(MvcResult result) throws Exception {
        return result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    }
}
