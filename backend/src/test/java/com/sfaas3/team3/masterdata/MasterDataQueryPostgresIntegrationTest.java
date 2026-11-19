package com.sfaas3.team3.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.jayway.jsonpath.JsonPath;
import com.sfaas3.team3.common.exception.GlobalExceptionHandler;
import com.sfaas3.team3.masterdata.controller.MasterDataController;
import com.sfaas3.team3.masterdata.repository.JdbcMasterDataVersionStore;
import com.sfaas3.team3.masterdata.repository.MasterDataFileReader;
import com.sfaas3.team3.masterdata.service.MasterDataCheck;
import com.sfaas3.team3.masterdata.service.MasterDataQueryService;
import com.sfaas3.team3.masterdata.service.MasterDataSnapshotService;
import com.sfaas3.team3.masterdata.service.MasterDataTrackingProvider;
import com.sfaas3.team3.masterdata.service.MasterDataValidator;
import com.sfaas3.team3.masterdata.support.FakeMasterDataReader;
import com.sfaas3.team3.masterdata.support.MasterDataFixture;
import com.sfaas3.team3.masterdata.support.MasterDataTestDb;
import com.sfaas3.team3.tracking.domain.MasterData;
import com.sfaas3.team3.tracking.support.TestMasterData;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.node.ObjectNode;

/**
 * DB 모드에서 같은 기준정보 버전(master_data_version, 마이그레이션 V7)이 REST와 M8 조회에
 * 모두 반영되는지 실제 PostgreSQL로 확인한다. 둘 다 MasterDataQueryService → JdbcMasterDataVersionStore로 읽는다.
 * (T3-24 전에는 master_data_row를 읽었다. 전환 정책은 master-data-load.md 10장)
 *
 * <p>T3_IT_DB_URL 환경 변수가 있을 때만 실행한다(일회용 PostgreSQL만, 프로젝트 DB 포트 5433 거부).
 * 실행할 때마다 새 schema(it_mq_...)를 만들고 끝나면 지운다. 권한·로그인은 MasterDataApiTest가 본다(여기서는 컨트롤러만).
 */
@EnabledIfEnvironmentVariable(named = "T3_IT_DB_URL", matches = ".+")
class MasterDataQueryPostgresIntegrationTest {

    static MasterDataTestDb db;

    @BeforeAll
    static void createSchema() throws Exception {
        db = MasterDataTestDb.create("it_mq");
    }

    @AfterAll
    static void dropSchema() throws Exception {
        db.close();
    }

    JdbcTemplate jdbc = new JdbcTemplate(db.dataSource());
    JdbcMasterDataVersionStore store = new JdbcMasterDataVersionStore(jdbc);
    MasterDataQueryService service = new MasterDataQueryService(store);
    MockMvc mvc = MockMvcBuilders.standaloneSetup(new MasterDataController(service, new MasterDataSnapshotService(store)))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

    @BeforeEach
    void emptyTable() {
        jdbc.update("TRUNCATE master_data_version CASCADE");
    }

    /** 앱 시작 때 적재와 같다: 검사 → 비어 있는 버전 표에 FILE 버전 1로 넣는다. */
    void load(Path dir) {
        MasterDataCheck check = new MasterDataValidator(new MasterDataFileReader()).check(dir);
        assertThat(check.errors()).isEmpty();
        assertThat(store.initialize(check.data(), Instant.now()).version()).isEqualTo(1);
    }

    String getSheet(String sheet) throws Exception {
        MockHttpServletResponse res = mvc.perform(get("/api/master-data/" + sheet)).andReturn().getResponse();
        assertThat(res.getStatus()).as(sheet).isEqualTo(200);
        return res.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    }

    MasterData m8() {
        return new MasterDataTrackingProvider(service).load();
    }

    @Test
    void 적재_전_빈_표에서는_REST가_빈_rows이고_M8은_빈_구조와_기본값이다() throws Exception {
        // T3-24 D-076(11/18): 기준정보가 모두 비면 M8은 오류 대신 빈 구조 + 운영 기준 기본값으로 뜬다
        assertThat(JsonPath.<List<Object>>read(getSheet("nodes"), "$.rows")).isEmpty();
        var m8 = m8();
        assertThat(m8.equipIds()).isEmpty();
        assertThat(m8.agvIds()).isEmpty();
        assertThat(m8.steps()).isEmpty();
        assertThat(m8.commLostAfter()).isEqualTo(java.time.Duration.ofSeconds(5));
    }

    @Test
    void 저장소_JSON을_적재하면_REST는_시트_순서와_값이_원본과_같고_M8은_손으로_적은_값과_같다() throws Exception {
        load(MasterDataFixture.REAL_DIR);
        FakeMasterDataReader original = FakeMasterDataReader.real();

        for (String sheet : MasterDataQueryService.API_SHEETS) {
            List<Map<String, Object>> rows = JsonPath.read(getSheet(sheet), "$.rows");
            assertThat(rows).as(sheet).isEqualTo(original.findRows(sheet + ".json"));
        }
        assertThat(m8()).isEqualTo(TestMasterData.basic());
    }

    @Test
    void 바뀐_기준정보를_적재하면_REST와_M8에_같이_반영된다(@TempDir Path tmp) throws Exception {
        MasterDataFixture fixture = MasterDataFixture.copyOfReal(tmp);
        fixture.edit("agvs.json", body -> {
            ObjectNode copy = ((ObjectNode) body.get("rows").get(0)).deepCopy();
            copy.put("agv_id", "AGV-B05");
            ((tools.jackson.databind.node.ArrayNode) body.get("rows")).add(copy);
        });
        int commLostRow = 0;
        var settings = new MasterDataFileReader().read(tmp).data().rows("settings.json");
        for (int i = 0; i < settings.size(); i++) {
            if ("통신 끊김 판정 시간".equals(settings.get(i).get("item"))) {
                commLostRow = i;
            }
        }
        fixture.editRow("settings.json", commLostRow, row -> row.put("value", 7));
        load(tmp);

        List<String> agvIds = JsonPath.read(getSheet("agvs"), "$.rows[*].agv_id");
        assertThat(agvIds).containsExactly("AGV-B01", "AGV-B02", "AGV-B03", "AGV-B04", "AGV-P01", "AGV-P02", "AGV-B05");
        MasterData m8 = m8();
        assertThat(m8.agvIds()).containsExactlyInAnyOrderElementsOf(agvIds);
        assertThat(m8.commLostAfter()).isEqualTo(Duration.ofSeconds(7));
    }
}
