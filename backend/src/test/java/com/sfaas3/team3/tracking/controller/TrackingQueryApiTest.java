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
 * 조회 REST (docs/api/tracking.md). 실제 보안 필터·세션으로 부른다.
 * M8은 켜되 DB·브로커 없이(TrackingWebTestConfig), 메시지는 TrackingService.handle()로 넣는다.
 * 컨텍스트를 다른 테스트와 같이 쓰므로 테스트마다 다른 ID를 쓴다.
 */
@SpringBootTest(properties = "ontrack.tracking.enabled=true")
@Import({FakeUserRepositoryConfig.class, TrackingWebTestConfig.class})
class TrackingQueryApiTest {

    private static final List<String> URLS = List.of(
            "/api/equipments", "/api/equipments/S1-PLC1", "/api/zones",
            "/api/vehicles", "/api/vehicles/PV5-261116-0001", "/api/agvs", "/api/agvs/AGV-B01");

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

    // ---- 권한 ----

    @Test
    void 로그인_안_하면_모든_조회가_401_UNAUTHENTICATED() throws Exception {
        for (String url : URLS) {
            MvcResult result = mvc.perform(get(url)).andReturn();
            assertThat(result.getResponse().getStatus()).as(url).isEqualTo(401);
            assertThat((String) JsonPath.read(body(result), "$.code")).as(url).isEqualTo("UNAUTHENTICATED");
        }
    }

    // ---- 설비 ----

    @Test
    void 설비_목록은_기준정보_전부이고_못_받은_설비는_state가_null() throws Exception {
        send(msg.equipStatus("S1-EQ1", "RUN"));

        String body = okBody("/api/equipments");

        assertThat((Integer) JsonPath.read(body, "$.total")).isEqualTo(23); // TestMasterData 설비 23대
        assertThat((List<?>) JsonPath.read(body, "$.items")).hasSize(23);
        assertThat((List<String>) JsonPath.read(body, "$.items[?(@.equip_id=='S1-EQ1')].state")).containsExactly("RUN");
        assertThat((List<Object>) JsonPath.read(body, "$.items[?(@.equip_id=='CHB-EQ1')].state")).containsExactly((Object) null);
    }

    @Test
    void 설비_상세는_현재_상태와_최근_이벤트_snake_case() throws Exception {
        send(msg.equipStatus("S2-EQ2", "RUN"));
        send(msg.equipStatus("S2-EQ2", "FAULT").with("alarm_code", "E-102"));

        String body = okBody("/api/equipments/S2-EQ2");
        Map<String, Object> json = JsonPath.read(body, "$");

        assertThat(json).containsOnlyKeys("equip_id", "state", "current_body_no", "alarm_code", "state_since",
                "last_ts", "last_received_at", "utilization", "recent_events",
                "values", "values_ts", "recent_equip_events", "comm_monitored"); // 감시 대상 여부 포함
        assertThat(json.get("comm_monitored")).isEqualTo(true);
        assertThat(json.get("state")).isEqualTo("FAULT");
        assertThat(json.get("alarm_code")).isEqualTo("E-102");
        assertThat((String) json.get("last_ts")).endsWith("+09:00");
        assertThat((List<String>) JsonPath.read(body, "$.recent_events[*].to")).containsExactly("RUN", "FAULT");
    }

    @Test
    void 기준정보에_있지만_못_받은_설비_상세는_200_state_null() throws Exception {
        String body = okBody("/api/equipments/CHA-EQ1");

        assertThat((Boolean) JsonPath.read(body, "$.comm_monitored")).isFalse();
        assertThat((Object) JsonPath.read(body, "$.state")).isNull();
        assertThat((List<?>) JsonPath.read(body, "$.recent_events")).isEmpty();
        assertThat((Object) JsonPath.read(body, "$.values")).isNull();
        assertThat((Object) JsonPath.read(body, "$.values_ts")).isNull();
        assertThat((List<?>) JsonPath.read(body, "$.recent_equip_events")).isEmpty();
    }

    @Test
    void 설비_상세에_마지막_values와_설비_이벤트가_실린다() throws Exception { // T3-47
        send(msg.equipStatus("M5-EQ1", "RUN"));
        send(msg.equipData("M5-EQ1"));
        send(msg.equipEvent("M5-EQ1", "fault"));

        String body = okBody("/api/equipments/M5-EQ1");

        assertThat((Map<String, Object>) JsonPath.read(body, "$.values"))
                .containsEntry("set_hz", 40.0).containsEntry("run_cmd", 5057).containsEntry("run", true);
        assertThat((String) JsonPath.read(body, "$.values_ts")).endsWith("+09:00");
        assertThat((Map<String, Object>) JsonPath.read(body, "$.recent_equip_events[0]")).containsOnlyKeys(
                "event_type", "at", "body_no", "result", "ng_code", "alarm_code", "kit_code", "qty", "stock");
        assertThat((String) JsonPath.read(body, "$.recent_equip_events[0].event_type")).isEqualTo("FAULT");
        assertThat((String) JsonPath.read(body, "$.recent_equip_events[0].alarm_code")).isEqualTo("EQ_FAULT");
        assertThat((String) JsonPath.read(body, "$.recent_equip_events[0].at")).endsWith("+09:00");
        assertThat((String) JsonPath.read(body, "$.state")).isEqualTo("RUN"); // 이벤트는 상태를 바꾸지 않는다
    }

