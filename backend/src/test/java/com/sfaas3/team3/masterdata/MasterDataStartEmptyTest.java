package com.sfaas3.team3.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import com.jayway.jsonpath.JsonPath;
import com.sfaas3.team3.alert.domain.AlertMasterData;
import com.sfaas3.team3.alert.domain.AlertSettings;
import com.sfaas3.team3.alert.service.AlertService;
import com.sfaas3.team3.common.realtime.RealtimeChannels;
import com.sfaas3.team3.common.realtime.RealtimePublisher;
import com.sfaas3.team3.masterdata.dto.MasterDataChangedMessage;
import com.sfaas3.team3.masterdata.repository.MasterDataFileReader;
import com.sfaas3.team3.masterdata.repository.MasterDataReader;
import com.sfaas3.team3.masterdata.service.MasterDataExportService;
import com.sfaas3.team3.masterdata.service.MasterDataQueryService;
import com.sfaas3.team3.masterdata.support.MasterDataFixture;
import com.sfaas3.team3.masterdata.support.XlsxTestFiles;
import com.sfaas3.team3.support.ApiTestSupport;
import com.sfaas3.team3.support.ApiTestSupport.Client;
import com.sfaas3.team3.tracking.domain.MasterData;
import com.sfaas3.team3.tracking.dto.RejectReason;
import com.sfaas3.team3.tracking.mqtt.MessageSubscriber;
import com.sfaas3.team3.tracking.service.HandleResult;
import com.sfaas3.team3.tracking.service.TrackingService;
import com.sfaas3.team3.tracking.support.Messages;
import com.sfaas3.team3.tracking.support.Messages.Msg;
import com.sfaas3.team3.tracking.support.RequiresDocker;
import com.sfaas3.team3.tracking.support.TrackingDb;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.MethodOrderer.OrderAnnotation;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 빈 공장으로 시작(ontrack.master-data.start-empty=true, 메모리 모드)하고 M8·M9를 켠 채 Excel을 올려 적용한다(T3-24 시연).
 *
 * <p>순서가 있는 시험이다: 1) 빈 상태로 뜨고 기본값을 쓴다 → 2) 업로드·적용 뒤 M8·M9가 새 기준정보로 바뀌고 메시지를 받는다.
 * 기본값(통신 끊김 5초 등)은 운영 기준 시트에 행이 하나도 없을 때만 쓴다(11/18 결정, master-data-admin.md).
 * 브로커 대신 가짜 구독기로 메시지를 넣는다(TrackingSubscriptionTest와 같은 방식).
 */
@SpringBootTest
@Testcontainers
@RequiresDocker
@TestMethodOrder(OrderAnnotation.class)
@Import(MasterDataStartEmptyTest.FakeSubscriberConfig.class)
class MasterDataStartEmptyTest {

    static final String ADMIN_NO = "00000001";
    static final String ADMIN_PASSWORD = "admin-it-1234";

