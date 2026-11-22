package com.sfaas3.team3.masterdata.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.masterdata.domain.MasterDataError;
import com.sfaas3.team3.masterdata.domain.MasterDataSheets;
import com.sfaas3.team3.masterdata.repository.MasterDataFileReader;
import com.sfaas3.team3.masterdata.support.MasterDataFixture;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 시작 시 기준정보 검사. 규칙의 원본은 tools/master-data/test_master_data.py(형식·참조 검사)이고,
 * 거기 없는 키는 docs/design/master-data-load.md의 "제안" 키를 쓴다.
 */
class MasterDataValidatorTest {

    @TempDir
    Path tempDir;

    MasterDataFixture fixture;
    MasterDataValidator validator = new MasterDataValidator(new MasterDataFileReader());

    @BeforeEach
    void setUp() {
        fixture = MasterDataFixture.copyOfReal(tempDir);
    }

    List<MasterDataError> errors() {
        return validator.check(fixture.dir()).errors();
    }

    @Test
    void 저장소의_실제_기준정보_16개는_오류가_없다() {
        MasterDataCheck check = validator.check(MasterDataFixture.REAL_DIR);

        assertThat(check.errors()).isEmpty();
        assertThat(check.data().files()).containsExactlyInAnyOrderElementsOf(MasterDataSheets.fileNames());
        assertThat(check.data().sheet("zones.json").rows()).hasSize(19);
        assertThat(check.data().sheet("route_matrix.json").rows()).hasSize(222);
    }

    @Test
    void 필수_파일이_없으면_파일_이름만_알린다() {
        fixture.delete("nodes.json");

        assertThat(errors()).singleElement().satisfies(e -> {
            assertThat(e.file()).isEqualTo("nodes.json");
            assertThat(e.row()).isNull();
            assertThat(e.reason()).contains("파일이 없다");
        });
    }

    @Test
    void JSON_형식이_틀리면_파일과_줄_칸을_알린다() {
        fixture.writeRaw("zones.json", "{\n  \"sheet\": \"구역\",\n  \"columns\": [\n");

        assertThat(errors()).singleElement().satisfies(e -> {
            assertThat(e.file()).isEqualTo("zones.json");
            assertThat(e.reason()).contains("JSON 형식").contains("줄");
        });
    }

    @Test
    void 파일_구조가_다르면_알린다() {
        fixture.edit("kits.json", body -> body.remove("columns"));

        assertThat(errors()).anySatisfy(e -> {
            assertThat(e.file()).isEqualTo("kits.json");
            assertThat(e.field()).isEqualTo("columns");
        });
    }

    @Test
    void 행이_하나도_없으면_알린다() {
        fixture.edit("specs.json", body -> body.withArray("rows").removeAll());

        assertThat(errors()).anySatisfy(e -> {
            assertThat(e.file()).isEqualTo("specs.json");
            assertThat(e.reason()).contains("행이 없다");
        });
    }

    @Test
    void 행의_열이_columns와_다르면_행_번호로_알린다() {
        fixture.editRow("agvs.json", 1, row -> row.remove("note"));

        assertThat(errors()).anySatisfy(e -> {
            assertThat(e.file()).isEqualTo("agvs.json");
            assertThat(e.sheet()).isEqualTo("AGV");
            assertThat(e.row()).isEqualTo(2);
            assertThat(e.reason()).contains("columns");
        });
    }

    @Test
    void ID가_비면_행_번호로_알린다() {
        fixture.editRow("zones.json", 2, row -> row.putNull("zone_id"));

        assertThat(errors()).anySatisfy(e -> {
            assertThat(e.file()).isEqualTo("zones.json");
            assertThat(e.sheet()).isEqualTo("구역");
            assertThat(e.row()).isEqualTo(3);
            assertThat(e.field()).isEqualTo("zone_id");
            assertThat(e.reason()).contains("값이 없다");
        });
    }

    @Test
    void 숫자_칸에_글자가_오면_타입_오류다() {
        fixture.editRow("edges.json", 0, row -> row.put("length_m", "열 미터"));

        assertThat(errors()).anySatisfy(e -> {
            assertThat(e.file()).isEqualTo("edges.json");
            assertThat(e.row()).isEqualTo(1);
            assertThat(e.key()).isEqualTo("D_WH|N_WH");
            assertThat(e.field()).isEqualTo("length_m");
            assertThat(e.reason()).contains("숫자");
        });
    }