    @Test
    void 상태_메시지_없이_data만_받은_설비도_values가_실린다() throws Exception { // T3-47
        send(msg.equipData("M4-EQ1").withJson("values", "{\"d200\":12345,\"count\":0}"));

        String body = okBody("/api/equipments/M4-EQ1");

        assertThat((Object) JsonPath.read(body, "$.state")).isNull();
        assertThat((Map<String, Object>) JsonPath.read(body, "$.values"))
                .containsEntry("d200", 12345).containsEntry("count", 0);
    }

    @Test
    void 없는_설비는_404_NOT_FOUND_오류_형식() throws Exception {
        MvcResult result = operator.perform(get("/api/equipments/S9-EQ9"));

        assertThat(result.getResponse().getStatus()).isEqualTo(404);
        Map<String, Object> json = JsonPath.read(body(result), "$");
        assertThat(json).containsOnlyKeys("status", "code", "message", "errors", "ts");
        assertThat(json.get("code")).isEqualTo("NOT_FOUND");
        assertThat((List<?>) json.get("errors")).isEmpty();
    }

    // ---- 구역 ----

    @Test
    void 구역_목록은_라우팅_순서로_기준정보_전부() throws Exception {
        send(msg.lineStatus("BF", "RUN", 1, 2));

        String body = okBody("/api/zones");

        assertThat((List<String>) JsonPath.read(body, "$.items[*].zone_id"))
                .containsExactly("IN", "M1", "M2", "M3", "M4", "M5", "BF");
        assertThat((Integer) JsonPath.read(body, "$.items[6].occupied")).isEqualTo(1);
        assertThat((Integer) JsonPath.read(body, "$.total")).isEqualTo(7);
    }

    // ---- 차량 ----

    @Test
    void 차량_상세는_공정_이력과_재작업_회차() throws Exception {
        String bodyNo = "PV5-261116-0101";
        send(msg.register(bodyNo, "CARGO"));
        send(msg.step(bodyNo, "S4", "ARRIVE"));
        send(msg.step(bodyNo, "S4", "START"));
        send(msg.stepWithResult(bodyNo, "S4", "END", "NG", "NG01"));
        send(msg.step(bodyNo, "S4", "START")); // 재작업 2회차

        String body = okBody("/api/vehicles/" + bodyNo);

        assertThat((String) JsonPath.read(body, "$.status")).isEqualTo("IN_PROGRESS");
        assertThat((String) JsonPath.read(body, "$.current_step")).isEqualTo("S4");
        assertThat((String) JsonPath.read(body, "$.current_phase")).isEqualTo("START");
        assertThat((Boolean) JsonPath.read(body, "$.reworked")).isTrue();
        assertThat((Integer) JsonPath.read(body, "$.rework_count")).isEqualTo(1);
        assertThat((List<Integer>) JsonPath.read(body, "$.steps[*].round")).containsExactly(1, 2);
        assertThat((String) JsonPath.read(body, "$.steps[0].ng_code")).isEqualTo("NG01");
    }

    @Test
    void 차량_목록에_받은_차량이_나온다() throws Exception {
        send(msg.register("PV5-261116-0102", "PASSENGER"));

        String body = okBody("/api/vehicles");

        assertThat((List<String>) JsonPath.read(body, "$.items[*].body_no")).contains("PV5-261116-0102");
        assertThat((Integer) JsonPath.read(body, "$.total"))
                .isEqualTo(((List<?>) JsonPath.read(body, "$.items")).size());
    }

    @Test
    void 받은_적_없는_차량은_404() throws Exception {
        assertThat(operator.perform(get("/api/vehicles/PV5-261116-9999")).getResponse().getStatus()).isEqualTo(404);
    }

    // ---- AGV ----

    @Test
    void AGV_목록은_기준정보_전부이고_못_받은_AGV는_comm_lost가_null() throws Exception {
        send(msg.agvState("AGV-B02", 1));

        String body = okBody("/api/agvs");

        assertThat((Integer) JsonPath.read(body, "$.total")).isEqualTo(6);
        assertThat((List<Boolean>) JsonPath.read(body, "$.items[?(@.agv_id=='AGV-B02')].comm_lost"))
                .containsExactly(false);
        assertThat((List<Object>) JsonPath.read(body, "$.items[?(@.agv_id=='AGV-P02')].comm_lost"))
                .containsExactly((Object) null);
    }

    @Test
    void AGV_상세는_위치와_배터리() throws Exception {
        send(msg.agvState("AGV-B03", 1));

        String body = okBody("/api/agvs/AGV-B03");

        assertThat((Object) JsonPath.read(body, "$.x")).isNotNull();
        assertThat((Object) JsonPath.read(body, "$.battery_charge")).isNotNull();
        assertThat((Boolean) JsonPath.read(body, "$.comm_lost")).isFalse();
        assertThat((Integer) JsonPath.read(body, "$.remaining_nodes")).isZero(); // fixture nodeStates 빈 배열
        assertThat((Integer) JsonPath.read(body, "$.remaining_edges")).isZero();
    }

    @Test
    void 없는_AGV는_404() throws Exception {
        assertThat(operator.perform(get("/api/agvs/AGV-X99")).getResponse().getStatus()).isEqualTo(404);
    }

    private void send(Msg m) {
        tracking.handle(m.topic(), m.json());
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