    @Container
    static final PostgreSQLContainer PG = TrackingDb.container();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", PG::getJdbcUrl);
        registry.add("spring.datasource.username", PG::getUsername);
        registry.add("spring.datasource.password", PG::getPassword);
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("ontrack.tracking.enabled", () -> "true");
        registry.add("ontrack.alert.enabled", () -> "true");
        registry.add("ontrack.master-data.start-empty", () -> "true");
        registry.add("BOOTSTRAP_ADMIN_EMPLOYEE_NO", () -> ADMIN_NO);
        registry.add("BOOTSTRAP_ADMIN_NAME", () -> "관리자");
        registry.add("BOOTSTRAP_ADMIN_PASSWORD", () -> ADMIN_PASSWORD);
    }

    @Autowired
    WebApplicationContext context;

    @Autowired
    TrackingService tracking;

    @Autowired
    AlertSettings alertSettings;

    @MockitoSpyBean
    AlertService alertService;

    /** 화면 알림(/topic/master-data)을 본다. 진짜 발행은 그대로 한다 (T3-VVV) */
    @MockitoSpyBean
    RealtimePublisher realtime;

    @Autowired
    FakeSubscriber subscriber;

    final Messages msg = new Messages(Clock.systemUTC());

    /** 저장소 JSON 16개로 만든 Excel. 시연에서 올리는 파일과 같다 */
    static byte[] realWorkbook() {
        MasterDataReader real = MasterDataReader.of(new MasterDataFileReader().read(MasterDataFixture.REAL_DIR).data());
        return new MasterDataExportService(new MasterDataQueryService(real)).export();
    }

    static MockMultipartHttpServletRequestBuilder upload(byte[] file) {
        return multipart("/api/master-data/imports").file(new MockMultipartFile("file", "master.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", file));
    }

    static String body(MockHttpServletResponse res) throws Exception {
        return res.getContentAsString(StandardCharsets.UTF_8);
    }

    /** ADMIN은 세션을 하나만 가진다(두 번째 로그인은 409). 순서 있는 시험끼리 같은 컨텍스트이므로 한 번 로그인한 것을 다시 쓴다 */
    static Client admin;

    Client admin() throws Exception {
        if (admin == null) {
            admin = new Client(ApiTestSupport.mockMvc(context));
            assertThat(admin.login(ADMIN_NO, ADMIN_PASSWORD).getResponse().getStatus()).isEqualTo(200);
        }
        return admin;
    }

    @Test
    @Order(1)
    void 빈_기준정보로_M8_M9가_뜨고_운영_기준_기본값을_쓴다() throws Exception {
        MasterData m8 = tracking.masterData();
        assertThat(m8.equipIds()).isEmpty();
        assertThat(m8.agvIds()).isEmpty();
        assertThat(m8.commLostAfter()).isEqualTo(Duration.ofSeconds(5));

        assertThat(alertSettings.takt()).isEqualTo(124.0);
        assertThat(alertSettings.bfCapacity()).isEqualTo(2);
        assertThat(alertSettings.warnBelow()).isEqualTo(124.0);
        assertThat(alertSettings.criticalBelow()).isEqualTo(0.0);
        assertThat(alertSettings.clearAtOrAbove()).isEqualTo(154.0);
        assertThat(alertSettings.judgePeriod()).isEqualTo(Duration.ofSeconds(1));
        assertThat(alertSettings.chargeEntryPct()).isEqualTo(20.0);
        assertThat(alertSettings.inspectionIdleStop()).isNull();
        assertThat(alertSettings.inspectionRestartMargin()).isNull();
        assertThat(alertSettings.commLostAfter()).isEqualTo(Duration.ofSeconds(5));
        assertThat(alertSettings.clearHold()).isEqualTo(Duration.ofSeconds(10)); // application.yml 그대로

        // 모르는 설비·AGV: 예외 없이 UNKNOWN_ID로 거부
        Msg equip = msg.equipStatus("S1-PLC1", "RUN");
        assertThat(tracking.handle(equip.topic(), equip.json()))
                .isEqualTo(HandleResult.rejected(RejectReason.UNKNOWN_ID));
        Msg agv = msg.agvState("AGV-B01", 1);
        assertThat(tracking.handle(agv.topic(), agv.json()))
                .isEqualTo(HandleResult.rejected(RejectReason.UNKNOWN_ID));
        assertThat(tracking.equipment("S1-PLC1")).isEmpty();

        // 조회: 버전 0(= 적용된 버전 없음), 시트는 200 + 빈 rows
        Client admin = admin();
        MockHttpServletResponse snapshot = admin.perform(get("/api/master-data/snapshot")).getResponse();
        assertThat(snapshot.getStatus()).as(body(snapshot)).isEqualTo(200);
        assertThat(JsonPath.<Integer>read(body(snapshot), "$.version")).isZero();
        MockHttpServletResponse zones = admin.perform(get("/api/master-data/zones")).getResponse();
        assertThat(zones.getStatus()).isEqualTo(200);
        assertThat(JsonPath.<List<Object>>read(body(zones), "$.rows")).isEmpty();
    }

    @Test
    @Order(2)
    void 업로드_적용하면_M8_M9가_새_기준정보로_바뀌고_설비_AGV_메시지를_받는다() throws Exception {
        Client admin = admin();
        byte[] file = realWorkbook();

        // 잘못된 파일: 400, 그대로 버전 0·빈 조회
        byte[] invalid = XlsxTestFiles.editSheet(file, "agvs.json", XlsxTestFiles.setText("D2", "ST-WAIT-X"));
        assertThat(admin.perform(upload(invalid).header("If-Match", "0")).getResponse().getStatus()).isEqualTo(400);
        assertThat(JsonPath.<Integer>read(body(admin.perform(get("/api/master-data/snapshot")).getResponse()),
                "$.version")).isZero();
        assertThat(JsonPath.<List<Object>>read(body(admin.perform(get("/api/master-data/zones")).getResponse()),
                "$.rows")).isEmpty();

        MockHttpServletResponse preview = admin.perform(upload(file).param("dry_run", "true")).getResponse();
        assertThat(preview.getStatus()).as(body(preview)).isEqualTo(200);
        assertThat(JsonPath.<Boolean>read(body(preview), "$.ok")).as(body(preview)).isTrue();
        assertThat(JsonPath.<Integer>read(body(preview), "$.current_version")).isZero();
        // 잘못된 파일·검증만으로는 화면 알림이 나가지 않는다 (T3-VVV)
        verify(realtime, never()).publish(eq(RealtimeChannels.MASTER_DATA), any());

        MockHttpServletResponse applied = admin.perform(upload(file).header("If-Match", "0")).getResponse();
        assertThat(applied.getStatus()).as(body(applied)).isEqualTo(200);
        assertThat(JsonPath.<Map<String, Object>>read(body(applied), "$"))
                .containsEntry("version", 1).containsEntry("changed", true);

        // 같은 파일 두 번: 버전 1 그대로, changed:false
        MockHttpServletResponse again = admin.perform(upload(file).header("If-Match", "1")).getResponse();
        assertThat(again.getStatus()).as(body(again)).isEqualTo(200);
        assertThat(JsonPath.<Map<String, Object>>read(body(again), "$"))
                .containsEntry("version", 1).containsEntry("changed", false);

        // 화면 알림: 적용(버전 1)에 한 번. 같은 파일 두 번째(changed:false)는 보내지 않는다 (T3-VVV)
        ArgumentCaptor<Object> sent = ArgumentCaptor.forClass(Object.class);
        verify(realtime).publish(eq(RealtimeChannels.MASTER_DATA), sent.capture());
        assertThat(sent.getValue()).isInstanceOfSatisfying(MasterDataChangedMessage.class,
                m -> assertThat(m.version()).isEqualTo(1));

        // M8: 새 기준정보(시트 값)로 바뀐다
        MasterData m8 = tracking.masterData();
        assertThat(m8.equipIds()).contains("S1-PLC1");
        assertThat(m8.agvIds()).contains("AGV-B01");
        assertThat(m8.commLostAfter()).isEqualTo(Duration.ofSeconds(5));

        // M9: 판정 스레드에서 새 기준값·기준정보로 다시 만든다
        ArgumentCaptor<AlertSettings> settings = ArgumentCaptor.forClass(AlertSettings.class);
        ArgumentCaptor<AlertMasterData> master = ArgumentCaptor.forClass(AlertMasterData.class);
        verify(alertService, timeout(5000)).reload(settings.capture(), master.capture());
        assertThat(settings.getValue().takt()).isEqualTo(124.0);
        assertThat(master.getValue().bfZone()).isEqualTo("BF");
        assertThat(master.getValue().bodyAgvIds()).contains("AGV-B01");

        // 설비·AGV 메시지를 받는다. M9도 M8 변경 알림을 받는다
        subscriber.deliver(msg.equipStatus("S1-PLC1", "RUN"));
        subscriber.deliver(msg.agvState("AGV-B01", 2));
        assertThat(tracking.equipment("S1-PLC1")).isPresent();
        assertThat(tracking.agv("AGV-B01")).isPresent();
        verify(alertService, timeout(5000).atLeastOnce()).onTrackingChange(any());
    }

    /** 브로커 대신 시험이 직접 메시지를 넣는다. 받는 쪽은 운영과 같은 TrackingService다 */
    static class FakeSubscriber implements MessageSubscriber {

        private BiConsumer<String, String> handler;

        @Override
        public void subscribe(List<String> topicFilters, BiConsumer<String, String> handler) {
            this.handler = handler;
        }

        void deliver(Msg m) {
            handler.accept(m.topic(), m.json());
        }

        @Override
        public void close() {
        }
    }

    @TestConfiguration
    static class FakeSubscriberConfig {

        @Bean
        @Primary
        FakeSubscriber fakeSubscriber() {
            return new FakeSubscriber();
        }
    }
}
