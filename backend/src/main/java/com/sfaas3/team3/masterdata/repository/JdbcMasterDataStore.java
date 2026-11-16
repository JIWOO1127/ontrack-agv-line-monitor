package com.sfaas3.team3.masterdata.repository;

import com.sfaas3.team3.masterdata.domain.MasterDataRow;
import com.sfaas3.team3.masterdata.domain.StoredRow;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/**
 * master_data_row 테이블(docs/design/master-data-schema.sql, 사람 리뷰 전 변경안)에 읽고 쓴다.
 * SQL은 파라미터 바인딩만 쓴다(AGENTS.md §6). 트랜잭션은 MasterDataLoadService가 연다.
 * 조회(MasterDataReader)는 load-to-db=true일 때만 쓰인다(MasterDataConfig).
 */
@Repository
public class JdbcMasterDataStore implements MasterDataStore, MasterDataReader {

    private static final String SELECT_ALL =
            "SELECT sheet_file, row_key, row_no, data::text AS data FROM master_data_row ORDER BY sheet_file, row_no";

    /** 시트 하나. UNIQUE (sheet_file, row_no) 인덱스로 찾고 시트 순서로 준다 */
    private static final String SELECT_SHEET =
            "SELECT data::text AS data FROM master_data_row WHERE sheet_file = ? ORDER BY row_no";

    private final JsonMapper mapper = JsonMapper.builder().build();

    private static final String INSERT =
            "INSERT INTO master_data_row (sheet_file, sheet_name, row_key, row_no, data) "
                    + "VALUES (?, ?, ?, ?, CAST(? AS jsonb)) "
                    + "ON CONFLICT (sheet_file, row_key) DO NOTHING";

    private final JdbcTemplate jdbc;

    public JdbcMasterDataStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<StoredRow> findAll() {
        return jdbc.query(SELECT_ALL, (rs, i) -> new StoredRow(
                rs.getString("sheet_file"), rs.getString("row_key"), rs.getInt("row_no"), rs.getString("data")));
    }

    /** 행 값은 JSON 그대로(문자열·정수 Integer/Long·소수 Double·null). jsonb는 열 순서를 보존하지 않는다 */
    @Override
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> findRows(String file) {
        return jdbc.query(SELECT_SHEET, (rs, i) -> Collections.unmodifiableMap(
                (Map<String, Object>) mapper.readValue(rs.getString("data"), LinkedHashMap.class)), file);
    }

    @Override
    public void insert(String sheetFile, List<MasterDataRow> rows) {
        jdbc.batchUpdate(INSERT, rows, 200, (ps, r) -> {
            ps.setString(1, r.sheetFile());
            ps.setString(2, r.sheetName());
            ps.setString(3, r.rowKey());
            ps.setInt(4, r.rowNo());
            ps.setString(5, r.dataJson());
        });
    }
}
