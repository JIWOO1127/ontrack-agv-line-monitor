package com.sfaas3.team3.masterdata;

import static org.assertj.core.api.Assertions.assertThat;

import com.sfaas3.team3.masterdata.domain.MasterDataChange;
import com.sfaas3.team3.masterdata.domain.MasterDataSet;
import com.sfaas3.team3.masterdata.domain.MasterDataSource;
import com.sfaas3.team3.masterdata.domain.SheetData;
import com.sfaas3.team3.masterdata.repository.JdbcMasterDataVersionStore;
import com.sfaas3.team3.masterdata.repository.MasterDataFileReader;
import com.sfaas3.team3.masterdata.service.MasterDataCheck;
import com.sfaas3.team3.masterdata.service.MasterDataExportService;
import com.sfaas3.team3.masterdata.service.MasterDataQueryService;
import com.sfaas3.team3.masterdata.service.MasterDataValidator;
import com.sfaas3.team3.masterdata.support.MasterDataFixture;
import com.sfaas3.team3.masterdata.support.MasterDataTestDb;
import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * DB 모드의 내보내기가 원본 JSON이 아닌 DB 최신 버전(master_data_version)의 값과 행 순서를 쓰는지 확인한다.
 * (T3-24 전에는 master_data_row의 값을 UPDATE해 확인했다. 지금은 바꾼 값을 새 버전으로 넣는다)
 * T3_IT_DB_URL(일회용 PostgreSQL)이 있을 때만 실행한다.
 */
@EnabledIfEnvironmentVariable(named = "T3_IT_DB_URL", matches = ".+")
class MasterDataExportPostgresIntegrationTest {

    static MasterDataTestDb db;
    static MasterDataSet real;

    @BeforeAll
    static void createSchema() throws Exception {
        db = MasterDataTestDb.create("it_mx");
        MasterDataCheck check = new MasterDataValidator(new MasterDataFileReader()).check(MasterDataFixture.REAL_DIR);
        assertThat(check.errors()).isEmpty();
        real = check.data();
    }

    @AfterAll
    static void dropSchema() throws Exception {
        db.close();
    }

    JdbcTemplate jdbc = new JdbcTemplate(db.dataSource());
    JdbcMasterDataVersionStore store = new JdbcMasterDataVersionStore(jdbc);
    MasterDataExportService exportService = new MasterDataExportService(new MasterDataQueryService(store));

    @BeforeEach
    void loadRealMasterData() {
        jdbc.update("TRUNCATE master_data_version CASCADE");
        store.initialize(real, Instant.now());
    }

    @Test
    void DB_최신_버전의_바뀐_값과_행_순서가_내보내진다() throws Exception {
        // 저장소 apply는 표를 잠그므로 트랜잭션 안에서 부른다(앱에서는 MasterDataImportService.apply의 @Transactional)
        new TransactionTemplate(new DataSourceTransactionManager(db.dataSource())).executeWithoutResult(s ->
                store.apply(new MasterDataChange(1, withFirstNode(real, 98.5, "DB에서 바꾼 노드"), Instant.now(),
                        MasterDataSource.IMPORT, null, null)));

        List<List<String>> rows = worksheetRows(exportService.export(), "xl/worksheets/sheet2.xml");

        assertThat(rows.get(0)).containsExactly(
                "node_id", "x", "y", "kind", "network", "label", "station_id");
        assertThat(rows.get(1)).containsExactly(
                "N_WH", "98.5", "39.4", "aisle", "부품", "DB에서 바꾼 노드", null);
        assertThat(rows.get(2).get(0)).isEqualTo("N_KT");
    }

    /** 노드 시트 첫 행의 x·label만 바꾼 복사본 */
    static MasterDataSet withFirstNode(MasterDataSet data, double x, String label) {
        Map<String, SheetData> sheets = new LinkedHashMap<>();
        for (String file : data.files()) {
            SheetData sheet = data.sheet(file);
            if (file.equals("nodes.json")) {
                List<Map<String, Object>> rows = new ArrayList<>(sheet.rows());
                Map<String, Object> first = new LinkedHashMap<>(rows.getFirst());
                first.put("x", x);
                first.put("label", label);
                rows.set(0, first);
                sheet = new SheetData(file, sheet.sheet(), sheet.columns(), rows);
            }
            sheets.put(file, sheet);
        }
        return new MasterDataSet(sheets);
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