    @Test
    void 범위를_벗어난_값을_알린다() {
        fixture.editRow("agvs.json", 0, row -> row.put("battery_low_pct", 90));
        fixture.editRow("production_plan.json", 0, row -> row.put("qty", 0));

        assertThat(errors()).anySatisfy(e -> {
            assertThat(e.key()).isEqualTo("AGV-B01");
            assertThat(e.reason()).contains("battery_full_pct");
        });
        assertThat(errors()).anySatisfy(e -> {
            assertThat(e.file()).isEqualTo("production_plan.json");
            assertThat(e.field()).isEqualTo("qty");
        });
    }

    @Test
    void 라우팅의_예_아니오_칸은_정해진_값만_받는다() {
        fixture.editRow("routing.json", 0, row -> row.put("has_start_time", "Y"));

        assertThat(errors()).anySatisfy(e -> {
            assertThat(e.file()).isEqualTo("routing.json");
            assertThat(e.field()).isEqualTo("has_start_time");
            assertThat(e.reason()).contains("허용값");
        });
    }

    @Test
    void 단일_키가_겹치면_두_행_번호를_알린다() {
        fixture.duplicateRow("zones.json", 0); // IN이 1행과 20행에 생김

        assertThat(errors()).anySatisfy(e -> {
            assertThat(e.file()).isEqualTo("zones.json");
            assertThat(e.row()).isEqualTo(20);
            assertThat(e.key()).isEqualTo("IN");
            assertThat(e.reason()).contains("겹친다").contains("1행");
        });
    }

    @Test
    void 복합_키는_전체가_같을_때만_중복이다() {
        // 공통 코드의 BLOCKED는 '라인 상태'와 '운송 작업 상태' 두 그룹에 있어도 정상이다(실제 데이터)
        assertThat(validator.check(MasterDataFixture.REAL_DIR).errors()).isEmpty();

        fixture.duplicateRow("codes.json", 0);

        assertThat(errors()).anySatisfy(e -> {
            assertThat(e.file()).isEqualTo("codes.json");
            assertThat(e.reason()).contains("겹친다");
        });
    }

    @Test
    void 양방향_간선은_방향을_바꿔_적어도_같은_간선이다() {
        fixture.edit("edges.json", body -> {
            var copy = body.withArray("rows").get(0).deepCopy();
            var row = (tools.jackson.databind.node.ObjectNode) copy;
            String from = row.get("from_node").asString();
            row.put("from_node", row.get("to_node").asString());
            row.put("to_node", from);
            body.withArray("rows").add(row);
        });

        assertThat(errors()).anySatisfy(e -> {
            assertThat(e.file()).isEqualTo("edges.json");
            assertThat(e.key()).isEqualTo("D_WH|N_WH");
            assertThat(e.reason()).contains("겹친다");
        });
    }

    @Test
    void 없는_노드를_가리키는_간선은_참조_오류다() {
        fixture.editRow("edges.json", 19, row -> row.put("to_node", "D_NOWHERE")); // 20행 V0–V_S1: 어느 경로에도 안 쓰임

        assertThat(errors()).anySatisfy(e -> {
            assertThat(e.file()).isEqualTo("edges.json");
            assertThat(e.sheet()).isEqualTo("간선");
            assertThat(e.row()).isEqualTo(20);
            assertThat(e.field()).isEqualTo("to_node");
            assertThat(e.reason()).contains("D_NOWHERE").contains("nodes.json");
        });
    }

    @Test
    void 스테이션과_AGV의_참조를_검사한다() {
        fixture.editRow("stations.json", 0, row -> row.put("zone_id", "Z9"));
        fixture.editRow("agvs.json", 0, row -> row.put("home_station", "ST-NONE"));

        assertThat(errors()).anySatisfy(e -> {
            assertThat(e.key()).isEqualTo("ST-BF-OUT");
            assertThat(e.field()).isEqualTo("zone_id");
        });
        assertThat(errors()).anySatisfy(e -> {
            assertThat(e.key()).isEqualTo("AGV-B01");
            assertThat(e.field()).isEqualTo("home_station");
        });
    }

