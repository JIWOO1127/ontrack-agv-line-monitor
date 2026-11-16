package com.sfaas3.team3.plan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import com.sfaas3.team3.plan.domain.FileHash;
import com.sfaas3.team3.plan.domain.PlanLine;
import com.sfaas3.team3.plan.domain.PlanStatus;
import com.sfaas3.team3.plan.domain.Priority;
import com.sfaas3.team3.plan.domain.StoredPlan;
import com.sfaas3.team3.plan.domain.ValidatedPlan;
import com.sfaas3.team3.plan.mqtt.MessagePublisher;
import com.sfaas3.team3.plan.repository.PlanRepository;
import com.sfaas3.team3.plan.service.PlanSaveResult;
import com.sfaas3.team3.plan.service.PlanStoreService;
import com.sfaas3.team3.support.ApiTestSupport;
import com.sfaas3.team3.support.ApiTestSupport.Client;
import com.sfaas3.team3.support.FakeUserRepositoryConfig;
import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.repository.InMemoryUserRepository;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.web.context.WebApplicationContext;

/**
 * POST /api/plans (interface.md §4, 권한 §5: OPERATOR·ADMIN, docs/api/plans.md).
 * 사양은 시작 검사를 통과한 docs/design/master-data/specs.json(활성 사양 시트)에서 읽는다.
 * 저장 단계는 RecordingPlanStore로 바꿔, 검증에 통과한 데이터만 넘어가는지 본다.
 */
@SpringBootTest
@Import({FakeUserRepositoryConfig.class, PlanUploadApiTest.StoreConfig.class})
class PlanUploadApiTest {

    static final String ADMIN_NO = "00000001";
    static final String OPERATOR_NO = "12345678";
    static final String HEADER = "plan_id,seq,spec,qty,planned_start,priority,note";
    static final String TS_KST = "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,9})?\\+09:00";

    static final String VALID_CSV = HEADER + "\n"
            + "PLAN-261116-01,1,CARGO,6,09:00:00,보통,\n"
            + "PLAN-261116-01,2,CHASSIS,1,09:26:00,긴급,\"샤시캡은 셀 없이, BF → Q1\"\n";

    /** 저장 단계 대역. 받은 계획을 기록하고, duplicate 값은 시험에서 정한다. */
    static class RecordingPlanStore extends PlanStoreService {
        final List<ValidatedPlan> saved = new CopyOnWriteArrayList<>();
        final List<Long> uploaders = new CopyOnWriteArrayList<>();
        final List<byte[]> uploadedFiles = new CopyOnWriteArrayList<>();
        volatile boolean duplicate;

        RecordingPlanStore(PlanRepository repository) {
            super(repository);
        }

        @Override
        public PlanSaveResult save(byte[] file, ValidatedPlan plan, Long uploadedBy) {
            saved.add(plan);
            uploaders.add(uploadedBy);
            uploadedFiles.add(file.clone());
            StoredPlan stored = new StoredPlan(1, plan.planId(), 1, PlanStatus.VALIDATED, FileHash.sha256(file),
                    plan.rowCount(), plan.total(), Instant.parse("2026-11-16T08:40:12.345Z"), null);
            return new PlanSaveResult(stored, duplicate);
        }
    }

    @TestConfiguration
    static class StoreConfig {
        @Bean
        @Primary
        RecordingPlanStore recordingPlanStore(PlanRepository repository) {
            return new RecordingPlanStore(repository);
        }
    }

    @Autowired
    WebApplicationContext context;

    @Autowired
    InMemoryUserRepository repository;

    @Autowired
    PasswordEncoder passwordEncoder;

    @Autowired
    RecordingPlanStore store;

    @MockitoBean
    PlanRepository planRepository;

    @MockitoBean
    MessagePublisher publisher;

    MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = ApiTestSupport.mockMvc(context);
        repository.clear();
        repository.seed(ADMIN_NO, passwordEncoder.encode("admin1234"), "관리자", Role.ADMIN, true);
        repository.seed(OPERATOR_NO, passwordEncoder.encode("user1234"), "홍길동", Role.OPERATOR, true);
        store = AopTestUtils.getUltimateTargetObject(store);
        store.saved.clear();
        store.uploaders.clear();
        store.uploadedFiles.clear();
        store.duplicate = false;
        when(planRepository.hasPlanTables()).thenReturn(true);
    }

    Client loggedIn(String employeeNo, String password) throws Exception {
        Client client = new Client(mvc);
        assertThat(client.login(employeeNo, password).getResponse().getStatus()).isEqualTo(200);
        return client;
    }

    static MockMultipartHttpServletRequestBuilder upload(String csv) {
        return multipart("/api/plans")
                .file(new MockMultipartFile("file", "plan.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8)));
    }

    static void assertErrorShape(MockHttpServletResponse res, int status, String code) throws Exception {
        assertThat(res.getStatus()).isEqualTo(status);
        assertThat(res.getContentType()).startsWith("application/json");
        String body = res.getContentAsString(StandardCharsets.UTF_8);
        Map<String, Object> top = JsonPath.read(body, "$");
        assertThat(top).containsOnlyKeys("status", "code", "message", "errors", "ts");
        assertThat(JsonPath.<Integer>read(body, "$.status")).isEqualTo(status);
        assertThat(JsonPath.<String>read(body, "$.code")).isEqualTo(code);
        assertThat(JsonPath.<String>read(body, "$.message")).isNotBlank();
        assertThat(JsonPath.<String>read(body, "$.ts")).matches(TS_KST);
    }

    static List<Map<String, Object>> errors(MockHttpServletResponse res) throws Exception {
        return JsonPath.read(res.getContentAsString(StandardCharsets.UTF_8), "$.errors");
    }

    // ---- 정상 ----

    @Test
    void OPERATOR가_올린_정상_CSV는_검증을_통과한_행만_저장_단계로_넘기고_201이다() throws Exception {
        MockHttpServletResponse res = loggedIn(OPERATOR_NO, "user1234").perform(upload(VALID_CSV)).getResponse();

        assertThat(res.getStatus()).isEqualTo(201);
        String body = res.getContentAsString(StandardCharsets.UTF_8);
        assertThat(JsonPath.<Map<String, Object>>read(body, "$")).containsOnlyKeys(
                "plan_id", "version", "status", "row_count", "total", "created_at", "released_at", "duplicate");
        assertThat(JsonPath.<String>read(body, "$.plan_id")).isEqualTo("PLAN-261116-01");
        assertThat(JsonPath.<Integer>read(body, "$.row_count")).isEqualTo(2);
        assertThat(JsonPath.<Integer>read(body, "$.total")).isEqualTo(7);
        assertThat(JsonPath.<Boolean>read(body, "$.duplicate")).isFalse();

        assertThat(store.saved).hasSize(1);
        assertThat(store.uploadedFiles.getFirst()).isEqualTo(VALID_CSV.getBytes(StandardCharsets.UTF_8));
        assertThat(store.saved.getFirst().lines()).containsExactly(
                new PlanLine(2, 1, "CARGO", 6, LocalTime.of(9, 0), Priority.NORMAL, ""),
                new PlanLine(3, 2, "CHASSIS", 1, LocalTime.of(9, 26), Priority.URGENT, "샤시캡은 셀 없이, BF → Q1"));
        assertThat(store.uploaders).containsExactly(repository.findByEmployeeNo(OPERATOR_NO).orElseThrow().id());
    }

    @Test
    void 목록은_저장한_계획의_단계와_건수를_반환한다() throws Exception {
        StoredPlan stored = new StoredPlan(1, "PLAN-1", 1, PlanStatus.VALIDATED, "a".repeat(64),
                2, 7, Instant.parse("2026-11-16T08:40:12.345Z"), null);
        when(planRepository.findAll()).thenReturn(List.of(stored));

        MockHttpServletResponse res = loggedIn(OPERATOR_NO, "user1234")
                .perform(get("/api/plans")).getResponse();

        assertThat(res.getStatus()).isEqualTo(200);
        String body = res.getContentAsString(StandardCharsets.UTF_8);
        assertThat(JsonPath.<Integer>read(body, "$.total")).isEqualTo(1);
        assertThat(JsonPath.<String>read(body, "$.items[0].plan_id")).isEqualTo("PLAN-1");
        assertThat(JsonPath.<String>read(body, "$.items[0].status")).isEqualTo("VALIDATED");
        assertThat(JsonPath.<Integer>read(body, "$.items[0].total")).isEqualTo(7);
    }

    @Test
    void 발행은_계획을_반환하며_재발행은_409이다() throws Exception {
        String planId = "PLAN-1";
        StoredPlan released = new StoredPlan(1, planId, 1, PlanStatus.RELEASED, "a".repeat(64),
                1, 7, Instant.parse("2026-11-16T08:40:12.345Z"), Instant.parse("2026-11-16T09:00:00Z"));
        when(planRepository.markReleased(eq(planId), any())).thenReturn(true, false);
        when(planRepository.findByPlanId(planId)).thenReturn(Optional.of(released));
        when(planRepository.findRows(planId)).thenReturn(
                List.of(new PlanLine(2, 1, "CARGO", 7, null, Priority.NORMAL, "")));
        Client operator = loggedIn(OPERATOR_NO, "user1234");

        MockHttpServletResponse response = operator.perform(post("/api/plans/{id}/releases", planId)).getResponse();

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(JsonPath.<String>read(response.getContentAsString(StandardCharsets.UTF_8), "$.status"))
                .isEqualTo("RELEASED");
        assertErrorShape(operator.perform(post("/api/plans/{id}/releases", planId)).getResponse(), 409, "CONFLICT");
        verify(publisher).publish(eq("ontrack/v1/plan/released"), any(byte[].class), eq(1), eq(true));
    }

    @Test
    void ADMIN도_올릴_수_있다() throws Exception {
        assertThat(loggedIn(ADMIN_NO, "admin1234").perform(upload(VALID_CSV)).getResponse().getStatus())
                .isEqualTo(201);
    }

    @Test
    void 저장_단계가_같은_파일이라고_하면_200과_duplicate_true다() throws Exception {
        store.duplicate = true;

        MockHttpServletResponse res = loggedIn(OPERATOR_NO, "user1234").perform(upload(VALID_CSV)).getResponse();

        assertThat(res.getStatus()).isEqualTo(200);
        assertThat(JsonPath.<Boolean>read(res.getContentAsString(), "$.duplicate")).isTrue();
    }

    // ---- 인증·권한·CSRF ----

    @Test
    void 로그인하지_않으면_401이고_저장_단계에_가지_않는다() throws Exception {
        Client anonymous = new Client(mvc);
        anonymous.fetchCsrf();

        assertErrorShape(anonymous.perform(upload(VALID_CSV)).getResponse(), 401, "UNAUTHENTICATED");
        assertThat(store.saved).isEmpty();
    }

    @Test
    void CSRF_토큰이_없으면_403이고_저장_단계에_가지_않는다() throws Exception {
        Client operator = loggedIn(OPERATOR_NO, "user1234");

        assertErrorShape(operator.performWithoutCsrf(upload(VALID_CSV)).getResponse(), 403, "FORBIDDEN");
        assertThat(store.saved).isEmpty();
    }

    // ---- 검증 실패: 400 PLAN_INVALID, 저장 안 함 ----

    @Test
    void 여러_행과_필드의_오류가_한_응답에_모두_담기고_저장_단계에_가지_않는다() throws Exception {
        String csv = HEADER + "\n"
                + "PLAN-1,1,CARGO,6,09:00:00,보통,\"쉼표, 메모\"\n"
                + "PLAN-1,1,S9,0,09:00:00,보통,\n"
                + "PLAN-1,3,CARGO,x,,높음,\n";

        MockHttpServletResponse res = loggedIn(OPERATOR_NO, "user1234").perform(upload(csv)).getResponse();

        assertErrorShape(res, 400, "PLAN_INVALID");
        assertThat(JsonPath.<String>read(res.getContentAsString(StandardCharsets.UTF_8), "$.message"))
                .isEqualTo("투입 계획에 틀린 행이 2개 있습니다");
        List<Map<String, Object>> errors = errors(res);
        assertThat(errors).allSatisfy(e -> assertThat(e).containsOnlyKeys("row", "field", "reason"));
        assertThat(errors).extracting(e -> e.get("row") + ":" + e.get("field")).containsExactly(
                "3:seq", "3:spec", "3:qty", "4:qty", "4:priority");
        assertThat(store.saved).isEmpty();
    }

    @Test
    void 활성_사양_시트에_없는_사양은_400이다() throws Exception {
        String csv = HEADER + "\nPLAN-1,1,TRUCK,1,,보통,\n";

        MockHttpServletResponse res = loggedIn(OPERATOR_NO, "user1234").perform(upload(csv)).getResponse();

        assertErrorShape(res, 400, "PLAN_INVALID");
        assertThat(errors(res)).containsExactly(
                Map.of("row", 2, "field", "spec", "reason", "사양 시트에 없는 사양입니다 (TRUCK)"));
        assertThat(store.saved).isEmpty();
    }

    @Test
    void 빈_파일은_row가_null인_파일_오류다() throws Exception {
        MockHttpServletResponse res = loggedIn(OPERATOR_NO, "user1234").perform(upload("")).getResponse();

        assertErrorShape(res, 400, "PLAN_INVALID");
        String body = res.getContentAsString(StandardCharsets.UTF_8);
        // row 키가 빠지지 않고 JSON null로 나가야 한다(프론트 mapPlanCheck: e.row ?? null)
        assertThat(body).contains("\"row\":null");
        assertThat(errors(res)).hasSize(1);
        assertThat(errors(res).getFirst()).containsEntry("field", "file");
        assertThat(store.saved).isEmpty();
    }

    @Test
    void 열_이름이_다르면_row_1_오류다() throws Exception {
        String csv = "plan_id,seq,spec,quantity,planned_start,priority,note\nPLAN-1,1,CARGO,1,,보통,\n";

        MockHttpServletResponse res = loggedIn(OPERATOR_NO, "user1234").perform(upload(csv)).getResponse();

        assertErrorShape(res, 400, "PLAN_INVALID");
        assertThat(errors(res)).extracting(e -> e.get("row") + ":" + e.get("field"))
                .containsExactly("1:quantity", "1:qty");
        assertThat(store.saved).isEmpty();
    }

    @Test
    void 같은_잘못된_파일을_두_번_올려도_같은_오류이고_저장하지_않는다() throws Exception {
        Client operator = loggedIn(OPERATOR_NO, "user1234");
        String csv = HEADER + "\nPLAN-1,1,CARGO,0,,보통,\n";

        List<Map<String, Object>> first = errors(operator.perform(upload(csv)).getResponse());
        List<Map<String, Object>> second = errors(operator.perform(upload(csv)).getResponse());

        assertThat(second).isEqualTo(first);
        assertThat(store.saved).isEmpty();
    }

    @Test
    void file_필드가_없으면_400_VALIDATION_ERROR다() throws Exception {
        MockMultipartHttpServletRequestBuilder noFile = multipart("/api/plans")
                .file(new MockMultipartFile("other", "plan.csv", "text/csv", VALID_CSV.getBytes(StandardCharsets.UTF_8)));

        MockHttpServletResponse res = loggedIn(OPERATOR_NO, "user1234").perform(noFile).getResponse();

        assertErrorShape(res, 400, "VALIDATION_ERROR");
        assertThat(errors(res)).containsExactly(Map.of("field", "file", "reason", "투입 계획 CSV 파일이 필요합니다."));
        assertThat(store.saved).isEmpty();
    }
}
