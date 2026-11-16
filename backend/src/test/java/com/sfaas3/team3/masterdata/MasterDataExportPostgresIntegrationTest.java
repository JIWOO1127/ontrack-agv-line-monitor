package com.sfaas3.team3.masterdata;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import com.sfaas3.team3.masterdata.repository.JdbcMasterDataStore;
import com.sfaas3.team3.masterdata.repository.MasterDataFileReader;
import com.sfaas3.team3.masterdata.repository.MasterDataStore;
import com.sfaas3.team3.masterdata.service.MasterDataCheck;
import com.sfaas3.team3.masterdata.service.MasterDataExportService;
import com.sfaas3.team3.masterdata.service.MasterDataLoadService;
import com.sfaas3.team3.masterdata.service.MasterDataQueryService;
import com.sfaas3.team3.masterdata.service.MasterDataValidator;
import com.sfaas3.team3.masterdata.support.MasterDataFixture;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/** DB 모드의 내보내기가 원본 JSON이 아닌 현재 master_data_row 값과 row_no 순서를 쓰는지 확인한다. */
@EnabledIfEnvironmentVariable(named = "T3_IT_DB_URL", matches = ".+")
class MasterDataExportPostgresIntegrationTest {

    static final String SCHEMA = "it_mde_" + Long.toString(System.nanoTime(), 36);
    static DriverManagerDataSource dataSource;

    JdbcTemplate jdbc = new JdbcTemplate(dataSource);
    MasterDataQueryService queryService = new MasterDataQueryService(new JdbcMasterDataStore(jdbc));
    MasterDataExportService exportService = new MasterDataExportService(queryService);

    static String baseUrl() {
        String url = System.getenv("T3_IT_DB_URL");
        if (url.contains(":5433/")) {
            throw new IllegalStateException("T3_IT_DB_URL이 프로젝트 DB 포트(5433)를 가리킨다. 일회용 PostgreSQL을 쓴다.");
        }
        return url;
    }

    static Connection connect() throws SQLException {
        return DriverManager.getConnection(baseUrl(), System.getenv("T3_IT_DB_USER"),
                System.getenv("T3_IT_DB_PASSWORD"));
    }

    @BeforeAll
    static void createSchema() throws Exception {
        Path sql = Path.of("../docs/design/master-data-schema.sql");
        assertThat(Files.exists(sql)).as("사람 리뷰 대기 중인 기준정보 스키마 변경안").isTrue();
        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA " + SCHEMA);
            statement.execute("SET search_path TO " + SCHEMA);
            ScriptUtils.executeSqlScript(connection, new FileSystemResource(sql));
        }
        String separator = baseUrl().contains("?") ? "&" : "?";
        dataSource = new DriverManagerDataSource(baseUrl() + separator + "currentSchema=" + SCHEMA,
                System.getenv("T3_IT_DB_USER"), System.getenv("T3_IT_DB_PASSWORD"));
    }

    @AfterAll
    static void dropSchema() throws SQLException {
        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            statement.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
        }
    }

    @BeforeEach
    void loadRealMasterData() {
        jdbc.update("TRUNCATE master_data_row");
        MasterDataCheck check = new MasterDataValidator(new MasterDataFileReader()).check(MasterDataFixture.REAL_DIR);
        assertThat(check.errors()).isEmpty();
        load(check.data());
    }

    @EnableTransactionManagement
    static class TxConfig {
        @Bean
        PlatformTransactionManager transactionManager() {
            return new DataSourceTransactionManager(dataSource);
        }
    }

    static void load(MasterDataSet data) {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(TxConfig.class);
            context.registerBean(JdbcTemplate.class, () -> new JdbcTemplate(dataSource));
            context.registerBean(MasterDataStore.class,
                    () -> new JdbcMasterDataStore(context.getBean(JdbcTemplate.class)));
            context.registerBean(MasterDataLoadService.class);
            context.refresh();
            context.getBean(MasterDataLoadService.class).load(data);
        }
    }

    @Test
    void DB에서_바꾼_값과_row_no_순서가_내보내진다() throws Exception {
        int changed = jdbc.update("""
                UPDATE master_data_row
                   SET data = jsonb_set(
                           jsonb_set(data, '{x}', to_jsonb(CAST(? AS numeric)), false),
                           '{label}', to_jsonb(CAST(? AS text)), false)
                 WHERE sheet_file = ? AND row_no = ?
                """, 98.5, "DB에서 바꾼 노드", "nodes.json", 1);
        assertThat(changed).isEqualTo(1);

        List<List<String>> rows = worksheetRows(exportService.export(), "xl/worksheets/sheet2.xml");

        assertThat(rows.get(0)).containsExactly(
                "node_id", "x", "y", "kind", "network", "label", "station_id");
        assertThat(rows.get(1)).containsExactly(
                "N_W1", "98.5", "12", "aisle", "부품", "DB에서 바꾼 노드", null);
        assertThat(rows.get(2).get(0)).isEqualTo("N_WH");
    }

    private static List<List<String>> worksheetRows(byte[] workbook, String entryName) throws Exception {
        byte[] worksheet = null;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(workbook))) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null;) {
                if (entryName.equals(entry.getName())) {
                    worksheet = zip.readAllBytes();
                    break;
                }
            }
        }
        assertThat(worksheet).as(entryName).isNotNull();

        var factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        var document = factory.newDocumentBuilder().parse(new ByteArrayInputStream(worksheet));
        NodeList xmlRows = document.getElementsByTagName("row");
        List<List<String>> rows = new ArrayList<>();
        for (int rowIndex = 0; rowIndex < xmlRows.getLength(); rowIndex++) {
            Element xmlRow = (Element) xmlRows.item(rowIndex);
            NodeList cells = xmlRow.getElementsByTagName("c");
            List<String> values = new ArrayList<>();
            for (int cellIndex = 0; cellIndex < cells.getLength(); cellIndex++) {
                Element cell = (Element) cells.item(cellIndex);
                int column = columnIndex(cell.getAttribute("r"));
                while (values.size() <= column) {
                    values.add(null);
                }
                NodeList inline = cell.getElementsByTagName("t");
                NodeList numeric = cell.getElementsByTagName("v");
                if (inline.getLength() > 0) {
                    values.set(column, inline.item(0).getTextContent());
                } else if (numeric.getLength() > 0) {
                    values.set(column, numeric.item(0).getTextContent());
                }
            }
            while (values.size() < 7) {
                values.add(null);
            }
            rows.add(values);
        }
        return rows;
    }

    private static int columnIndex(String cellReference) {
        int index = 0;
        for (int i = 0; i < cellReference.length() && Character.isLetter(cellReference.charAt(i)); i++) {
            index = index * 26 + Character.toUpperCase(cellReference.charAt(i)) - 'A' + 1;
        }
        return index - 1;
    }
}