    @Test
    void 간선_방향은_양방향_단방향만_받는다() { // T3-109
        fixture.editRow("edges.json", 0, row -> row.put("direction", "역방향"));
        fixture.editRow("edges.json", 1, row -> row.putNull("direction"));

        assertThat(errors()).anySatisfy(e -> {
            assertThat(e.file()).isEqualTo("edges.json");
            assertThat(e.row()).isEqualTo(1);
            assertThat(e.field()).isEqualTo("direction");
            assertThat(e.reason()).contains("역방향");
        });
        assertThat(errors()).anySatisfy(e -> {
            assertThat(e.row()).isEqualTo(2);
            assertThat(e.field()).isEqualTo("direction");
        });
    }

    @Test
    void 구간_거리표의_경로가_단방향_간선을_거꾸로_지나면_오류다() { // T3-109
        // 26행 V_BF → D_BF 를 단방향으로: BF 로 들어가는 경로는 그대로 통과, BF 에서 나가는 경로(D_BF → V_BF)는 오류
        fixture.editRow("edges.json", 25, row -> row.put("direction", "단방향"));

        List<MasterDataError> errors = errors();
        assertThat(errors).anySatisfy(e -> {
            assertThat(e.file()).isEqualTo("route_matrix.json");
            assertThat(e.key()).isEqualTo("ST-BF-OUT|ST-CHB-1"); // 1행: D_BF → V_BF → V_CB1 → D_CHB1
            assertThat(e.field()).isEqualTo("node_path");
            assertThat(e.reason()).contains("D_BF", "V_BF", "단방향");
        });
        assertThat(errors).noneSatisfy(e -> assertThat(e.key()).endsWith("|ST-BF-OUT")); // 정방향으로 들어가는 경로
    }

    @Test
    void 새_단방향_지도_폴더는_오류가_없다() { // T3-109 docs/design/master-data-loop
        MasterDataCheck check = validator.check(Path.of("..", "docs", "design", "master-data-loop"));

        assertThat(check.errors()).isEmpty();
    }

    @Test
    void 구간_거리표의_경로는_실제_간선을_따라야_한다() {
        fixture.editRow("route_matrix.json", 0, row -> row.put("node_path", "D_BF → D_CHB1"));

        assertThat(errors()).anySatisfy(e -> {
            assertThat(e.file()).isEqualTo("route_matrix.json");
            assertThat(e.key()).isEqualTo("ST-BF-OUT|ST-CHB-1");
            assertThat(e.field()).isEqualTo("node_path");
            assertThat(e.reason()).contains("간선");
        });
    }

    @Test
    void 알려진_빈틈은_받고_목록에_없는_새_빈틈은_거부한다() {
        // 설비 Q-CV1의 구역 "Q1~Q3"은 알려진 빈틈(KNOWN_GAPS)이라 실제 데이터는 통과한다.
        fixture.editRow("equipment.json", 0, row -> row.put("zone_id", "M1~M5"));

        assertThat(errors()).singleElement().satisfies(e -> {
            assertThat(e.file()).isEqualTo("equipment.json");
            assertThat(e.key()).isEqualTo("IN-EQ1");
            assertThat(e.field()).isEqualTo("zone_id");
        });
    }

    @Test
    void 사양_비율의_합은_1이다() {
        fixture.editRow("specs.json", 0, row -> row.put("ratio", 0.5));

        assertThat(errors()).anySatisfy(e -> {
            assertThat(e.file()).isEqualTo("specs.json");
            assertThat(e.field()).isEqualTo("ratio");
        });
    }

    @Test
    void 오류는_한_번에_모두_모은다() {
        fixture.editRow("zones.json", 0, row -> row.putNull("zone_id"));
        fixture.editRow("edges.json", 0, row -> row.put("from_node", "X"));
        fixture.editRow("kits.json", 0, row -> row.put("spec_code", "S9"));

        assertThat(errors()).extracting(MasterDataError::file)
                .contains("zones.json", "edges.json", "kits.json");
    }

    @Test
    void 오류_한_줄에_파일_시트_행_키_원인이_들어간다() {
        fixture.editRow("edges.json", 19, row -> row.put("to_node", "D_NOWHERE")); // 20행 V0–V_S1: 어느 경로에도 안 쓰임

        String line = errors().get(0).describe();

        assertThat(line).contains("edges.json").contains("간선").contains("20행").contains("to_node").contains("D_NOWHERE");
    }
}
