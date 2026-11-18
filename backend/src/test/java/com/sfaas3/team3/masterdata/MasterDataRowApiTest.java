package com.sfaas3.team3.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import com.jayway.jsonpath.JsonPath;
import com.sfaas3.team3.common.realtime.RealtimeChannels;
import com.sfaas3.team3.common.realtime.RealtimePublisher;
import com.sfaas3.team3.masterdata.dto.MasterDataChangedMessage;
import com.sfaas3.team3.masterdata.service.AgvWorkLookup;
import com.sfaas3.team3.masterdata.service.AgvWorkLookup.ActiveTask;
import com.sfaas3.team3.masterdata.service.AgvWorkLookup.AgvWork;
import com.sfaas3.team3.masterdata.support.XlsxTestFiles;
import com.sfaas3.team3.support.ApiTestSupport;
import com.sfaas3.team3.support.ApiTestSupport.Client;
import com.sfaas3.team3.support.FakeUserRepositoryConfig;
import com.sfaas3.team3.user.domain.Role;
import com.sfaas3.team3.user.repository.InMemoryUserRepository;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.context.WebApplicationContext;

/**
 * DELETE /api/master-data/{sheet}/rows/{id} (master-data-admin.md 3.3·4장). ADMIN만, 세션 + CSRF, If-Match 필수.
 * AGV 작업 상태는 가짜(AgvWorkLookup)로 바꾼다. 삭제하면 메모리 기준정보가 바뀌므로 컨텍스트를 나누지 않는다.
 * 시험마다 지금 버전을 조회해 쓴다(시험 순서에 기대지 않는다).
 */
@SpringBootTest
@Import(FakeUserRepositoryConfig.class)
@DirtiesContext
class MasterDataRowApiTest {

    static final String ADMIN_NO = "00000001";
    static final String OPERATOR_NO = "12345678";
    static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    @Autowired
    WebApplicationContext context;

    @Autowired
    InMemoryUserRepository repository;

    @Autowired
    PasswordEncoder passwordEncoder;

    @MockitoBean
    RealtimePublisher realtime;

    @MockitoBean
    AgvWorkLookup agvWork;

    MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = ApiTestSupport.mockMvc(context);
        repository.clear();
        repository.seed(ADMIN_NO, passwordEncoder.encode("admin1234"), "관리자", Role.ADMIN, true);
        repository.seed(OPERATOR_NO, passwordEncoder.encode("user1234"), "홍길동", Role.OPERATOR, true);
        when(agvWork.find(anyString())).thenReturn(AgvWork.IDLE);
        clearInvocations(realtime);
    }

    Client loggedIn(String employeeNo, String password) throws Exception {
        Client client = new Client(mvc);
        assertThat(client.login(employeeNo, password).getResponse().getStatus()).isEqualTo(200);
        return client;
    }

    Client admin() throws Exception {
        return loggedIn(ADMIN_NO, "admin1234");
    }

    static MockHttpServletRequestBuilder deleteRow(String sheet, String id, long version) {
        return delete("/api/master-data/{sheet}/rows/{id}", sheet, id).header("If-Match", String.valueOf(version));
    }

    static String body(MockHttpServletResponse res) throws Exception {
        return res.getContentAsString(StandardCharsets.UTF_8);
    }

    static void assertError(MockHttpServletResponse res, int status, String code) throws Exception {
        assertThat(res.getStatus()).as(body(res)).isEqualTo(status);
        assertThat(JsonPath.<Map<String, Object>>read(body(res), "$"))
                .containsOnlyKeys("status", "code", "message", "errors", "ts");
        assertThat(JsonPath.<String>read(body(res), "$.code")).isEqualTo(code);
    }

    /** 지금 버전: 내보낸 파일 검증 응답의 current_version */
    long version(Client admin) throws Exception {
        byte[] exported = export(admin);
        return JsonPath.<Number>read(body(admin.perform(multipart("/api/master-data/imports")
                .file(new MockMultipartFile("file", "m.xlsx", XLSX, exported)).param("dry_run", "true"))
                .getResponse()), "$.current_version").longValue();
    }

    byte[] export(Client admin) throws Exception {
        return admin.perform(get("/api/master-data/export")).getResponse().getContentAsByteArray();
    }

    List<String> ids(Client admin, String sheet, String key) throws Exception {
        return JsonPath.read(body(admin.perform(get("/api/master-data/" + sheet)).getResponse()), "$.rows[*]." + key);
    }

    @Test
    void ADMIN이_참조_없는_설비를_지우면_200_version_applied_at이고_조회에서_빠지고_알림이_나간다() throws Exception {
        Client admin = admin();
        long v = version(admin);

        MockHttpServletResponse res = admin.perform(deleteRow("equipment", "IN-EQ1", v)).getResponse();

        assertThat(res.getStatus()).as(body(res)).isEqualTo(200);
        assertThat(JsonPath.<Map<String, Object>>read(body(res), "$")).containsOnlyKeys("version", "applied_at");
        assertThat(JsonPath.<Number>read(body(res), "$.version").longValue()).isEqualTo(v + 1);
        assertThat(JsonPath.<String>read(body(res), "$.applied_at")).matches("\\d{4}-\\d\\d-\\d\\dT[0-9:.]+\\+09:00");
        assertThat(ids(admin, "equipment", "equip_id")).doesNotContain("IN-EQ1");
        ArgumentCaptor<Object> message = ArgumentCaptor.forClass(Object.class);
        verify(realtime).publish(eq(RealtimeChannels.MASTER_DATA), message.capture());
        assertThat(message.getValue()).isInstanceOfSatisfying(MasterDataChangedMessage.class,
                m -> assertThat(m.version()).isEqualTo(v + 1));

        // 같은 요청을 한 번 더: 버전이 이미 바뀌어 409
        assertError(admin.perform(deleteRow("equipment", "IN-EQ1", v)).getResponse(), 409, "CONFLICT");
    }

    @Test
    void 참조_중인_설비는_409이고_message에_설비_스테이션_태그_수가_있고_아무것도_바뀌지_않는다() throws Exception {
        Client admin = admin();
        long v = version(admin);

        MockHttpServletResponse station = admin.perform(deleteRow("equipment", "S2-EQ1", v)).getResponse();
        MockHttpServletResponse tag = admin.perform(deleteRow("equipment", "Q-CV1", v)).getResponse();

        assertError(station, 409, "CONFLICT");
        assertThat(JsonPath.<String>read(body(station), "$.message")).contains("S2-EQ1", "ST-S2-N", "태그 0개");
        assertError(tag, 409, "CONFLICT");
        assertThat(JsonPath.<String>read(body(tag), "$.message")).contains("Q-CV1", "태그 12개");
        assertThat(version(admin)).isEqualTo(v);
        assertThat(ids(admin, "equipment", "equip_id")).contains("S2-EQ1", "Q-CV1");
        verify(realtime, never()).publish(any(), any());
    }

    @Test
    void 작업_중인_AGV는_409이고_message에_AGV와_작업_ID_상태가_있다() throws Exception {
        when(agvWork.find("AGV-B02")).thenReturn(new AgvWork(4, List.of(new ActiveTask("T-77", "BLOCKED"))));
        Client admin = admin();
        long v = version(admin);

        MockHttpServletResponse res = admin.perform(deleteRow("agvs", "AGV-B02", v)).getResponse();

        assertError(res, 409, "CONFLICT");
        assertThat(JsonPath.<String>read(body(res), "$.message")).contains("AGV-B02", "남은 노드 4", "T-77(BLOCKED)");
        assertThat(version(admin)).isEqualTo(v);
        assertThat(ids(admin, "agvs", "agv_id")).contains("AGV-B02");
        verify(realtime, never()).publish(any(), any());
    }

    @Test
    void Excel_반영으로_작업_중인_AGV를_지우려_해도_409다() throws Exception {
        when(agvWork.find("AGV-P02")).thenReturn(new AgvWork(null, List.of(new ActiveTask("T-88", "IN_PROGRESS"))));
        Client admin = admin();
        long v = version(admin);
        byte[] file = XlsxTestFiles.editSheet(export(admin), "agvs.json", XlsxTestFiles.blankRowContaining("AGV-P02"));

        MockHttpServletResponse res = admin.perform(multipart("/api/master-data/imports")
                .file(new MockMultipartFile("file", "m.xlsx", XLSX, file))
                .header("If-Match", String.valueOf(v))).getResponse();

        assertError(res, 409, "CONFLICT");
        assertThat(JsonPath.<String>read(body(res), "$.message")).contains("AGV-P02", "T-88(IN_PROGRESS)");
        assertThat(version(admin)).isEqualTo(v);
        verify(realtime, never()).publish(any(), any());
    }

    @Test
    void If_Match가_지금_버전과_다르면_409_없거나_형식이_틀리면_400이다() throws Exception {
        Client admin = admin();
        long v = version(admin);

        assertError(admin.perform(deleteRow("agvs", "AGV-B04", v + 1)).getResponse(), 409, "CONFLICT");
        assertError(admin.perform(delete("/api/master-data/agvs/rows/AGV-B04")).getResponse(), 400, "VALIDATION_ERROR");
        assertError(admin.perform(delete("/api/master-data/agvs/rows/AGV-B04").header("If-Match", "*")).getResponse(),
                400, "VALIDATION_ERROR");
        assertThat(version(admin)).isEqualTo(v);
        assertThat(ids(admin, "agvs", "agv_id")).contains("AGV-B04");
    }

    @Test
    void 없는_행과_삭제를_열지_않은_시트는_404다() throws Exception {
        Client admin = admin();
        long v = version(admin);

        assertError(admin.perform(deleteRow("agvs", "AGV-X99", v)).getResponse(), 404, "NOT_FOUND");
        assertError(admin.perform(deleteRow("zones", "IN", v)).getResponse(), 404, "NOT_FOUND");
        assertThat(version(admin)).isEqualTo(v);
    }

    @Test
    void 로그인하지_않으면_401_OPERATOR는_403_CSRF가_없으면_403이다() throws Exception {
        Client admin = admin();
        long v = version(admin);

        Client anonymous = new Client(mvc);
        anonymous.fetchCsrf();
        assertError(anonymous.perform(deleteRow("agvs", "AGV-B04", v)).getResponse(), 401, "UNAUTHENTICATED");

        Client operator = loggedIn(OPERATOR_NO, "user1234");
        assertError(operator.perform(deleteRow("agvs", "AGV-B04", v)).getResponse(), 403, "FORBIDDEN");

        assertThat(mvc.perform(deleteRow("agvs", "AGV-B04", v).session(new org.springframework.mock.web.MockHttpSession()))
                .andReturn().getResponse().getStatus()).isEqualTo(403);
        assertThat(version(admin)).isEqualTo(v);
        assertThat(ids(admin, "agvs", "agv_id")).contains("AGV-B04");
    }
}
