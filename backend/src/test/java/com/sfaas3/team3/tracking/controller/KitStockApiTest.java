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
import java.time.OffsetDateTime;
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
 * GET /api/kit-stocks (T3-64, OpenAPI v0.1.1 KitStock). 실제 보안 필터·세션으로 부른다.
 * 기준정보는 실제 JSON(docs/design/master-data)이고, 메시지는 TrackingService.handle()로 넣는다.
 * 컨텍스트를 TrackingQueryApiTest와 같이 쓰므로 이 클래스만 S1/KIT-S1을 바꾼다.
 */
@SpringBootTest(properties = "ontrack.tracking.enabled=true")
@Import({FakeUserRepositoryConfig.class, TrackingWebTestConfig.class})
class KitStockApiTest {

    private static final String URL = "/api/kit-stocks";
    private static final List<String> FIELDS = List.of("zone_id", "kit_code", "qty", "max_qty", "reorder_point",
            "inbound_qty", "updated_at");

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
    void 로그인_안_하면_401_UNAUTHENTICATED() throws Exception {
        MvcResult result = mvc.perform(get(URL)).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(401);
        assertThat((String) JsonPath.read(result.getResponse().getContentAsString(), "$.code"))
                .isEqualTo("UNAUTHENTICATED");
    }

    @Test
    void 관제_요원은_재고_기준_6조합을_items_total로_받는다() throws Exception {
        String body = list();

        assertThat((Integer) JsonPath.read(body, "$.total")).isEqualTo(6);
        List<Map<String, Object>> items = JsonPath.read(body, "$.items");
        assertThat(items).extracting(i -> i.get("zone_id") + "/" + i.get("kit_code")).containsExactly(
                "S1/KIT-S1", "S2/KIT-S2", "S3/KIT-S3", "S4/KIT-S1", "S4/KIT-S2", "S4/KIT-S3");
        assertThat(items).allSatisfy(i -> {
            assertThat(i).containsOnlyKeys(FIELDS);
            assertThat(i.values()).doesNotContainNull();
            assertThat(i.get("inbound_qty")).isEqualTo(0); // 진행 중 공급 작업 없음
            assertThat((String) i.get("updated_at")).endsWith("+09:00");
        });
        Map<String, Object> s4Kit2 = items.get(4); // inventory_policy.json S4 KIT-S2
        assertThat(s4Kit2).containsEntry("max_qty", 6).containsEntry("reorder_point", 2);
    }

    @Test
    void 받은_이벤트의_stock과_ts가_qty와_updated_at이_된다_음수도_그대로() throws Exception {
        Msg supplied = msg.equipEvent("S1-EQ2", "kit-supplied").with("kit_code", "KIT-S1").with("qty", 2)
                .with("stock", -3);
        tracking.handle(supplied.topic(), supplied.json());
        String ts = supplied.body().get("ts").asString();

        Map<String, Object> s1 = JsonPath.<List<Map<String, Object>>>read(list(), "$.items").getFirst();

        assertThat(s1).containsEntry("zone_id", "S1").containsEntry("kit_code", "KIT-S1").containsEntry("qty", -3)
                .containsEntry("max_qty", 8).containsEntry("reorder_point", 3);
        assertThat(OffsetDateTime.parse((String) s1.get("updated_at")).toInstant())
                .isEqualTo(OffsetDateTime.parse(ts).toInstant());
    }

    @Test
    void supplyTaskIsIncludedInRestInboundUntilCompleted() throws Exception {
        Msg assigned = msg.fmsTask("api-supply-" + java.util.UUID.randomUUID(), "ASSIGNED", 1)
                .with("type", "KIT_SUPPLY").with("to_station", "ST-S1-S")
                .with("kit_code", "KIT-S1").with("qty", 3);
        try {
            assertThat(tracking.handle(assigned.topic(), assigned.json()).status())
                    .isEqualTo(com.sfaas3.team3.tracking.service.HandleResult.Status.ACCEPTED);
            Map<String, Object> s1 = JsonPath.<List<Map<String, Object>>>read(list(), "$.items").getFirst();
            assertThat(s1).containsEntry("inbound_qty", 3);
        } finally {
            Msg completed = assigned.with("msg_id", java.util.UUID.randomUUID().toString())
                    .with("status", "COMPLETED").with("revision", 2);
            tracking.handle(completed.topic(), completed.json());
        }
        Map<String, Object> s1 = JsonPath.<List<Map<String, Object>>>read(list(), "$.items").getFirst();
        assertThat(s1).containsEntry("inbound_qty", 0);
    }

    private String list() throws Exception {
        MvcResult result = operator.perform(get(URL));
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        return result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    }
}
